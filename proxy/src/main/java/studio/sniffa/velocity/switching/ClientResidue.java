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
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What a backend left on the client that a new world does not wipe: scoreboard objectives, teams,
 * locator bar waypoints and boss bars.
 *
 * <p>A client that switches through the configuration state starts from scratch. A client that only
 * receives a new JoinGame keeps all of these, and a new server creating an objective that already
 * exists disconnects it. So the backend's packets are watched and, before a seamless switch, undone.
 *
 * <p>None of these packets are decoded by Velocity, so their ids are only known for the protocol
 * versions listed in {@link #supports(ProtocolVersion)}. Other versions never switch seamlessly.
 *
 * <p>Only touched from the player's event loop.
 */
public final class ClientResidue {

  private record Ids(int setObjective, int setPlayerTeam, int waypoint, int bossEvent) {
  }

  private static final Map<ProtocolVersion, Ids> IDS = Map.of(
      ProtocolVersion.MINECRAFT_1_21_11, new Ids(0x68, 0x6B, 0x88, 0x09),
      ProtocolVersion.MINECRAFT_26_2, new Ids(0x6A, 0x6D, 0x8A, 0x09),
      ProtocolVersion.MINECRAFT_26_3, new Ids(0x6C, 0x6F, 0x8D, 0x09),
      ProtocolVersion.MINECRAFT_26_4, new Ids(0x6D, 0x70, 0x8E, 0x0A)
  );

  private static final int METHOD_ADD = 0;
  private static final int METHOD_REMOVE = 1;
  private static final int WAYPOINT_TRACK = 0;
  private static final int WAYPOINT_UNTRACK = 1;

  private final Set<String> objectives = new LinkedHashSet<>();
  private final Set<String> teams = new LinkedHashSet<>();
  private final Map<String, byte[]> waypoints = new LinkedHashMap<>();
  private final Set<UUID> bossBars = new LinkedHashSet<>();

  /**
   * Whether this tracker knows the packet ids of a protocol version.
   *
   * @param version the client's protocol version
   * @return true if residue can be tracked for it
   */
  public static boolean supports(ProtocolVersion version) {
    return IDS.containsKey(version);
  }

  /**
   * Looks at a play packet the backend sent that Velocity did not decode.
   *
   * @param version the protocol version of the connection
   * @param packet the raw packet, starting at its id; not consumed
   */
  public void observe(ProtocolVersion version, ByteBuf packet) {
    final Ids ids = IDS.get(version);
    if (ids == null) {
      return;
    }
    final ByteBuf buf = packet.duplicate();
    try {
      final int id = ProtocolUtils.readVarInt(buf);
      if (id == ids.setObjective()) {
        track(objectives, ProtocolUtils.readString(buf), buf.readByte());
      } else if (id == ids.setPlayerTeam()) {
        track(teams, ProtocolUtils.readString(buf), buf.readByte());
      } else if (id == ids.waypoint()) {
        observeWaypoint(buf);
      }
    } catch (RuntimeException unreadable) {
      return;
    }
  }

  private static void track(Set<String> names, String name, int method) {
    if (method == METHOD_ADD) {
      names.add(name);
    } else if (method == METHOD_REMOVE) {
      names.remove(name);
    }
  }

  private void observeWaypoint(ByteBuf buf) {
    final int operation = ProtocolUtils.readVarInt(buf);
    final int start = buf.readerIndex();
    if (buf.readBoolean()) {
      buf.skipBytes(16);
    } else {
      ProtocolUtils.readString(buf);
    }
    final byte[] identifier = ByteBufUtil.getBytes(buf, start, buf.readerIndex() - start);
    final String key = ByteBufUtil.hexDump(identifier);
    if (operation == WAYPOINT_TRACK) {
      waypoints.put(key, identifier);
    } else if (operation == WAYPOINT_UNTRACK) {
      waypoints.remove(key);
    }
  }

  /**
   * Notes a boss bar the backend added or removed.
   *
   * @param added true for an add, false for a remove
   * @param id the boss bar
   */
  public void bossBar(boolean added, UUID id) {
    if (added) {
      bossBars.add(id);
    } else {
      bossBars.remove(id);
    }
  }

  /**
   * Forgets everything, because the client was reset by a configuration round.
   */
  public void clear() {
    objectives.clear();
    teams.clear();
    waypoints.clear();
    bossBars.clear();
  }

  /**
   * Builds the packets that undo everything still tracked, and forgets it.
   *
   * @param version the client's protocol version
   * @return raw packets to write to the client, in order
   */
  public List<ByteBuf> undo(ProtocolVersion version) {
    final Ids ids = IDS.get(version);
    final List<ByteBuf> out = new ArrayList<>();
    if (ids == null) {
      clear();
      return out;
    }
    for (String objective : objectives) {
      final ByteBuf buf = start(ids.setObjective());
      ProtocolUtils.writeString(buf, objective);
      buf.writeByte(METHOD_REMOVE);
      out.add(buf);
    }
    for (String team : teams) {
      final ByteBuf buf = start(ids.setPlayerTeam());
      ProtocolUtils.writeString(buf, team);
      buf.writeByte(METHOD_REMOVE);
      out.add(buf);
    }
    for (byte[] identifier : waypoints.values()) {
      final ByteBuf buf = start(ids.waypoint());
      ProtocolUtils.writeVarInt(buf, WAYPOINT_UNTRACK);
      buf.writeBytes(identifier);
      ProtocolUtils.writeString(buf, "minecraft:default");
      buf.writeBoolean(false);
      ProtocolUtils.writeVarInt(buf, 0);
      out.add(buf);
    }
    for (UUID bossBar : bossBars) {
      final ByteBuf buf = start(ids.bossEvent());
      ProtocolUtils.writeUuid(buf, bossBar);
      ProtocolUtils.writeVarInt(buf, METHOD_REMOVE);
      out.add(buf);
    }
    clear();
    return out;
  }

  private static ByteBuf start(int id) {
    final ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeVarInt(buf, id);
    return buf;
  }

  int trackedCount() {
    return objectives.size() + teams.size() + waypoints.size() + bossBars.size();
  }
}
