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

import com.velocitypowered.api.event.player.CookieStoreEvent;
import com.velocitypowered.api.event.player.PlayerResourcePackStatusEvent.Status;
import com.velocitypowered.api.event.player.ServerResourcePackSendEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.util.ConnectionMessages;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.ClientboundStoreCookiePacket;
import com.velocitypowered.proxy.protocol.packet.DialogClearPacket;
import com.velocitypowered.proxy.protocol.packet.DisconnectPacket;
import com.velocitypowered.proxy.protocol.packet.KeepAlivePacket;
import com.velocitypowered.proxy.protocol.packet.PingIdentifyPacket;
import com.velocitypowered.proxy.protocol.packet.PluginMessagePacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import com.velocitypowered.proxy.protocol.packet.config.ActiveFeaturesPacket;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundCustomReportDetailsPacket;
import com.velocitypowered.proxy.protocol.packet.config.ClientboundServerLinksPacket;
import com.velocitypowered.proxy.protocol.packet.config.FinishedUpdatePacket;
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import com.velocitypowered.proxy.protocol.packet.config.RegistrySyncPacket;
import com.velocitypowered.proxy.protocol.packet.config.TagsUpdatePacket;
import com.velocitypowered.proxy.protocol.util.PluginMessageUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.util.ReferenceCountUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Configures a backend on behalf of a client that stays in the world it is in.
 *
 * <p>Answers what the backend asks during its configuration phase the way the client answered it
 * last time, and keeps everything the backend sends. If the backend ends up having sent exactly
 * the registries and tags the client already holds, the backend moves on to play and the client
 * gets the old JoinGame and Respawn switch. Anything else - a different fingerprint, a packet this
 * class does not know how to answer, a backend that takes too long - puts the client through the
 * configuration state after all, and everything kept is handed to the regular
 * {@code ConfigSessionHandler} as if it had just arrived.
 */
final class SeamlessConfigHandler implements MinecraftSessionHandler {

  private static final Logger logger = LogManager.getLogger(SeamlessConfigHandler.class);

  private final VelocityServer server;
  private final VelocityServerConnection serverConn;
  private final ConnectedPlayer player;
  private final MinecraftSessionHandler regular;
  private final Supplier<MinecraftSessionHandler> transition;
  private final long timeoutMillis;
  private final long quitGapMillis;
  private final RegistryFingerprint fingerprint = new RegistryFingerprint();
  private final List<Object> received = new ArrayList<>();
  private final List<Object> held = new ArrayList<>();
  private @Nullable ScheduledFuture<?> timeout;
  private boolean fallingBack;
  private boolean done;

  SeamlessConfigHandler(VelocityServer server, VelocityServerConnection serverConn,
      MinecraftSessionHandler regular, Supplier<MinecraftSessionHandler> transition,
      long timeoutMillis, long quitGapMillis) {
    this.server = server;
    this.serverConn = serverConn;
    this.player = serverConn.getPlayer();
    this.regular = regular;
    this.transition = transition;
    this.timeoutMillis = timeoutMillis;
    this.quitGapMillis = quitGapMillis;
  }

  private MinecraftConnection backend() {
    return serverConn.ensureConnected();
  }

  private ProtocolVersion version() {
    return backend().getProtocolVersion();
  }

  @Override
  public void activated() {
    timeout = backend().eventLoop().schedule(() -> {
      if (!done && !fallingBack && serverConn.isActive()) {
        fallBack("backend took longer than " + timeoutMillis + "ms", null);
      }
    }, timeoutMillis, TimeUnit.MILLISECONDS);
  }

  @Override
  public void deactivated() {
    cancelTimeout();
  }

  boolean inProgress() {
    return !done && !fallingBack;
  }

  void previousServerLeft() {
    fallBack("previous server left", null);
  }

  @Override
  public boolean beforeHandle() {
    if (!serverConn.isActive()) {
      serverConn.disconnect();
      return true;
    }
    return false;
  }

