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

import io.netty.buffer.ByteBuf;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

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
