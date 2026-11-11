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

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import java.net.InetSocketAddress;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * The block printed once the proxy is up: how long it took, what it runs and whether the servers
 * behind it answer.
 */
public final class StartupReport {

  private static final long PING_TIMEOUT_SECONDS = 2;
  private static final String FAIL = "\u001B[38;2;201;56;31m";

  private StartupReport() {
  }

  /**
   * Pings every registered server and prints the report on a daemon thread, so the console is
   * not held up by a server that does not answer.
   *
   * @param server the proxy
   * @param bootSeconds how long the start took
   */
  public static void printWhenReady(VelocityServer server, double bootSeconds) {
    Thread thread = new Thread(() -> print(server, bootSeconds), "sniffa-startup-report");
    thread.setDaemon(true);
    thread.start();
  }

  private static void print(VelocityServer server, double bootSeconds) {
    final boolean colour = Banner.colour();
    final List<String> servers = pingAll(server, colour);
    final String plugins = server.getPluginManager().getPlugins().stream()
        .map(PluginContainer::getDescription)
        .filter(description -> !"velocity".equals(description.getId()))
        .sorted(Comparator.comparing(description -> description.getId()))
        .map(description -> description.getId() + description.getVersion().map(v -> " " + v).orElse(""))
        .collect(Collectors.joining(" · "));
    final InetSocketAddress bind = server.getConfiguration().getBind();

    StringBuilder out = new StringBuilder("\n");
    out.append(Banner.paint(colour, Banner.BRIGHT, "  ✓ ready in " + seconds(bootSeconds)))
        .append(Banner.paint(colour, Banner.QUIET, "  ·  sniffa-velocity " + server.getVersion().getVersion()))
        .append('\n');
    out.append(row(colour, "plugins", plugins.isEmpty() ? "none" : plugins));
    out.append(row(colour, "servers", servers.isEmpty() ? "none registered yet" : String.join(" · ", servers)));
    out.append(row(colour, "players", "connect on " + bind.getHostString() + ":" + bind.getPort()));
    out.append('\n');
    Banner.write(out);
  }

  private static List<String> pingAll(VelocityServer server, boolean colour) {
    List<RegisteredServer> targets = new ArrayList<>(server.getAllServers());
    targets.sort(Comparator.comparing(target -> target.getServerInfo().getName()));
    List<CompletableFuture<String>> answers = new ArrayList<>();
    for (RegisteredServer target : targets) {
      String name = target.getServerInfo().getName();
      long started = System.nanoTime();
      answers.add(target.ping()
          .orTimeout(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .handle((ping, failure) -> failure == null
              ? name + Banner.paint(colour, Banner.GREEN, " ✓ ")
                  + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + " ms"
              : name + Banner.paint(colour, FAIL, " ✗ no answer")));
    }
    return answers.stream().map(CompletableFuture::join).toList();
  }

  private static String row(boolean colour, String label, String value) {
    return Banner.paint(colour, Banner.QUIET, "    " + String.format(Locale.ROOT, "%-9s", label)) + value + "\n";
  }

  private static String seconds(double value) {
    return new DecimalFormat("0.00", DecimalFormatSymbols.getInstance(Locale.ROOT)).format(value) + " s";
  }
}
