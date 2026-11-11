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
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * What one player's connection has to remember so the proxy can configure a backend on the
 * client's behalf.
 */
public final class SeamlessState {

  private final ClientResidue residue = new ClientResidue();
  private byte @Nullable [] lastOffer;
  private byte @Nullable [] answeredOffer;
  private @Nullable KnownPacksPacket answer;
  private boolean answerReplayed;
  private final List<MinecraftPacket> afterJoin = new ArrayList<>();

  /**
   * The backend leftovers on the client.
   *
   * @return the residue tracker
   */
  public ClientResidue residue() {
    return residue;
  }

  /**
   * Notes the known packs a backend offered the client.
   *
   * @param offer the backend's offer
   * @param version the protocol version
   */
  public void offered(KnownPacksPacket offer, ProtocolVersion version) {
    lastOffer = encode(offer, version);
    answerReplayed = false;
  }

  /**
   * Notes how the client answered the last offer.
   *
   * @param reply the client's answer
   * @return true if the proxy already gave the backend this answer, so it must not be forwarded
   */
  public boolean answered(KnownPacksPacket reply) {
    if (answerReplayed) {
      answerReplayed = false;
      return true;
    }
    answer = reply;
    answeredOffer = lastOffer;
    return false;
  }

  void offerReplayed() {
    answerReplayed = true;
  }

  /**
   * The answer the client gave to exactly this offer before, if it did.
   *
   * @param offer what a backend offers now
   * @param version the protocol version
   * @return the client's earlier answer, or null if it never saw this offer
   */
  public @Nullable KnownPacksPacket answerFor(KnownPacksPacket offer, ProtocolVersion version) {
    if (answer == null || answeredOffer == null) {
      return null;
    }
    return Arrays.equals(answeredOffer, encode(offer, version)) ? answer : null;
  }

  boolean hasAnswer() {
    return answer != null;
  }

  void deliverAfterJoin(List<MinecraftPacket> packets) {
    discardAfterJoin();
    afterJoin.addAll(packets);
  }

  /**
   * Hands over the packets that wait for the client to be in the new world.
   *
   * @return the packets, in order; the caller owns them
   */
  public List<MinecraftPacket> takeAfterJoin() {
    final List<MinecraftPacket> out = new ArrayList<>(afterJoin);
    afterJoin.clear();
    return out;
  }

  /**
   * Forgets the client-side leftovers and anything held for the client, because the client was
   * reset by a configuration round or left.
   */
  public void reset() {
    residue.clear();
    discardAfterJoin();
    answerReplayed = false;
  }

  /**
   * Drops anything still waiting, when the switch it belonged to did not happen.
   */
  public void discardAfterJoin() {
    afterJoin.forEach(ReferenceCountUtil::release);
    afterJoin.clear();
  }

  private static byte[] encode(KnownPacksPacket packet, ProtocolVersion version) {
    final ByteBuf buf = Unpooled.buffer();
    try {
      packet.encode(buf, ProtocolUtils.Direction.CLIENTBOUND, version);
      return ByteBufUtil.getBytes(buf);
    } finally {
      buf.release();
    }
  }
}
