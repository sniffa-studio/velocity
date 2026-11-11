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

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * The first thing anybody sees when this proxy starts.
 *
 * <p><b>It exists to answer one question before it is asked: is this Velocity?</b> It is not, and
 * the whole risk of running a fork is somebody debugging it as though it were - reading upstream
 * source that does not match, reporting a bug to a project that does not have it, or assuming a
 * behaviour is stock when it is ours. A log that opens with "Booting up Velocity" invites exactly
 * that. This one says whose build it is, what it was forked from, and what has been changed, in the
 * place where anybody investigating anything is already looking.
 *
 * <p><b>Printed to stdout rather than through the logger</b>, and that is the only reason it is not
 * a log call: log4j prefixes every line with a timestamp and a level, which would put one in the
 * middle of each row of the wordmark. It runs before the logging system has anything to say, so
 * there is nothing for it to interleave with.
 *
 * <p>Colour is on by default even though the container has no TTY. That looks like the wrong way
 * round, but these logs are read through {@code docker logs} in a terminal that renders escapes
 * perfectly well, and auto-detecting the container's own TTY would switch colour off for the one
 * way anybody actually looks at them. {@code -Dsniffa.banner=plain} turns it off for anything that
 * pipes the output somewhere it would only be noise.
 */
public final class Banner {

  /** Sniffa green, from the same palette the network's in-game text uses. */
  static final String GREEN = "\u001B[38;2;46;139;87m";
  /** The brighter green, for the wordmark itself. */
  static final String BRIGHT = "\u001B[38;2;78;196;113m";
  /** The quiet grey - deliberately not #555555, which is unreadable on a dark background. */
  static final String QUIET = "\u001B[38;2;139;156;146m";
  static final String WHITE = "\u001B[38;2;255;255;255m";
  static final String RESET = "\u001B[0m";

  private static final String[] WORDMARK = {
      "██████ ███    ██ ██ ███████ ███████  █████ ",
      "██     ████   ██ ██ ██      ██      ██   ██",
      "██████ ██ ██  ██ ██ █████   █████   ███████",
      "    ██ ██  ██ ██ ██ ██      ██      ██   ██",
      "██████ ██   ████ ██ ██      ██      ██   ██",
  };

  private Banner() {
  }

  /**
   * Prints the banner.
   *
   * @param velocityVersion what upstream calls itself, kept verbatim - a question about Velocity's
   *     own behaviour still needs Velocity's own version number, and hiding it behind our name
   *     would make this fork harder to support rather than easier
   */
  public static void print(String velocityVersion) {
    boolean colour = colour();

    StringBuilder out = new StringBuilder("\n");
    for (String row : WORDMARK) {
      out.append(paint(colour, BRIGHT, "  " + row)).append('\n');
    }

    out.append('\n');
    out.append(paint(colour, GREEN, "  sniffa-velocity"))
        .append(paint(colour, QUIET, "  ·  a fork of Velocity " + velocityVersion))
        .append('\n');
    out.append(paint(colour, QUIET, "  forked from " + ForkPatches.UPSTREAM_BASE))
        .append('\n');

    out.append('\n');
    int count = ForkPatches.ACTIVE.size();
    out.append(paint(colour, WHITE,
            "  " + count + (count == 1 ? " patch" : " patches") + " on top of upstream"))
        .append('\n');
    for (ForkPatches.Patch patch : ForkPatches.ACTIVE) {
      out.append(paint(colour, GREEN, "    " + patch.name()))
          .append(paint(colour, QUIET, "  —  " + patch.what()))
          .append('\n');
    }
    out.append('\n');

    // **Written as UTF-8 explicitly, not through System.out.** The wordmark is block-drawing
    // characters and the separator is a middle dot, and System.out encodes with whatever the JVM
    // decided the platform charset was. A container with no LANG set decides that is ASCII, and
    // every one of those characters becomes a question mark - a banner that renders beautifully in
    // a test and is a wall of noise in production, which is the worst version of a thing like this.
    write(out);
  }

  static boolean colour() {
    return !"plain".equalsIgnoreCase(System.getProperty("sniffa.banner", ""));
  }

  static void write(CharSequence text) {
    PrintStream utf8 = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
    utf8.print(text);
    utf8.flush();
  }

  static String paint(boolean colour, String code, String text) {
    return colour ? code + text + RESET : text;
  }
}
