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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The tags each server sent last, so a switch that differs in tags can say which ones.
 */
public final class TagSnapshots {

  private static final int MOST_PER_REGISTRY = 6;
  private static final Map<String, Map<String, Map<String, int[]>>> BY_SERVER = new ConcurrentHashMap<>();

  private TagSnapshots() {
  }

  /**
   * Keeps the tags a server just sent.
   *
   * @param server the server name
   * @param tags the tags by registry
   */
  public static void remember(String server, Map<String, Map<String, int[]>> tags) {
    if (server != null && tags != null && !tags.isEmpty()) {
      BY_SERVER.put(server, tags);
    }
  }

  /**
   * Names the tags that differ between two servers, for each tag registry that differs.
   *
   * @param from the server the player came from
   * @param to the server the player went to
   * @param differingParts the parts of the fingerprint that differ
   * @return one line per differing tag registry
   */
  public static List<String> explain(String from, String to, List<String> differingParts) {
    final Map<String, Map<String, int[]>> before = from == null ? null : BY_SERVER.get(from);
    final Map<String, Map<String, int[]>> after = to == null ? null : BY_SERVER.get(to);
    final List<String> out = new ArrayList<>();
    if (before == null || after == null) {
      return out;
    }
    for (String part : differingParts) {
      if (!part.startsWith("tags ")) {
        continue;
      }
      final String registry = part.substring(5);
      final List<String> changes = changes(before.getOrDefault(registry, Map.of()),
          after.getOrDefault(registry, Map.of()));
      if (changes.isEmpty()) {
        continue;
      }
      final int more = changes.size() - MOST_PER_REGISTRY;
      final String shown = String.join(", ", changes.subList(0, Math.min(MOST_PER_REGISTRY, changes.size())));
      out.add(shortName(registry) + ": " + shown + (more > 0 ? " and " + more + " more" : ""));
    }
    return out;
  }

  static List<String> changes(Map<String, int[]> before, Map<String, int[]> after) {
    final TreeSet<String> names = new TreeSet<>(before.keySet());
    names.addAll(after.keySet());
    final List<String> out = new ArrayList<>();
    for (String name : names) {
      final int[] was = before.get(name);
      final int[] now = after.get(name);
      if (was == null) {
        out.add("+" + shortName(name));
      } else if (now == null) {
        out.add("-" + shortName(name));
      } else if (!Arrays.equals(was, now)) {
        final int delta = now.length - was.length;
        out.add(shortName(name) + (delta == 0 ? " changed" : (delta > 0 ? " +" : " ") + delta));
      }
    }
    return out;
  }

  private static String shortName(String name) {
    return name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
  }
}
