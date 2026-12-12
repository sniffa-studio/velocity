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

package studio.sniffa.velocity.groups;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.electronwill.nightconfig.toml.TomlParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import studio.sniffa.velocity.groups.ServerGroups.Group;
import studio.sniffa.velocity.groups.ServerGroups.Strategy;

class ServerGroupsTest {

  private static final Group LOBBY = new Group("lobby", List.of("lobby-1", "lobby-2", "lobby-3"),
      Strategy.LEAST_PLAYERS, 0);

  @Test
  void leastPlayersTakesTheEmptiestServerThatIsUp() {
    final Map<String, Integer> players = Map.of("lobby-1", 30, "lobby-2", 4, "lobby-3", 1);
    assertEquals("lobby-3", ServerGroups.pick(LOBBY, players::get, Set.of("lobby-1", "lobby-2", "lobby-3"), null));
    assertEquals("lobby-2", ServerGroups.pick(LOBBY, players::get, Set.of("lobby-1", "lobby-2"), null));
  }

  @Test
  void fillKeepsFillingTheFirstServerUntilItIsFull() {
    final Group fill = new Group("lobby", LOBBY.servers(), Strategy.FILL, 20);
    assertEquals("lobby-1", ServerGroups.pick(fill, Map.of("lobby-1", 19, "lobby-2", 0, "lobby-3", 0)::get,
        Set.copyOf(LOBBY.servers()), null));
    assertEquals("lobby-2", ServerGroups.pick(fill, Map.of("lobby-1", 20, "lobby-2", 3, "lobby-3", 0)::get,
        Set.copyOf(LOBBY.servers()), null));
    assertEquals("lobby-3", ServerGroups.pick(fill, Map.of("lobby-1", 25, "lobby-2", 23, "lobby-3", 21)::get,
        Set.copyOf(LOBBY.servers()), null));
  }

  @Test
  void firstTakesTheFirstServerThatIsUpAndNeverTheOneBeingLeft() {
    final Group first = new Group("lobby", LOBBY.servers(), Strategy.FIRST, 0);
    final Map<String, Integer> players = Map.of("lobby-1", 0, "lobby-2", 0, "lobby-3", 0);
    assertEquals("lobby-2", ServerGroups.pick(first, players::get, Set.of("lobby-2", "lobby-3"), null));
    assertEquals("lobby-3", ServerGroups.pick(first, players::get, Set.of("lobby-2", "lobby-3"), "lobby-2"));
    assertNull(ServerGroups.pick(first, players::get, Set.of("lobby-1"), "lobby-1"));
  }

  @Test
  void readsGroupsFromTheSniffaSection() {
    final Map<String, Group> groups = ServerGroups.read(new TomlParser().parse("""
        [sniffa.groups.lobby]
        servers = ["lobby-1", "lobby-2"]
        strategy = "fill"
        max-players = 50

        [sniffa.groups.games]
        servers = ["pillars-1"]
        """));
    assertEquals(new Group("lobby", List.of("lobby-1", "lobby-2"), Strategy.FILL, 50), groups.get("lobby"));
    assertEquals(new Group("games", List.of("pillars-1"), Strategy.LEAST_PLAYERS, 0), groups.get("games"));
    assertEquals(Map.of(), ServerGroups.read(new TomlParser().parse("bind = \"0.0.0.0:25565\"\n")));
  }

  @Test
  void findsTheGroupOfEachServer() {
    final Map<String, Group> groups = Map.of("lobby", LOBBY);
    assertEquals(LOBBY, ServerGroups.groupOf(groups, "lobby-2"));
    assertNull(ServerGroups.groupOf(groups, "bau-1"));
  }
}
