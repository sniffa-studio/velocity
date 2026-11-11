/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package studio.sniffa.velocity.switching;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * A hash over everything a backend server tells a client during the configuration phase that the
 * client then keeps: the registry data and the tag data.
 *
 * <p>This exists to answer one question. When a player moves between two backend servers, Velocity
 * puts the client back through the configuration state, and that state wipes the client - which is
 * the "Loading terrain" screen between our lobby and a game. Skipping it is only safe when the
 * destination would have sent the client exactly the data it already holds; if the two differ by so
 * much as one biome, a client that kept the old data is quietly desynced from the server it is now
 * playing on.
 *
 * <p>So: fingerprint what each server sends, and compare. Equal fingerprints mean the configuration
 * round would have been a no-op and can be skipped. Unequal means it cannot.
 *
 * <p>SHA-256 rather than something cheaper, because the two failure modes are not symmetric. A hash
 * collision here does not cost a few milliseconds, it hands a player a world whose registry does not
 * match what their client believes - and that is invisible until something behaves oddly much later.
 * A few milliseconds per server switch is the right price for never having to wonder.
 *
 * <p>Not thread-safe: one instance belongs to one backend connection and is only touched from that
 * connection's event loop.
 */
public final class RegistryFingerprint {

  private static final HexFormat HEX = HexFormat.of();

  /**
   * How much of the digest we keep. Sixteen hex characters is 64 bits - far past the point where an
   * accidental collision between two Minecraft servers is worth thinking about, and short enough to
   * read in a log line without it becoming noise.
   */
  private static final int PRINTED_LENGTH = 16;

  private final MessageDigest digest;
  private final Map<String, MessageDigest> parts = new TreeMap<>();
  private final Map<String, Map<String, int[]>> tagContent = new TreeMap<>();
  private boolean anythingRecorded;
  private String result;

