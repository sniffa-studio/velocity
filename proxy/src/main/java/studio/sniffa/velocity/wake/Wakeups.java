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

package studio.sniffa.velocity.wake;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import studio.sniffa.velocity.SniffaSettings;
import studio.sniffa.velocity.groups.ServerGroups;

/**
 * Wakes servers listed in {@code [sniffa.wake]} that do not answer when a player heads there.
 *
 * <p>The player stays where they are, or waits on the {@code hold-on} server after login, while
 * the waker is asked to start the server. Once it answers a ping they are moved over.
 */
public final class Wakeups {

  private record Waiting(Player player, RegisteredServer target, long deadline) {
  }

  private static final Logger LOGGER = LogManager.getLogger(Wakeups.class);
  private static final short BEFORE_PLUGINS = 100;
  private static final long CHECK_EVERY_SECONDS = 2;
  private static final long PING_TIMEOUT_MILLIS = 1500;

  private final ProxyServer proxy;
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(5))
      .build();
  private final Map<UUID, Waiting> waiting = new ConcurrentHashMap<>();
  private final Set<UUID> asking = ConcurrentHashMap.newKeySet();

  private Wakeups(ProxyServer proxy) {
    this.proxy = proxy;
  }

  /**
   * Starts waking for the proxy.
   *
   * @param proxy the proxy
   */
  public static void install(ProxyServer proxy) {
    final Wakeups wakeups = new Wakeups(proxy);
    proxy.getEventManager().register(VelocityVirtualPlugin.INSTANCE, wakeups);
    proxy.getScheduler().buildTask(VelocityVirtualPlugin.INSTANCE, wakeups::check)
        .repeat(CHECK_EVERY_SECONDS, TimeUnit.SECONDS)
        .schedule();
  }

  /**
   * Parks a login headed for a sleeping server on the hold server and wakes it.
   *
   * @param event the event
   */
  @Subscribe(priority = BEFORE_PLUGINS)
  public void onInitialServer(PlayerChooseInitialServerEvent event) {
    final WakeSettings wake = SniffaSettings.current().wake();
    final RegisteredServer target = event.getInitialServer().orElse(null);
    if (wake == null || target == null || !wake.sleeps(target.getServerInfo().getName())
        || answers(target)) {
      return;
    }
    final Optional<RegisteredServer> hold = holdServer(wake);
    if (hold.isEmpty()) {
      LOGGER.warn("[wake] {} is asleep and no hold-on server is up for {}",
          target.getServerInfo().getName(), event.getPlayer().getUsername());
      return;
    }
    event.setInitialServer(hold.get());
    request(wake, event.getPlayer(), target);
  }

  /**
   * Keeps a player where they are when they head for a sleeping server, and wakes it.
   *
   * @param event the event
   */
  @Subscribe(priority = BEFORE_PLUGINS)
  public void onConnect(ServerPreConnectEvent event) {
    final WakeSettings wake = SniffaSettings.current().wake();
    if (wake == null || event.getPreviousServer() == null) {
      return;
    }
    final RegisteredServer target = event.getResult().getServer().orElse(null);
    if (target == null || !wake.sleeps(target.getServerInfo().getName()) || answers(target)) {
      return;
    }
    event.setResult(ServerPreConnectEvent.ServerResult.denied());
    request(wake, event.getPlayer(), target);
  }

  /**
   * Forgets a player who left.
   *
   * @param event the event
   */
  @Subscribe
  public void onDisconnect(DisconnectEvent event) {
    waiting.remove(event.getPlayer().getUniqueId());
  }

  private boolean answers(RegisteredServer server) {
    return server.ping()
        .orTimeout(PING_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        .handle((ping, failure) -> failure == null)
        .join();
  }

  private Optional<RegisteredServer> holdServer(WakeSettings wake) {
    if (wake.holdOn() == null) {
      return Optional.empty();
    }
    final ServerGroups.Group group = SniffaSettings.current().groups().get(wake.holdOn());
    if (group == null) {
      return proxy.getServer(wake.holdOn());
    }
    final String picked = ServerGroups.pick(group,
        name -> proxy.getServer(name).map(server -> server.getPlayersConnected().size()).orElse(0),
        Set.copyOf(group.servers()), null);
    return picked == null ? Optional.empty() : proxy.getServer(picked);
  }

  private void request(WakeSettings wake, Player player, RegisteredServer target) {
    final String name = target.getServerInfo().getName();
    final Waiting already = waiting.get(player.getUniqueId());
    if (already != null && already.target().equals(target)) {
      return;
    }
    if (!asking.add(player.getUniqueId())) {
      return;
    }
    call(wake, player, name).whenComplete((status, failure) -> {
      asking.remove(player.getUniqueId());
      if (failure == null && status >= 200 && status < 300) {
        LOGGER.info("[wake] {} woke {}", player.getUsername(), name);
        waiting.put(player.getUniqueId(), new Waiting(player, target,
            System.currentTimeMillis() + wake.timeoutSeconds() * 1000L));
        actionBar(wake, player, name, wake.timeoutSeconds());
      } else {
        LOGGER.info("[wake] the waker did not start {} for {} ({})", name, player.getUsername(),
            failure == null ? "HTTP " + status : failure.getMessage());
        player.sendMessage(MiniMessage.miniMessage().deserialize(wake.refused(),
            Placeholder.unparsed("server", name)));
      }
    });
  }

  private CompletableFuture<Integer> call(WakeSettings wake, Player player, String server) {
    final HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(wake.url()))
        .timeout(Duration.ofSeconds(10))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(
            WakeSettings.requestBody(server, player.getUsername(), player.getUniqueId())));
    if (wake.tokenFile() != null) {
      try {
        request.header("Authorization", "Bearer "
            + Files.readString(Path.of(wake.tokenFile()), StandardCharsets.UTF_8).trim());
      } catch (IOException unreadable) {
        return CompletableFuture.failedFuture(unreadable);
      }
    }
    return http.sendAsync(request.build(), HttpResponse.BodyHandlers.discarding())
        .thenApply(HttpResponse::statusCode);
  }

  private void check() {
    final WakeSettings wake = SniffaSettings.current().wake();
    for (final Waiting entry : waiting.values()) {
      final Player player = entry.player();
      final String name = entry.target().getServerInfo().getName();
      if (wake == null || !player.isActive()) {
        waiting.remove(player.getUniqueId());
        continue;
      }
      final long left = entry.deadline() - System.currentTimeMillis();
      if (left <= 0) {
        waiting.remove(player.getUniqueId());
        LOGGER.info("[wake] {} did not answer in time for {}", name, player.getUsername());
        player.sendMessage(MiniMessage.miniMessage().deserialize(wake.gaveUp(),
            Placeholder.unparsed("server", name)));
        continue;
      }
      entry.target().ping()
          .orTimeout(PING_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
          .whenComplete((ping, failure) -> {
            if (failure == null) {
              if (waiting.remove(player.getUniqueId(), entry)) {
                LOGGER.info("[wake] {} is up, moving {} over", name, player.getUsername());
                player.createConnectionRequest(entry.target()).fireAndForget();
              }
            } else {
              actionBar(wake, player, name, (int) (left / 1000));
            }
          });
    }
  }

  private static void actionBar(WakeSettings wake, Player player, String server, int seconds) {
    player.sendActionBar(MiniMessage.miniMessage().deserialize(wake.starting(),
        Placeholder.unparsed("server", server), Placeholder.unparsed("seconds", String.valueOf(seconds))));
  }
}
