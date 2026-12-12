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

package studio.sniffa.velocity.wake;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Servers that may be asleep, from {@code [sniffa.wake]} in velocity.toml, and the waker to call.
 *
 * @param url the waker, called with a POST of {@code {"server", "player", "uuid"}}; any 2xx answer
 *     means the server is starting, anything else that the player may not wake it
 * @param tokenFile a file whose content is sent as a bearer token, or null
 * @param servers the servers that may be asleep
 * @param holdOn the server or group a player waits on when they have no server yet, or null
 * @param timeoutSeconds how long a player waits before giving up
 * @param starting the action bar while waiting, MiniMessage with {@code <server>} and
 *     {@code <seconds>}
 * @param refused the message when the waker does not start the server, with {@code <server>}
 * @param gaveUp the message when the server did not answer in time, with {@code <server>}
 */
public record WakeSettings(String url, @Nullable String tokenFile, List<String> servers,
    @Nullable String holdOn, int timeoutSeconds, String starting, String refused, String gaveUp) {

  private static final String DEFAULT_STARTING =
      "<gray><server> is starting, you will be moved over (<seconds>s)";
  private static final String DEFAULT_REFUSED = "<red><server> could not be started.";
  private static final String DEFAULT_GAVE_UP = "<red><server> did not start in time.";

  /**
   * Whether a server may be asleep.
   *
   * @param server the server name
   * @return true if it is listed
   */
  public boolean sleeps(String server) {
    return servers.contains(server);
  }

  /**
   * Reads {@code [sniffa.wake]}.
   *
   * @param config the parsed velocity.toml, or null
   * @return the settings, or null when the table or its url is missing
   */
  public static @Nullable WakeSettings read(@Nullable UnmodifiableConfig config) {
    final UnmodifiableConfig table = config == null ? null : config.get("sniffa.wake");
    if (table == null) {
      return null;
    }
    final String url = table.get("url");
    if (url == null || url.isBlank()) {
      return null;
    }
    final List<String> servers = new ArrayList<>();
    for (final Object server : table.<List<?>>getOrElse("servers", List.of())) {
      servers.add(String.valueOf(server));
    }
    final Number timeout = table.getOrElse("timeout-seconds", 180);
    return new WakeSettings(url, table.get("token-file"), List.copyOf(servers), table.get("hold-on"),
        timeout.intValue(), table.getOrElse("starting", DEFAULT_STARTING),
        table.getOrElse("refused", DEFAULT_REFUSED), table.getOrElse("gave-up", DEFAULT_GAVE_UP));
  }

  /**
   * The JSON the waker receives.
   *
   * @param server the server to wake
   * @param player the player's name
   * @param uuid the player's id
   * @return the request body
   */
  public static String requestBody(String server, String player, UUID uuid) {
    return "{\"server\":" + quote(server) + ",\"player\":" + quote(player) + ",\"uuid\":"
        + quote(uuid.toString()) + "}";
  }

  private static String quote(String text) {
    final StringBuilder out = new StringBuilder("\"");
    for (final char c : text.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }
}
