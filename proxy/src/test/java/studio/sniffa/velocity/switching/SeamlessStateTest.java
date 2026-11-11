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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

class SeamlessStateTest {

  private static final ProtocolVersion VERSION = ProtocolVersion.MINECRAFT_26_2;

  private static KnownPacksPacket packs(String... versions) {
    final ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeVarInt(buf, versions.length);
    for (String version : versions) {
      ProtocolUtils.writeString(buf, "minecraft");
      ProtocolUtils.writeString(buf, "core");
      ProtocolUtils.writeString(buf, version);
    }
    final KnownPacksPacket packet = new KnownPacksPacket();
    packet.decode(buf, ProtocolUtils.Direction.CLIENTBOUND, VERSION);
    return packet;
  }

  @Test
  void answersOnlyTheOfferTheClientAnswered() {
    final SeamlessState state = new SeamlessState();
    assertNull(state.answerFor(packs("26.2"), VERSION));

    final KnownPacksPacket reply = packs("26.2");
    state.offered(packs("26.2"), VERSION);
    assertFalse(state.answered(reply));

    assertSame(reply, state.answerFor(packs("26.2"), VERSION));
    assertNull(state.answerFor(packs("26.3"), VERSION));
  }

  @Test
  void swallowsTheClientsAnswerToReplayedOffer() {
    final SeamlessState state = new SeamlessState();
    final KnownPacksPacket first = packs("26.2");
    state.offered(packs("26.2"), VERSION);
    state.answered(first);

    state.offerReplayed();
    assertTrue(state.answered(packs("26.2")));
    assertFalse(state.answered(packs("26.2")));
  }
}
