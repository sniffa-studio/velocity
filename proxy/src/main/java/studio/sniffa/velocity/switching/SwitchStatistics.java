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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps what {@link SwitchObservation} measures, instead of only printing it.
 *
 * <p>A log line answers "how long did that one take". It does not answer "is this normal", which is
 * the question anybody actually has, and reconstructing it from logs means grepping a container at
 * the moment you least want to. Holding the last few hundred samples answers it directly, and
 * cheaply enough that there is no reason not to.
 *
 * <p><b>Median rather than mean</b>, because these numbers have a long tail by nature - one player
 * on a bad connection pulls a mean somewhere nobody lives. The worst sample is kept alongside, since
 * that is the one a player complained about.
 *
 * <p>Bounded on purpose. A proxy runs for weeks; anything that grows per switch eventually becomes
 * the problem it was measuring. Each series keeps its most recent {@value #WINDOW} samples and
 * forgets the rest, which also means the numbers describe the server as it is now rather than as it
 * was before the last restart.
 */
public final class SwitchStatistics {

  /**
   * How many samples each series keeps. Enough for a median that does not swing on one bad
   * connection, small enough that a proxy holding a dozen series never notices the memory.
   */
  private static final int WINDOW = 200;

  private final Map<String, Series> series = new ConcurrentHashMap<>();

  /**
   * Records one finished wait.
   *
   * @param serverName   the server involved
   * @param kind         login or switch
   * @param totalMillis  how long it took end to end
   * @param phaseMillis  how long each named phase took, in order
   */
  public void record(String serverName, SwitchObservation.Kind kind, long totalMillis,
      Map<String, Long> phaseMillis) {
    series.computeIfAbsent(kind + " " + serverName, key -> new Series())
        .add(totalMillis, phaseMillis);
  }

  /**
   * Renders one line per series, worst median first.
   *
   * <p>Sorted that way because the list is read to find out what to fix, and the thing to fix is
   * almost always at the top.
   *
   * @return the rendered lines, or an empty list if nothing has been measured yet
   */
  public List<String> render() {
    final List<Map.Entry<String, Series>> entries = new ArrayList<>(series.entrySet());
    entries.sort(Comparator.comparingLong((Map.Entry<String, Series> e) -> e.getValue().median())
        .reversed());

    final List<String> lines = new ArrayList<>(entries.size());
    for (Map.Entry<String, Series> entry : entries) {
      final Series s = entry.getValue();
      lines.add(String.format("%-28s %4d samples   median %6s   worst %6s   %s",
          entry.getKey(), s.count(), millis(s.median()), millis(s.worst()), s.dominantPhase()));
    }
    return lines;
  }

  private static String millis(long value) {
    return value >= 1000 ? String.format("%.1fs", value / 1000.0) : value + "ms";
  }

  /**
   * One server-and-kind's recent history.
   *
   * <p>Synchronised wholesale rather than cleverly: switches finish on several different event
   * loops, they happen a handful of times a minute at most, and a lock held for the length of a list
   * append cannot plausibly matter. Being obviously correct is worth more here than being fast.
   */
  private static final class Series {

    private final List<Long> totals = new ArrayList<>();
    private final Map<String, List<Long>> phases = new LinkedHashMap<>();
    private long worst;

    synchronized void add(long totalMillis, Map<String, Long> phaseMillis) {
      append(totals, totalMillis);
      for (Map.Entry<String, Long> phase : phaseMillis.entrySet()) {
        append(phases.computeIfAbsent(phase.getKey(), key -> new ArrayList<>()), phase.getValue());
      }
      worst = Math.max(worst, totalMillis);
    }

    private static void append(List<Long> values, long value) {
      values.add(value);
      if (values.size() > WINDOW) {
        values.remove(0);
      }
    }

    synchronized int count() {
      return totals.size();
    }

    synchronized long median() {
      return medianOf(totals);
    }

    synchronized long worst() {
      return worst;
    }

    /**
     * Names the phase that owns most of the median, with its share.
     *
     * <p>This is the line's actual payload. "3.6s" tells you something is slow; "configuring 91%"
     * tells you where to look, which is the difference between a number and a lead.
     */
    synchronized String dominantPhase() {
      final long total = medianOf(totals);
      if (total <= 0) {
        return "";
      }
      String worstLabel = "";
      long worstValue = -1;
      for (Map.Entry<String, List<Long>> phase : phases.entrySet()) {
        final long value = medianOf(phase.getValue());
        if (value > worstValue) {
          worstValue = value;
          worstLabel = phase.getKey();
        }
      }
      return worstValue <= 0 ? "" : worstLabel + " " + (worstValue * 100 / total) + "%";
    }

    private static long medianOf(List<Long> values) {
      if (values.isEmpty()) {
        return 0;
      }
      final List<Long> sorted = new ArrayList<>(values);
      sorted.sort(null);
      return sorted.get(sorted.size() / 2);
    }
  }
}
