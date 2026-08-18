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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Decides whether a server switch could have skipped the configuration state, and says so in the
 * log.
 *
 * <p>Deliberately observation only, for now. From Minecraft 1.20.2 on, Velocity puts a switching
 * client back through the configuration state - {@code ClientPlaySessionHandler} notes in passing
 * that "Config state clears everything in the client", and that clearing is the loading screen a
 * player sees between our lobby and a game. Skipping it is the point of this fork; sending a player
 * into a world their client is quietly desynced from is the way that goes wrong.
 *
 * <p>So the gate ships before the change it gates. It costs a hash per switch and changes nothing,
 * and in exchange the log answers the question the change depends on: how often are two of our
 * servers actually telling a client the same thing? On a network whose servers run different
 * Minecraft versions the honest answer may be "never", and that is worth knowing before writing the
 * hard half.
 *
 * <p>Known gap: only registry data is fingerprinted, not tags. Tags arrive decoded into a map rather
 * than as a payload we can hash, so covering them means changing an upstream packet class, and this
 * stage is not worth an upstream edit. Two servers whose registries match but whose tags differ
 * would be reported here as eligible. Before any of this decides a real switch, tags have to be in
 * the fingerprint.
 */
public final class SeamlessSwitch {

  private static final Logger logger = LogManager.getLogger(SeamlessSwitch.class);

  private SeamlessSwitch() {
  }

  /**
   * Reports whether a completed configuration round would have been skippable.
   *
   * @param username     the player who switched, for the log line
   * @param serverName   the server they switched to
   * @param previousPrint the fingerprint the client was already holding, or {@code null} on first join
   * @param currentPrint  the fingerprint the destination just sent, or {@code null} if it sent none
   */
  public static void report(String username, String serverName,
                            String previousPrint, String currentPrint) {
    if (previousPrint == null) {
      // First join. There was no configuration state to skip, so there is nothing to report.
      return;
    }
    if (currentPrint == null) {
      logger.info("[seamless] {} -> {}: destination sent no registry data, cannot judge", username,
          serverName);
      return;
    }
    if (previousPrint.equals(currentPrint)) {
      logger.info("[seamless] {} -> {}: ELIGIBLE, registries identical ({})", username, serverName,
          currentPrint);
    } else {
      logger.info("[seamless] {} -> {}: not eligible, registries differ ({} -> {})", username,
          serverName, previousPrint, currentPrint);
    }
  }
}
