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

import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Watches one server switch from the moment the client is told to reconfigure until it is playing
 * again, and writes down what happened.
 *
 * <p>This is the part of a switch a player actually experiences: the screen they stare at going from
 * lobby to a game. From outside the proxy it is one opaque pause. A plugin cannot break it down
 * either - the phases are transitions between internal session handlers, with no API surface. Inside
 * the proxy it costs two timestamps.
 *
 * <p>Two things get recorded, because together they say whether the pause is worth attacking and
 * whether it can be:
 *
 * <ul>
 *   <li><b>How long</b> the switch took, split into the configuration phase and the rest. If the
 *       configuration phase is a rounding error, skipping it buys nothing and this fork has the
 *       wrong target.</li>
 *   <li><b>Whether it was skippable</b> at all - whether the destination sent the client
 *       configuration data it already had. See {@link RegistryFingerprint}.</li>
 * </ul>
 *
 * <p>Observation only. Nothing here changes a switch; it only reports one, so that the change that
 * eventually does is aimed at something measured rather than assumed.
 *
 * <p>The fingerprint covers registry data and tags - everything the configuration phase hands a
 * client that it then keeps. Anything added to that phase in a future Minecraft version has to be
 * folded in as well before the verdict can be trusted to decide a real switch.
 *
 * <p>One instance belongs to one switch, and is only touched from the connection event loops that
 * drive that switch.
 */
public final class SwitchObservation {

  private static final Logger logger = LogManager.getLogger(SwitchObservation.class);

  private final long startNanos = System.nanoTime();
  private final String username;
  private final Kind kind;

  private String serverName = "?";
  private long configFinishedNanos;
  private String previousFingerprint;
  private String currentFingerprint;
  private boolean reported;

  public SwitchObservation(String username, Kind kind) {
    this.username = username;
    this.kind = kind;
  }

  /**
   * Which kind of wait this is.
   *
   * <p>Worth separating even though the phases are the same, because the two are fixed by different
   * work. A slow {@link #LOGIN} points at the backend's startup or at how long it takes to hand a
   * fresh client its world; a slow {@link #SWITCH} is what this fork exists to shorten. Averaging
   * them together would hide both.
   */
  public enum Kind {
    LOGIN("login"),
    SWITCH("switch");

    private final String label;

    Kind(String label) {
      this.label = label;
    }

    @Override
    public String toString() {
      return label;
    }
  }

  /**
   * Records that the destination finished configuring the client.
   *
   * @param serverName          the server being switched to
   * @param previousFingerprint what the client was already holding, or {@code null} on first join
   * @param currentFingerprint  what the destination just sent, or {@code null} if it sent none
   */
  public void configurationFinished(String serverName, String previousFingerprint,
      String currentFingerprint) {
    this.serverName = serverName;
    this.configFinishedNanos = System.nanoTime();
    this.previousFingerprint = previousFingerprint;
    this.currentFingerprint = currentFingerprint;
  }

  /**
   * Records that the player is in the world, and writes the log line.
   *
   * <p>Ignores repeat calls. A switch can end in more ways than it can begin - a disconnect
   * mid-flight, a fallback to another server - and a line per switch is only useful if it really is
   * one line per switch.
   */
  public void finished() {
    if (reported) {
      return;
    }
    reported = true;

    final long totalMillis = millisSince(startNanos);
    final String verdict = verdict();

    if (configFinishedNanos == 0) {
      // The configuration phase never completed, so the split would be a guess. Say what is known.
      logger.info("[{}] {} -> {}: {}ms total, {}", kind, username, serverName, totalMillis, verdict);
      return;
    }

    final long configMillis = millisBetween(startNanos, configFinishedNanos);
    logger.info("[{}] {} -> {}: {}ms total ({}ms configuring, {}ms joining), {}", kind, username,
        serverName, totalMillis, configMillis, totalMillis - configMillis, verdict);
  }

  private String verdict() {
    if (kind == Kind.LOGIN) {
      // A login has no earlier configuration round to be redundant with, so there is nothing to
      // skip and nothing to judge. The timing is the whole point here.
      return "first join";
    }
    if (previousFingerprint == null) {
      return "no earlier fingerprint to compare against";
    }
    if (currentFingerprint == null) {
      return "destination sent no registry data, cannot judge";
    }
    if (previousFingerprint.equals(currentFingerprint)) {
      return "SKIPPABLE, registries identical (" + currentFingerprint + ")";
    }
    return "not skippable, registries differ (" + previousFingerprint + " -> " + currentFingerprint
        + ")";
  }

  private static long millisSince(long fromNanos) {
    return millisBetween(fromNanos, System.nanoTime());
  }

  private static long millisBetween(long fromNanos, long toNanos) {
    return TimeUnit.NANOSECONDS.toMillis(toNanos - fromNanos);
  }
}