  @Override
  public void handleGeneric(MinecraftPacket packet) {
    if (fallingBack) {
      held.add(ReferenceCountUtil.retain(packet));
      return;
    }
    if (done) {
      if (packet instanceof KeepAlivePacket || packet instanceof PingIdentifyPacket) {
        backend().write(packet);
      } else if (packet instanceof DisconnectPacket disconnect && !disconnect.handle(regular)) {
        regular.handleGeneric(disconnect);
      }
      return;
    }
    if (packet instanceof RegistrySyncPacket registry) {
      fingerprint.recordRegistry(registry.content());
      keep(registry);
    } else if (packet instanceof TagsUpdatePacket tags) {
      fingerprint.recordTags(tags, version());
      keep(tags);
    } else if (packet instanceof ActiveFeaturesPacket features) {
      fingerprint.recordFeatures(features, version());
      keep(features);
    } else if (packet instanceof KnownPacksPacket offer) {
      answer(offer);
    } else if (packet instanceof KeepAlivePacket || packet instanceof PingIdentifyPacket) {
      backend().write(packet);
    } else if (packet instanceof ResourcePackRequestPacket pack) {
      answer(pack);
    } else if (packet instanceof PluginMessagePacket message) {
      if (PluginMessageUtil.isMcBrand(message)
          || server.getChannelRegistrar().getFromId(message.getChannel()) == null) {
        keep(message);
      } else {
        fallBack("plugin message on proxy channel " + message.getChannel(), message);
      }
    } else if (packet instanceof ClientboundStoreCookiePacket cookie) {
      if (server.getEventManager().hasSubscribers(CookieStoreEvent.class)) {
        fallBack("cookie with CookieStoreEvent listeners", cookie);
      } else {
        keep(cookie);
      }
    } else if (packet instanceof ClientboundServerLinksPacket
        || packet instanceof ClientboundCustomReportDetailsPacket
        || packet instanceof DialogClearPacket) {
      keep(packet);
    } else if (packet instanceof FinishedUpdatePacket finished) {
      finish(finished);
    } else if (packet instanceof DisconnectPacket disconnect) {
      abandon();
      if (!disconnect.handle(regular)) {
        regular.handleGeneric(disconnect);
      }
    } else {
      fallBack(packet.getClass().getSimpleName(), packet);
    }
  }

  @Override
  public void handleUnknown(ByteBuf buf) {
    if (done) {
      return;
    }
    if (fallingBack) {
      held.add(buf.retain());
      return;
    }
    fallBack("unknown configuration packet", buf);
  }

  @Override
  public void disconnected() {
    abandon();
    regular.disconnected();
  }

  private void keep(Object packet) {
    received.add(ReferenceCountUtil.retain(packet));
  }

  private void answer(KnownPacksPacket offer) {
    final KnownPacksPacket reply = player.getSeamlessState().answerFor(offer, version());
    if (reply == null) {
      fallBack("known packs offer differs", offer);
      return;
    }
    backend().write(reply);
    keep(offer);
  }

  private void answer(ResourcePackRequestPacket pack) {
    final byte[] hash = pack.getUrl() == null ? null : pack.toServerPromptedPack().getHash();
    if (hash == null || !player.resourcePackHandler().hasPackAppliedByHash(hash)) {
      fallBack("resource pack the client does not have", pack);
      return;
    }
    if (server.getEventManager().hasSubscribers(ServerResourcePackSendEvent.class)) {
      fallBack("resource pack with ServerResourcePackSendEvent listeners", pack);
      return;
    }
    for (Status status : List.of(Status.ACCEPTED, Status.DOWNLOADED, Status.SUCCESSFUL)) {
      backend().write(new ResourcePackResponsePacket(pack.getId(), pack.getHash(), status));
    }
  }

