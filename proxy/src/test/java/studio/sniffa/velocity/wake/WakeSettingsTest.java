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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electronwill.nightconfig.toml.TomlParser;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WakeSettingsTest {

  @Test
  void readsTheWakeTable() {
    final WakeSettings wake = WakeSettings.read(new TomlParser().parse("""
        [sniffa.wake]
        url = "http://waker:8080/wake"
        token-file = "wake.token"
        servers = ["survival", "creative"]
        hold-on = "lobby"
        timeout-seconds = 120
        starting = "<gray><server> startet"
        refused = "<red>Du darfst <server> nicht starten"
        gave-up = "<red><server> ist nicht hochgekommen"
        """));
    assertEquals("http://waker:8080/wake", wake.url());
    assertEquals("wake.token", wake.tokenFile());
    assertEquals(List.of("survival", "creative"), wake.servers());
    assertEquals("lobby", wake.holdOn());
    assertEquals(120, wake.timeoutSeconds());
    assertEquals("<gray><server> startet", wake.starting());
    assertEquals("<red>Du darfst <server> nicht starten", wake.refused());
    assertEquals("<red><server> ist nicht hochgekommen", wake.gaveUp());
    assertTrue(wake.sleeps("survival"));
    assertFalse(wake.sleeps("lobby"));
  }

  @Test
  void hasDefaultsAndNeedsTheUrl() {
    final WakeSettings wake = WakeSettings.read(new TomlParser().parse("""
        [sniffa.wake]
        url = "http://waker/wake"
        servers = ["survival"]
        """));
    assertNull(wake.tokenFile());
    assertNull(wake.holdOn());
    assertEquals(180, wake.timeoutSeconds());
    assertTrue(wake.starting().contains("<server>"));
    assertTrue(wake.refused().contains("<server>"));
    assertTrue(wake.gaveUp().contains("<server>"));
    assertNull(WakeSettings.read(new TomlParser().parse("[sniffa.wake]\nservers = [\"x\"]\n")));
    assertNull(WakeSettings.read(new TomlParser().parse("bind = \"0.0.0.0:25565\"\n")));
  }

  @Test
  void asksTheWakerWithServerAndPlayer() {
    assertEquals("{\"server\":\"survival\",\"player\":\"Steve\","
        + "\"uuid\":\"00000000-0000-0001-0000-000000000002\"}",
        WakeSettings.requestBody("survival", "Steve", new UUID(1, 2)));
    assertEquals("{\"server\":\"a\\\"b\",\"player\":\"x\",\"uuid\":\"00000000-0000-0000-0000-000000000000\"}",
        WakeSettings.requestBody("a\"b", "x", new UUID(0, 0)));
  }
}
