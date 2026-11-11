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

import java.util.List;
import studio.sniffa.velocity.switching.SeamlessSwitch;

/**
 * What this fork actually changes, listed where the changes are.
 *
 * <p><b>Why a hand-written list.</b> Nothing here can be derived: a patch is code in a dozen places,
 * not a thing that registers itself, so any "automatic" version would be a naming convention nobody
 * remembers to follow. What can be arranged is that the list sits next to the code it describes and
 * is printed at every single boot — a README nobody opens goes stale quietly, whereas this is on the
 * screen of anybody who starts the proxy, including whoever just added a patch and did not add a
 * line here.
 *
 * <p>Only what is <em>in the build</em> belongs here. A patch behind a switch says whether the switch
 * is on, so the line at boot matches what the proxy is doing.
 *
 * <p>And only what <em>changes behaviour</em>. {@link Banner} is a modification to upstream too and
 * the README counts it as rebase surface, but it does not belong in a list whose job is to tell an
 * operator how this proxy differs from the one they know — a banner listing itself is noise, and
 * every entry here should be something that could explain a symptom.
 */
public final class ForkPatches {

  /** The upstream branch this fork diverged from - see the {@code upstream-base} tag. */
  public static final String UPSTREAM_BASE = "upstream/dev/4.0.0";

  /**
   * One change this fork makes to Velocity.
   *
   * @param name what it is, in three words
   * @param what it does, in one sentence, aimed at somebody reading a log at three in the morning
   */
  public record Patch(String name, String what) {
  }

  public static final List<Patch> ACTIVE = List.of(
      new Patch("switch observation",
          "times every server switch, says whether it could have been skipped and which "
              + "registries differ - /perf"),
      new Patch("seamless switching",
          (SeamlessSwitch.enabled() ? "ON" : "off, -D" + SeamlessSwitch.PROPERTY + "=true to enable")
              + " - keeps the client in its world when the destination sends the same registries")
  );

  private ForkPatches() {
  }
}
