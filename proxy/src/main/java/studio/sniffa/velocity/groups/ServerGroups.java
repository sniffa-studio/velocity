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

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Groups of interchangeable servers, from {@code [sniffa.groups.<name>]} in velocity.toml.
 *
 * <p>A player headed for any server of a group, on login or after being kicked, is sent to the
 * member the group's strategy picks instead, among the members that answered the last ping.
 */
public final class ServerGroups {

  /** How a group chooses one of its servers. */
  public enum Strategy {
    /** The member with the fewest players. */
    LEAST_PLAYERS,
    /** The first member, in the listed order, below {@code max-players}; then the emptiest. */
    FILL,
    /** The first member that is up, in the listed order. */
    FIRST
  }

  /**
   * One group.
   *
   * @param name the group's name
   * @param servers its servers, in order
   * @param strategy how it picks one
   * @param maxPlayers the limit {@link Strategy#FILL} fills each server to
   */
  public record Group(String name, List<String> servers, Strategy strategy, int maxPlayers) {
  }

  private ServerGroups() {
  }

  /**
   * Reads every {@code [sniffa.groups.<name>]} table.
   *
   * @param config the parsed velocity.toml, or null
   * @return the groups by name, in file order
   */
  public static Map<String, Group> read(@Nullable UnmodifiableConfig config) {
    final Map<String, Group> groups = new LinkedHashMap<>();
    final UnmodifiableConfig section = config == null ? null : config.get("sniffa.groups");
    if (section == null) {
      return groups;
    }
    for (final UnmodifiableConfig.Entry entry : section.entrySet()) {
      if (!(entry.getValue() instanceof UnmodifiableConfig table)) {
        continue;
      }
      final List<String> servers = new ArrayList<>();
      final List<?> listed = table.getOrElse("servers", List.of());
      for (final Object server : listed) {
        servers.add(String.valueOf(server));
      }
      final String strategy = table.getOrElse("strategy", "least-players");
      final Number maxPlayers = table.getOrElse("max-players", 0);
      groups.put(entry.getKey(), new Group(entry.getKey(), List.copyOf(servers),
          Strategy.valueOf(strategy.toUpperCase(Locale.ROOT).replace('-', '_')),
          maxPlayers.intValue()));
    }
    return groups;
  }

  /**
   * The group a server belongs to.
   *
   * @param groups the groups
   * @param server a server name
   * @return its group, or null if it is in none
   */
  public static @Nullable Group groupOf(Map<String, Group> groups, String server) {
    for (final Group group : groups.values()) {
      if (group.servers().contains(server)) {
        return group;
      }
    }
    return null;
  }

  /**
   * Picks the member a player should go to.
   *
   * @param group the group
   * @param players how many players a server has
   * @param up the members that answered the last ping
   * @param leaving a member the player is being moved away from, never picked
   * @return the member, or null if none is up
   */
  public static @Nullable String pick(Group group, Function<String, Integer> players,
      Set<String> up, @Nullable String leaving) {
    final List<String> candidates = new ArrayList<>();
    for (final String server : group.servers()) {
      if (up.contains(server) && !server.equals(leaving)) {
        candidates.add(server);
      }
    }
    if (candidates.isEmpty()) {
      return null;
    }
    final Comparator<String> emptiest = Comparator.comparingInt(server -> count(players, server));
    return switch (group.strategy()) {
      case FIRST -> candidates.get(0);
      case FILL -> candidates.stream()
          .filter(server -> group.maxPlayers() <= 0 || count(players, server) < group.maxPlayers())
          .findFirst()
          .orElseGet(() -> candidates.stream().min(emptiest).orElseThrow());
      case LEAST_PLAYERS -> candidates.stream().min(emptiest).orElseThrow();
    };
  }

  private static int count(Function<String, Integer> players, String server) {
    final Integer count = players.apply(server);
    return count == null ? 0 : count;
  }
}
