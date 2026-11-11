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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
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

  private static final SwitchStatistics STATISTICS = new SwitchStatistics();

  private final long startNanos = System.nanoTime();
  private final String username;
  private final Kind kind;

  private final List<Mark> marks = new ArrayList<>();

  private String serverName = "?";
  private String previousFingerprint;
  private String currentFingerprint;
  private List<String> differingParts = List.of();
  private List<String> tagDetails = List.of();
  private boolean reported;
  private boolean seamless;
  private String seamlessFallback;

  private record Mark(String label, long nanos) {
  }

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
   * Records that a named stage of the wait just ended.
   *
   * <p>The coarse split into configuring and joining was enough to find where the time goes between
   * a switch and a login; it is not enough to find where it goes inside either. Marks let a phase be
   * cut further without this class having to know what the phases are - each one reports the time
   * since the previous mark, so the numbers always add up to the total.
   *
   * <p>Cheap enough to leave in: a nanosecond read and a two-field append, on a path that already
   * involves several network round trips.
   *
   * @param label what just finished
   */
  public void mark(String label) {
    marks.add(new Mark(label, System.nanoTime()));
  }

  public void partsCompared(Map<String, String> previous, Map<String, String> current) {
    differingParts = differing(previous, current);
  }

  public void tagsCompared(String fromServer, String toServer) {
    tagDetails = TagSnapshots.explain(fromServer, toServer, differingParts);
  }

  private static List<String> differing(Map<String, String> previous, Map<String, String> current) {
    if (previous == null || current == null || previous.isEmpty() || current.isEmpty()) {
      return List.of();
    }
    final TreeSet<String> names = new TreeSet<>(previous.keySet());
    names.addAll(current.keySet());
    final List<String> out = new ArrayList<>();
    for (String name : names) {
      if (!Objects.equals(previous.get(name), current.get(name))) {
        out.add(name);
      }
    }
    return out;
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
    this.previousFingerprint = previousFingerprint;
    this.currentFingerprint = currentFingerprint;
    mark("configuring");
  }

  /**
   * Records that the client never left its world: the proxy configured the destination itself.
   */
  public void seamless() {
    seamless = true;
  }

  /**
   * Records that a seamless switch was attempted and given up on.
   *
   * @param reason why, in a few words
   */
  public void seamlessFallback(String reason) {
    seamlessFallback = reason;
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
    final Map<String, Long> phases = phaseMillis();
    final String verdict = verdict();

    logger.info("[{}] {} -> {}: {}ms total [{}], {}", kind, username, serverName, totalMillis,
        render(phases), verdict);
    STATISTICS.record(serverName, kind, totalMillis, phases);
  }

  /**
   * The running history of everything measured so far. Static because there is one proxy and the
   * question it answers - "is this normal for this server" - is about the proxy, not about any one
   * player's connection.
   *
   * @return the statistics
   */
  public static SwitchStatistics statistics() {
    return STATISTICS;
  }

  /**
   * How long each phase took, in the order they happened.
   *
   * <p>Insertion-ordered so a reader sees the sequence rather than an alphabet, and so the trailing
   * "joining" stays where it belongs - at the end.
   */
  private Map<String, Long> phaseMillis() {
    final Map<String, Long> phases = new LinkedHashMap<>();
    long previous = startNanos;
    for (Mark mark : marks) {
      phases.put(mark.label(), millisBetween(previous, mark.nanos()));
      previous = mark.nanos();
    }
    phases.put("joining", millisSince(previous));
    return phases;
  }

  /**
   * Renders the phases as "label Xms" in order.
   *
   * <p>The trailing "joining" is not a mark - it runs from the final mark to the end. Written this
   * way the parts always sum to the total, so a phase nobody marked shows up as one large
   * unexplained block rather than as numbers that quietly do not add up.
   */
  private static String render(Map<String, Long> phases) {
    final StringBuilder out = new StringBuilder();
    for (Map.Entry<String, Long> phase : phases.entrySet()) {
      if (out.length() > 0) {
        out.append(", ");
      }
      out.append(phase.getKey()).append(' ').append(phase.getValue()).append("ms");
    }
    return out.toString();
  }

  String verdict() {
    if (seamless) {
      return "seamless, registries identical (" + currentFingerprint + ")";
    }
    if (seamlessFallback != null) {
      return "seamless fallback (" + seamlessFallback + "), " + comparison();
    }
    return comparison();
  }

  private String comparison() {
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
        + ")" + differingSummary();
  }

  private String differingSummary() {
    if (differingParts.isEmpty()) {
      return "";
    }
    final int shown = Math.min(8, differingParts.size());
    final String listed = String.join(", ", differingParts.subList(0, shown));
    final int more = differingParts.size() - shown;
    final String details = tagDetails.isEmpty() ? "" : " — " + String.join("; ", tagDetails);
    return " in " + listed + (more > 0 ? " and " + more + " more" : "") + details;
  }

  private static long millisSince(long fromNanos) {
    return millisBetween(fromNanos, System.nanoTime());
  }

  private static long millisBetween(long fromNanos, long toNanos) {
    return TimeUnit.NANOSECONDS.toMillis(toNanos - fromNanos);
  }
}
