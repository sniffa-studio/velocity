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

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TagSnapshotsTest {

  @Test
  void namesAddedRemovedAndChangedTags() {
    final Map<String, int[]> lobby = Map.of(
        "minecraft:logs", new int[] {1, 2},
        "minecraft:mineable/axe", new int[] {1, 2, 3},
        "nexo:custom", new int[] {9});
    final Map<String, int[]> bau = Map.of(
        "minecraft:logs", new int[] {1, 2},
        "minecraft:mineable/axe", new int[] {1, 2, 3, 4, 5},
        "worldedit:wand", new int[] {7});
    assertEquals(List.of("mineable/axe +2", "-nexo:custom", "+worldedit:wand"),
        TagSnapshots.changes(lobby, bau));
  }

  @Test
  void explainsOnlyTheTagRegistriesThatDiffer() {
    TagSnapshots.remember("lobby-test", Map.of("minecraft:block", Map.of("minecraft:logs", new int[] {1})));
    TagSnapshots.remember("bau-test", Map.of("minecraft:block", Map.of("minecraft:logs", new int[] {1, 2})));
    assertEquals(List.of("block: logs +1"),
        TagSnapshots.explain("lobby-test", "bau-test", List.of("tags minecraft:block", "registry minecraft:biome")));
  }

  @Test
  void saysNothingWithoutBothServers() {
    assertTrue(TagSnapshots.explain(null, "bau-test", List.of("tags minecraft:block")).isEmpty());
  }
}
