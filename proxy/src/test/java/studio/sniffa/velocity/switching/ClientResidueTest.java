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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ClientResidueTest {

  private static final ProtocolVersion VERSION = ProtocolVersion.MINECRAFT_26_2;

  private static ByteBuf named(int id, String name, int method) {
    final ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeVarInt(buf, id);
    ProtocolUtils.writeString(buf, name);
    buf.writeByte(method);
    buf.writeBytes(new byte[] {1, 2, 3});
    return buf;
  }

  private static ByteBuf waypoint(int operation, UUID id) {
    return waypoint(0x8A, operation, id);
  }

  private static ByteBuf waypoint(int packetId, int operation, UUID id) {
    final ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeVarInt(buf, packetId);
    ProtocolUtils.writeVarInt(buf, operation);
    buf.writeBoolean(true);
    ProtocolUtils.writeUuid(buf, id);
    ProtocolUtils.writeString(buf, "minecraft:default");
    buf.writeBoolean(false);
    ProtocolUtils.writeVarInt(buf, 0);
    return buf;
  }

  @Test
  void undoesWhatIsStillThere() {
    final ClientResidue residue = new ClientResidue();
    residue.observe(VERSION, named(0x6A, "sidebar", 0));
    residue.observe(VERSION, named(0x6A, "gone", 0));
    residue.observe(VERSION, named(0x6A, "gone", 1));
    residue.observe(VERSION, named(0x6A, "sidebar", 2));
    residue.observe(VERSION, named(0x6D, "red", 0));
    residue.observe(VERSION, named(0x6D, "red", 3));
    residue.observe(VERSION, waypoint(0, new UUID(1, 2)));
    residue.bossBar(true, new UUID(3, 4));
    residue.bossBar(true, new UUID(5, 6));
    residue.bossBar(false, new UUID(5, 6));
    assertEquals(4, residue.trackedCount());

    final List<ByteBuf> undo = residue.undo(VERSION);
    assertEquals(4, undo.size());
    assertEquals(0, residue.trackedCount());

    final ByteBuf objective = undo.get(0);
    assertEquals(0x6A, ProtocolUtils.readVarInt(objective));
    assertEquals("sidebar", ProtocolUtils.readString(objective));
    assertEquals(1, objective.readByte());
    assertEquals(0, objective.readableBytes());

    final ByteBuf team = undo.get(1);
    assertEquals(0x6D, ProtocolUtils.readVarInt(team));
    assertEquals("red", ProtocolUtils.readString(team));
    assertEquals(1, team.readByte());

    final ByteBuf untrack = undo.get(2);
    final ByteBuf expected = waypoint(1, new UUID(1, 2));
    assertEquals(expected, untrack);

    final ByteBuf bar = undo.get(3);
    assertEquals(0x09, ProtocolUtils.readVarInt(bar));
    assertEquals(new UUID(3, 4), ProtocolUtils.readUuid(bar));
    assertEquals(1, ProtocolUtils.readVarInt(bar));
  }

  @Test
  void leavesTheObservedPacketUntouched() {
    final ByteBuf packet = named(0x6A, "sidebar", 0);
    final int before = packet.readerIndex();
    new ClientResidue().observe(VERSION, packet);
    assertEquals(before, packet.readerIndex());
  }

  @Test
  void ignoresUnknownVersionsAndBrokenPackets() {
    final ClientResidue residue = new ClientResidue();
    residue.observe(ProtocolVersion.MINECRAFT_1_20_5, named(0x6A, "sidebar", 0));
    residue.observe(VERSION, Unpooled.wrappedBuffer(new byte[] {0x6A, 0x7F}));
    assertEquals(0, residue.trackedCount());
    assertTrue(ClientResidue.supports(ProtocolVersion.MINECRAFT_1_21_11));
    assertTrue(!ClientResidue.supports(ProtocolVersion.MINECRAFT_1_21_9));
  }

  @Test
  void knowsThePacketIdsOf26Point3And26Point4() {
    assertIds(ProtocolVersion.MINECRAFT_26_3, 0x6C, 0x6F, 0x8D, 0x09);
    assertIds(ProtocolVersion.MINECRAFT_26_4, 0x6D, 0x70, 0x8E, 0x0A);
  }

  private static void assertIds(ProtocolVersion version, int objective, int team, int waypointId, int bossEvent) {
    assertTrue(ClientResidue.supports(version));
    final ClientResidue residue = new ClientResidue();
    residue.observe(version, named(objective, "sidebar", 0));
    residue.observe(version, named(team, "red", 0));
    residue.observe(version, waypoint(waypointId, 0, new UUID(1, 2)));
    residue.bossBar(true, new UUID(3, 4));
    assertEquals(4, residue.trackedCount());

    final List<ByteBuf> undo = residue.undo(version);
    assertEquals(objective, ProtocolUtils.readVarInt(undo.get(0)));
    assertEquals(team, ProtocolUtils.readVarInt(undo.get(1)));
    assertEquals(waypointId, ProtocolUtils.readVarInt(undo.get(2)));
    assertEquals(bossEvent, ProtocolUtils.readVarInt(undo.get(3)));
  }
}
