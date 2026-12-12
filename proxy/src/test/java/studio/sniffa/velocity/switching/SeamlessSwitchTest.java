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
import static org.junit.jupiter.api.Assertions.assertNull;

import com.velocitypowered.api.network.ProtocolVersion;
import org.junit.jupiter.api.Test;

class SeamlessSwitchTest {

  private static final ProtocolVersion V26 = ProtocolVersion.MINECRAFT_26_2;

  private static SeamlessSwitch.Candidate candidate() {
    return new SeamlessSwitch.Candidate(V26, V26, true, true, true, false, "aaaa", "aaaa");
  }

  @Test
  void eligibleWhenEverythingMatches() {
    assertNull(SeamlessSwitch.ineligible(candidate(), false));
  }

  @Test
  void onlyKnownModernClients() {
    final SeamlessSwitch.Candidate c = candidate();
    assertEquals("client version", SeamlessSwitch.ineligible(new SeamlessSwitch.Candidate(
        ProtocolVersion.MINECRAFT_1_20_2, ProtocolVersion.MINECRAFT_1_20_2, true, true, true,
        false, "aaaa", "aaaa"), false));
    assertEquals("client version", SeamlessSwitch.ineligible(new SeamlessSwitch.Candidate(
        ProtocolVersion.MINECRAFT_1_21_9, ProtocolVersion.MINECRAFT_1_21_9, true, true, true, false,
        "aaaa", "aaaa"), false));
    assertNull(SeamlessSwitch.ineligible(new SeamlessSwitch.Candidate(
        ProtocolVersion.MINECRAFT_1_21_11, ProtocolVersion.MINECRAFT_1_21_11, true, true, true,
        false, "aaaa", "aaaa"), false));
    assertEquals("backend version", SeamlessSwitch.ineligible(new SeamlessSwitch.Candidate(
        V26, ProtocolVersion.MINECRAFT_1_21_11, true, true, true, false, "aaaa", "aaaa"), false));
    assertNull(SeamlessSwitch.ineligible(c, false));
  }

  @Test
  void needsPlayingClientOnServer() {
    assertEquals("not playing on a server", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, false, true, true, false, "aaaa", "aaaa"), false));
    assertEquals("not playing on a server", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, true, false, true, false, "aaaa", "aaaa"), false));
  }

  @Test
  void needsTheKnownPacksAnswer() {
    assertEquals("known packs answer unknown", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, true, true, false, false, "aaaa", "aaaa"), false));
  }

  @Test
  void signedChatOnlyWhenAllowed() {
    final SeamlessSwitch.Candidate online =
        new SeamlessSwitch.Candidate(V26, V26, true, true, true, true, "aaaa", "aaaa");
    assertEquals("signed chat", SeamlessSwitch.ineligible(online, false));
    assertNull(SeamlessSwitch.ineligible(online, true));
  }

  @Test
  void needsMatchingFingerprints() {
    assertEquals("registries differ or destination unknown", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, true, true, true, false, "aaaa", "bbbb"), false));
    assertEquals("registries differ or destination unknown", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, true, true, true, false, "aaaa", null), false));
    assertEquals("registries differ or destination unknown", SeamlessSwitch.ineligible(
        new SeamlessSwitch.Candidate(V26, V26, true, true, true, false, null, null), false));
  }

  @Test
  void configurationListenersKeepTheRegularPath() {
    assertNull(SeamlessSwitch.listenedConfigurationEvent(event -> false));
    assertEquals("PlayerConfigurationEvent", SeamlessSwitch.listenedConfigurationEvent(
        event -> event == com.velocitypowered.api.event.player.configuration.PlayerConfigurationEvent.class));
    assertEquals("PlayerFinishedConfigurationEvent", SeamlessSwitch.listenedConfigurationEvent(
        event -> event == com.velocitypowered.api.event.player.configuration.PlayerFinishedConfigurationEvent.class));
  }
}
