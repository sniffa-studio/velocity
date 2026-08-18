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

package studio.sniffa.velocity.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import studio.sniffa.velocity.switching.SwitchObservation;

/**
 * Shows how long players actually wait, per server.
 *
 * <p>The measurements existed before this command and went straight into the log, which meant the
 * only way to answer "is the lobby slow again" was to open a shell on the host and grep a container.
 * That is enough friction that nobody checks, and a number nobody checks is not a measurement.
 *
 * <p>Reads only. There is no argument, nothing to reset and nothing to configure - it prints what
 * has happened since the proxy started and that is the whole of it.
 */
public final class PerfCommand {

  private static final String PERMISSION = "velocity.command.perf";

  private PerfCommand() {
  }

  /**
   * Builds the command.
   *
   * @return the command
   */
  public static BrigadierCommand create() {
    final LiteralArgumentBuilder<CommandSource> node = BrigadierCommand
        .literalArgumentBuilder("perf")
        // Same shape as Velocity's own built-ins: console always, players only when granted.
        .requires(source -> source.getPermissionValue(PERMISSION) != Tristate.FALSE)
        .executes(context -> {
          final CommandSource source = context.getSource();
          final List<String> lines = SwitchObservation.statistics().render();

          if (lines.isEmpty()) {
            source.sendMessage(Component.text(
                "Nothing measured yet - nobody has joined or switched since the proxy started.",
                NamedTextColor.GRAY));
            return 1;
          }

          source.sendMessage(Component.text("Wait times per server, worst first:",
              NamedTextColor.GREEN));
          for (String line : lines) {
            source.sendMessage(Component.text(line, NamedTextColor.GRAY));
          }
          return 1;
        });
    return new BrigadierCommand(node);
  }
}
