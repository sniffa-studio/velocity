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

package studio.sniffa.velocity.groups;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.plugin.virtual.VelocityVirtualPlugin;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;
import studio.sniffa.velocity.SniffaSettings;
import studio.sniffa.velocity.groups.ServerGroups.Group;

/**
 * Sends players headed for a member of a server group to the member the group picks, on login
 * and when a kick redirects them. Runs before plugin handlers, so a plugin can still override it.
 */
public final class GroupRouter {

  private static final Logger LOGGER = LogManager.getLogger(GroupRouter.class);
  private static final short BEFORE_PLUGINS = 100;
  private static final long PING_EVERY_SECONDS = 10;
  private static final long PING_TIMEOUT_SECONDS = 3;

  private final ProxyServer proxy;
  private final Set<String> down = ConcurrentHashMap.newKeySet();

  private GroupRouter(ProxyServer proxy) {
    this.proxy = proxy;
  }

  /**
   * Starts routing for the proxy.
   *
   * @param proxy the proxy
   */
  public static void install(ProxyServer proxy) {
    final GroupRouter router = new GroupRouter(proxy);
    proxy.getEventManager().register(VelocityVirtualPlugin.INSTANCE, router);
    proxy.getScheduler().buildTask(VelocityVirtualPlugin.INSTANCE, router::pingMembers)
        .repeat(PING_EVERY_SECONDS, TimeUnit.SECONDS)
        .schedule();
  }

  /**
   * Balances the first server of a login.
   *
   * @param event the event
   */
  @Subscribe(priority = BEFORE_PLUGINS)
  public void onInitialServer(PlayerChooseInitialServerEvent event) {
    event.getInitialServer()
        .flatMap(server -> memberFor(server, null))
        .ifPresent(event::setInitialServer);
  }

  /**
   * Balances where a kick sends the player, never back to the server that kicked them.
   *
   * @param event the event
   */
  @Subscribe(priority = BEFORE_PLUGINS)
  public void onKick(KickedFromServerEvent event) {
    if (!(event.getResult() instanceof KickedFromServerEvent.RedirectPlayer redirect)) {
      return;
    }
    final String leaving = event.getServer().getServerInfo().getName();
    memberFor(redirect.getServer(), leaving)
        .filter(server -> !server.equals(redirect.getServer()))
        .ifPresent(server -> event.setResult(redirect.getMessageComponent() == null
            ? KickedFromServerEvent.RedirectPlayer.create(server)
            : KickedFromServerEvent.RedirectPlayer.create(server, redirect.getMessageComponent())));
  }

  private Optional<RegisteredServer> memberFor(RegisteredServer target, @Nullable String leaving) {
    final Map<String, Group> groups = SniffaSettings.current().groups();
    final Group group = ServerGroups.groupOf(groups, target.getServerInfo().getName());
    if (group == null) {
      return Optional.empty();
    }
    final Set<String> up = new HashSet<>();
    for (final String member : group.servers()) {
      if (!down.contains(member) && proxy.getServer(member).isPresent()) {
        up.add(member);
      }
    }
    final String picked = ServerGroups.pick(group,
        name -> proxy.getServer(name).map(server -> server.getPlayersConnected().size()).orElse(0),
        up, leaving);
    return picked == null ? Optional.empty() : proxy.getServer(picked);
  }

  private void pingMembers() {
    final Set<String> members = new HashSet<>();
    for (final Group group : SniffaSettings.current().groups().values()) {
      members.addAll(group.servers());
    }
    down.retainAll(members);
    for (final String member : members) {
      proxy.getServer(member).ifPresent(server -> server.ping()
          .orTimeout(PING_TIMEOUT_SECONDS, TimeUnit.SECONDS)
          .whenComplete((ping, failure) -> {
            if (failure == null) {
              if (down.remove(member)) {
                LOGGER.info("[groups] {} answers again", member);
              }
            } else if (down.add(member)) {
              LOGGER.info("[groups] {} does not answer, left out of its group", member);
            }
          }));
    }
  }
}