  private void finish(FinishedUpdatePacket finished) {
    final String current = fingerprint.finish();
    final String holding = player.getRegistryFingerprint();
    if (current == null || !current.equals(holding)) {
      fallBack("registries changed (" + holding + " -> " + current + ")", finished);
      return;
    }
    done = true;
    cancelTimeout();

    final String serverName = serverConn.getServerInfo().getName();
    final Map<String, String> parts = fingerprint.parts();
    TagSnapshots.remember(serverName, fingerprint.tagContent());
    SeamlessSwitch.remember(serverName, version(), current);
    final SwitchObservation observation = player.getSwitchObservation();
    if (observation != null) {
      observation.partsCompared(player.getRegistryParts(), parts);
      observation.tagsCompared(player.getLastConfiguredServer(), serverName);
      observation.configurationFinished(serverName, holding, current);
      observation.seamless();
    }
    player.setRegistryParts(parts);
    player.setLastConfiguredServer(serverName);

    final MinecraftConnection backend = backend();
    final String brand = player.getClientBrand();
    if (brand != null) {
      final ByteBuf buf = Unpooled.buffer();
      ProtocolUtils.writeString(buf, brand);
      backend.write(new PluginMessagePacket("minecraft:brand", buf));
    }

    final List<MinecraftPacket> forClient = new ArrayList<>();
    for (Object packet : received) {
      if (packet instanceof PluginMessagePacket message && PluginMessageUtil.isMcBrand(message)) {
        forClient.add(PluginMessageUtil.rewriteMinecraftBrand(message, server.getVersion(),
            player.getProtocolVersion()));
        message.release();
      } else if (packet instanceof PluginMessagePacket
          || packet instanceof ClientboundServerLinksPacket
          || packet instanceof ClientboundCustomReportDetailsPacket
          || packet instanceof ClientboundStoreCookiePacket) {
        forClient.add((MinecraftPacket) packet);
      } else {
        ReferenceCountUtil.release(packet);
      }
    }
    received.clear();
    player.getSeamlessState().deliverAfterJoin(forClient);

    final VelocityServerConnection previous = player.getConnectedServer();
    if (previous != null) {
      player.setConnectedServer(null);
      previous.disconnect();
      player.sendKeepAlive();
    }
    backend.eventLoop().schedule(() -> {
      if (serverConn.isActive()) {
        backend.write(FinishedUpdatePacket.INSTANCE);
        backend.setActiveSessionHandler(StateRegistry.PLAY, transition.get());
      }
    }, quitGapMillis, TimeUnit.MILLISECONDS);
  }

  private void fallBack(String reason, @Nullable Object trigger) {
    if (trigger != null) {
      held.add(ReferenceCountUtil.retain(trigger));
    }
    if (fallingBack) {
      return;
    }
    fallingBack = true;
    cancelTimeout();
    logger.info("[seamless] {} -> {}: not possible, {} - switching through "
        + "configuration", player.getUsername(), serverConn.getServerInfo().getName(), reason);

    final SwitchObservation observation = player.getSwitchObservation();
    if (observation != null) {
      observation.seamlessFallback(reason);
    }
    if (!(player.getConnection().getActiveSessionHandler()
        instanceof ClientPlaySessionHandler playHandler)) {
      abandon();
      serverConn.disconnect();
      return;
    }
    final MinecraftConnection backend = backend();
    backend.setAutoReading(false);
    playHandler.doSwitch().thenRunAsync(() -> {
      if (!serverConn.isActive()) {
        abandon();
        return;
      }
      backend.setActiveSessionHandler(StateRegistry.CONFIG, regular);
      backend.setAutoReading(true);
      try {
        replay(received, true);
        replay(held, false);
      } catch (RuntimeException e) {
        abandon();
        throw e;
      }
    }, backend.eventLoop()).exceptionally(ex -> {
      logger.error("Could not fall back to a configuration switch for {}", player, ex);
      player.disconnect(ConnectionMessages.INTERNAL_SERVER_CONNECTION_ERROR);
      return null;
    });
    if (observation != null) {
      player.setSwitchObservation(observation);
    }
  }

  private void replay(List<Object> packets, boolean answeredByProxy) {
    final List<Object> copy = new ArrayList<>(packets);
    packets.clear();
    RuntimeException failure = null;
    for (Object packet : copy) {
      try {
        if (packet instanceof MinecraftPacket minecraftPacket) {
          if (!minecraftPacket.handle(regular)) {
            regular.handleGeneric(minecraftPacket);
          }
          if (answeredByProxy && minecraftPacket instanceof KnownPacksPacket) {
            player.getSeamlessState().offerReplayed();
          }
        } else if (packet instanceof ByteBuf buf) {
          regular.handleUnknown(buf);
        }
      } catch (RuntimeException e) {
        if (failure == null) {
          failure = e;
        }
      } finally {
        ReferenceCountUtil.release(packet);
      }
    }
    if (failure != null) {
      throw failure;
    }
  }

  private void abandon() {
    cancelTimeout();
    received.forEach(ReferenceCountUtil::release);
    received.clear();
    held.forEach(ReferenceCountUtil::release);
    held.clear();
  }

  private void cancelTimeout() {
    if (timeout != null) {
      timeout.cancel(false);
      timeout = null;
    }
  }
}