  /**
   * Creates an empty fingerprint.
   */
  public RegistryFingerprint() {
    try {
      this.digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      // Every Java implementation is required to ship SHA-256, so reaching this means the runtime
      // is broken in a way we cannot sensibly work around.
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  /**
   * Folds a configuration-phase payload into the fingerprint.
   *
   * <p>The buffer is read without being consumed - the caller still has to forward the very packet
   * we are looking at, and a fingerprint that ate its input would be a memorable way to break the
   * proxy.
   *
   * @param buf the packet payload to record
   */
  public void record(ByteBuf buf) {
    if (result != null) {
      throw new IllegalStateException("Fingerprint already finished, cannot record more");
    }
    if (buf == null || !buf.isReadable()) {
      return;
    }
    // duplicate() shares the memory but carries its own reader index, so nothing the caller does
    // afterwards is affected by us walking the bytes here.
    digest.update(buf.duplicate().nioBuffer());
    anythingRecorded = true;
  }

  /**
   * Folds a packet that arrives decoded rather than as a payload into the fingerprint, by encoding
   * it back out and hashing that.
   *
   * <p>Needed for tags. Unlike registry data, {@code TagsUpdatePacket} is parsed into a map on the
   * way in, so there is no original payload left to hash. Re-encoding costs one buffer per switch,
   * which is the cheapest correct option available without changing how upstream reads the packet.
   *
   * <p>What matters for a fingerprint is not that the bytes match the wire, only that identical
   * content always produces identical bytes. It does: the map preserves the order it was decoded
   * in, and encoding walks it in that order. Two servers sending the same tags in a different order
   * would hash differently and be reported as differing - the harmless direction to be wrong in,
   * since it costs a configuration round that could have been skipped rather than skipping one that
   * could not.
   *
   * @param packet          the packet to record
   * @param protocolVersion the protocol version to encode with
   */
  public void record(MinecraftPacket packet, ProtocolVersion protocolVersion) {
    final ByteBuf buf = Unpooled.buffer();
    try {
      packet.encode(buf, ProtocolUtils.Direction.CLIENTBOUND, protocolVersion);
      record(buf);
    } finally {
      buf.release();
    }
  }

  public void recordRegistry(ByteBuf content) {
    recordRegistryPart(content);
  }

  public void recordTags(MinecraftPacket packet, ProtocolVersion protocolVersion) {
    encodeAndRecordTags(packet, protocolVersion);
  }

  /**
   * Folds the feature flags a server enables into the fingerprint.
   *
   * @param packet the feature flag packet
   * @param protocolVersion the protocol version to encode with
   */
  public void recordFeatures(MinecraftPacket packet, ProtocolVersion protocolVersion) {
    final ByteBuf buf = Unpooled.buffer();
    try {
      packet.encode(buf, ProtocolUtils.Direction.CLIENTBOUND, protocolVersion);
      record(buf);
      part("features").update(buf.duplicate().nioBuffer());
    } finally {
      buf.release();
    }
  }

  private void encodeAndRecordTags(MinecraftPacket packet, ProtocolVersion protocolVersion) {
    final ByteBuf buf = Unpooled.buffer();
    try {
      packet.encode(buf, ProtocolUtils.Direction.CLIENTBOUND, protocolVersion);
      final Map<String, Map<String, int[]>> content = readTags(buf.duplicate());
      if (content == null) {
        record(buf);
        part("tags ?").update(buf.duplicate().nioBuffer());
        return;
      }
      tagContent.putAll(content);
      content.forEach((registry, tags) -> {
        final byte[] bytes = canonical(tags);
        digest.update(registry.getBytes(StandardCharsets.UTF_8));
        digest.update(bytes);
        part("tags " + registry).update(bytes);
        anythingRecorded = true;
      });
    } finally {
      buf.release();
    }
  }

  static Map<String, Map<String, int[]>> readTags(ByteBuf buf) {
    try {
      final Map<String, Map<String, int[]>> out = new TreeMap<>();
      final int registries = ProtocolUtils.readVarInt(buf);
      for (int i = 0; i < registries; i++) {
        final String registry = ProtocolUtils.readString(buf);
        final int count = ProtocolUtils.readVarInt(buf);
        final Map<String, int[]> tags = new TreeMap<>();
        for (int j = 0; j < count; j++) {
          final String name = ProtocolUtils.readString(buf);
          final int[] members = ProtocolUtils.readVarIntArray(buf).clone();
          Arrays.sort(members);
          tags.put(name, members);
        }
        out.put(registry, tags);
      }
      return out;
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static byte[] canonical(Map<String, int[]> tags) {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    final DataOutputStream data = new DataOutputStream(bytes);
    try {
      for (Map.Entry<String, int[]> tag : tags.entrySet()) {
        data.writeUTF(tag.getKey());
        data.writeInt(tag.getValue().length);
        for (int member : tag.getValue()) {
          data.writeInt(member);
        }
      }
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    return bytes.toByteArray();
  }

  public Map<String, Map<String, int[]>> tagContent() {
    return tagContent;
  }

  public Map<String, String> parts() {
    return partHashes();
  }

  private void recordRegistryPart(ByteBuf source) {
    if (source == null || !source.isReadable()) {
      return;
    }
    record(source);
    try {
      part("registry " + ProtocolUtils.readString(source.duplicate())).update(source.duplicate().nioBuffer());
    } catch (RuntimeException unreadable) {
      part("registry ?").update(source.duplicate().nioBuffer());
    }
  }

  private MessageDigest part(String name) {
    return parts.computeIfAbsent(name, unused -> sha256());
  }

  private Map<String, String> partHashes() {
    final Map<String, String> hashes = new TreeMap<>();
    parts.forEach((name, digest) -> {
      try {
        hashes.put(name, HEX.formatHex(((MessageDigest) digest.clone()).digest()).substring(0, 8));
      } catch (CloneNotSupportedException e) {
        hashes.put(name, "?");
      }
    });
    return hashes;
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  /**
   * Closes the fingerprint and returns it. Idempotent: calling this twice gives the same value, so a
   * caller may hand it around without keeping track of who asked first.
   *
   * @return the fingerprint, or {@code null} if the server sent nothing to fingerprint
   */
  public String finish() {
    if (result == null && anythingRecorded) {
      result = HEX.formatHex(digest.digest()).substring(0, PRINTED_LENGTH);
    }
    return result;
  }

  /**
   * Whether anything was recorded at all.
   *
   * <p>Worth asking separately, because "no configuration data seen" is not the same as "the same
   * configuration data as before". A server that sent nothing tells us nothing, and the safe reading
   * of nothing is to not skip anything.
   *
   * @return true if at least one payload was recorded
   */
  public boolean isEmpty() {
    return !anythingRecorded;
  }
}
