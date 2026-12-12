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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.toml.TomlParser;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SniffaSettingsTest {

  private static SniffaSettings.Settings read(String toml, Map<String, String> properties,
      Map<String, String> env) {
    return SniffaSettings.from(new TomlParser().parse(toml), properties::get, env::get);
  }

  @Test
  void everythingIsOffWithoutTheSection() {
    final SniffaSettings.Settings settings = read("bind = \"0.0.0.0:25565\"\n", Map.of(), Map.of());
    assertFalse(settings.seamless());
    assertFalse(settings.signedChat());
    assertEquals(5000, settings.timeoutMillis());
    assertEquals(150, settings.quitGapMillis());
    assertEquals("default", settings.source());
  }

  @Test
  void theSectionTurnsSeamlessSwitchingOn() {
    final SniffaSettings.Settings settings = read("""
        [sniffa.seamless-switch]
        enabled = true
        signed-chat = true
        timeout-ms = 4000
        quit-gap-ms = 100
        """, Map.of(), Map.of());
    assertTrue(settings.seamless());
    assertTrue(settings.signedChat());
    assertEquals(4000, settings.timeoutMillis());
    assertEquals(100, settings.quitGapMillis());
    assertEquals("velocity.toml", settings.source());
  }

  @Test
  void systemPropertyOrEnvironmentWinsOverTheFile() {
    final String on = "[sniffa.seamless-switch]\nenabled = true\nsigned-chat = true\n";
    final SniffaSettings.Settings property = read(on,
        Map.of("sniffa.seamless-switch", "false"), Map.of());
    assertFalse(property.seamless());
    assertTrue(property.signedChat());
    assertEquals("-Dsniffa.seamless-switch", property.source());

    final SniffaSettings.Settings env = read("", Map.of(),
        Map.of("SNIFFA_SEAMLESS_SWITCH", "true", "SNIFFA_SEAMLESS_SWITCH_SIGNED_CHAT", "true"));
    assertTrue(env.seamless());
    assertTrue(env.signedChat());
    assertEquals("SNIFFA_SEAMLESS_SWITCH", env.source());

    final SniffaSettings.Settings timings = read(on,
        Map.of("sniffa.seamless-switch.timeout-ms", "900", "sniffa.seamless-switch.quit-gap-ms", "50"),
        Map.of());
    assertEquals(900, timings.timeoutMillis());
    assertEquals(50, timings.quitGapMillis());
  }
}
