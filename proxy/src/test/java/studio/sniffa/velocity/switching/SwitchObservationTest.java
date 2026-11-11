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

import org.junit.jupiter.api.Test;

class SwitchObservationTest {

  @Test
  void saysWhenSwitchWasSeamless() {
    final SwitchObservation observation =
        new SwitchObservation("player", SwitchObservation.Kind.SWITCH);
    observation.configurationFinished("lobby", "aaaa", "aaaa");
    observation.seamless();
    assertEquals("seamless, registries identical (aaaa)", observation.verdict());
  }

  @Test
  void saysWhySeamlessWasGivenUp() {
    final SwitchObservation observation =
        new SwitchObservation("player", SwitchObservation.Kind.SWITCH);
    observation.seamlessFallback("registries changed");
    observation.configurationFinished("lobby", "aaaa", "bbbb");
    assertEquals("seamless fallback (registries changed), not skippable, registries differ "
        + "(aaaa -> bbbb)", observation.verdict());
  }
}
