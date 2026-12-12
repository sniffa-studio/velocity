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

package studio.sniffa.velocity;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import studio.sniffa.velocity.groups.ServerGroups;
import studio.sniffa.velocity.wake.WakeSettings;

/**
 * The fork's own settings, read from the {@code [sniffa]} section of {@code velocity.toml}.
 *
 * <p>A system property or environment variable still wins over the file, so a proxy started
 * with {@code -Dsniffa.seamless-switch=false} stays off whatever the file says.
 */
public final class SniffaSettings {

  /**
   * What the fork does.
   *
   * @param seamless whether servers are switched without the configuration state when possible
   * @param signedChat whether online-mode players with signed chat may switch seamlessly
   * @param timeoutMillis how long a seamless switch may wait for the destination
   * @param quitGapMillis how long the previous server gets to handle the quit before the join
   * @param source where {@code seamless} came from
   * @param groups the server groups by name
   * @param wake the servers that may sleep and their waker, or null
   */
  public record Settings(boolean seamless, boolean signedChat, long timeoutMillis,
      long quitGapMillis, String source, Map<String, ServerGroups.Group> groups,
      @Nullable WakeSettings wake) {
  }

  private static final String PROPERTY = "sniffa.seamless-switch";
  private static final String ENV = "SNIFFA_SEAMLESS_SWITCH";
  private static final Logger LOGGER = LogManager.getLogger(SniffaSettings.class);

  private static volatile Settings current = from(null, System::getProperty, System::getenv);

  private SniffaSettings() {
  }

  /**
   * The settings in force.
   *
   * @return the current settings
   */
  public static Settings current() {
    return current;
  }

  /**
   * Reads the {@code [sniffa]} section of the proxy's configuration file and applies it. Called
   * once at startup and again on every reload; a file that cannot be read keeps what was there.
   *
   * @param configFile the path of {@code velocity.toml}
   */
  public static void load(Path configFile) {
    try {
      final String text = Files.readString(configFile, StandardCharsets.UTF_8);
      current = from(new TomlParser().parse(text), System::getProperty, System::getenv);
    } catch (IOException | RuntimeException unreadable) {
      LOGGER.warn("[sniffa] could not read the [sniffa] section of {}, keeping the current settings",
          configFile, unreadable);
    }
    LOGGER.info("[sniffa] seamless switching {} ({}), signed chat {}",
        current.seamless() ? "ON" : "off", current.source(), current.signedChat() ? "on" : "off");
    for (final ServerGroups.Group group : current.groups().values()) {
      LOGGER.info("[sniffa] group {}: {} ({}{})", group.name(), String.join(", ", group.servers()),
          group.strategy().name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
          group.strategy() == ServerGroups.Strategy.FILL ? ", up to " + group.maxPlayers() : "");
    }
    final WakeSettings wake = current.wake();
    if (wake != null) {
      LOGGER.info("[sniffa] wake {} through {}{}", String.join(", ", wake.servers()), wake.url(),
          wake.holdOn() == null ? "" : ", waiting on " + wake.holdOn());
    }
  }

  /**
   * Works out the settings from a parsed configuration file and the process' own switches.
   *
   * @param config the parsed {@code velocity.toml}, or null when there is none
   * @param properties looks up a system property
   * @param env looks up an environment variable
   * @return the settings
   */
  static Settings from(@Nullable UnmodifiableConfig config, Function<String, String> properties,
      Function<String, String> env) {
    final UnmodifiableConfig section = config == null ? null : config.get("sniffa.seamless-switch");
    final String propertyOn = properties.apply(PROPERTY);
    final String envOn = env.apply(ENV);
    final Boolean fileOn = section == null ? null : section.get("enabled");
    final boolean seamless;
    final String source;
    if (propertyOn != null) {
      seamless = Boolean.parseBoolean(propertyOn);
      source = "-D" + PROPERTY;
    } else if (envOn != null) {
      seamless = Boolean.parseBoolean(envOn);
      source = ENV;
    } else if (fileOn != null) {
      seamless = fileOn;
      source = "velocity.toml";
    } else {
      seamless = false;
      source = "default";
    }
    final boolean signedChat = flag(properties.apply(PROPERTY + ".signed-chat"),
        env.apply(ENV + "_SIGNED_CHAT"), section == null ? null : section.get("signed-chat"));
    final long timeout = number(properties.apply(PROPERTY + ".timeout-ms"),
        section == null ? null : section.get("timeout-ms"), 5000);
    final long quitGap = number(properties.apply(PROPERTY + ".quit-gap-ms"),
        section == null ? null : section.get("quit-gap-ms"), 150);
    return new Settings(seamless, signedChat, timeout, quitGap, source,
        Map.copyOf(ServerGroups.read(config)), WakeSettings.read(config));
  }

  private static boolean flag(@Nullable String property, @Nullable String env,
      @Nullable Boolean file) {
    if (property != null) {
      return Boolean.parseBoolean(property);
    }
    if (env != null) {
      return Boolean.parseBoolean(env);
    }
    return file != null && file;
  }

  private static long number(@Nullable String property, @Nullable Number file, long fallback) {
    if (property != null) {
      try {
        return Long.parseLong(property.trim());
      } catch (NumberFormatException ignored) {
        return fallback;
      }
    }
    return file == null ? fallback : file.longValue();
  }
}
