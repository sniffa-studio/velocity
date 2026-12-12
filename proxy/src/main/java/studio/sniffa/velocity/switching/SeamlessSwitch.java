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

import com.velocitypowered.api.event.player.configuration.PlayerConfigurationEvent;
import com.velocitypowered.api.event.player.configuration.PlayerEnterConfigurationEvent;
import com.velocitypowered.api.event.player.configuration.PlayerEnteredConfigurationEvent;
import com.velocitypowered.api.event.player.configuration.PlayerFinishConfigurationEvent;
import com.velocitypowered.api.event.player.configuration.PlayerFinishedConfigurationEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.BundleDelimiterPacket;
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Switches a player between two servers without the configuration state, when the destination
 * would send the client exactly the registries and tags it already holds.
 *
 * <p>Off unless the proxy is started with {@code -Dsniffa.seamless-switch=true} or the environment
 * variable {@code SNIFFA_SEAMLESS_SWITCH=true}. Off, none of this runs.
 *
 * <p>Players with signed chat (online mode) are left out unless
 * {@code -Dsniffa.seamless-switch.signed-chat=true} or {@code SNIFFA_SEAMLESS_SWITCH_SIGNED_CHAT=true}
 * is set as well. A 26.2 client drops its chat session on JoinGame and sends a new one, but that has
 * not been tested against a server enforcing secure profiles.
 *
 * <p>The decision uses the fingerprint each server sent the last time anybody on the same protocol
 * version was configured there. That can be stale, so the backend's actual data is checked again
 * before the client is switched; see {@link SeamlessConfigHandler} for what happens when it does
 * not match.
 */
public final class SeamlessSwitch {

  /** The system property that turns the feature on. */
  public static final String PROPERTY = "sniffa.seamless-switch";

  private static final boolean ENABLED = Boolean.getBoolean(PROPERTY)
      || "true".equalsIgnoreCase(System.getenv("SNIFFA_SEAMLESS_SWITCH"));

  private static final boolean SIGNED_CHAT = Boolean.getBoolean(PROPERTY + ".signed-chat")
      || "true".equalsIgnoreCase(System.getenv("SNIFFA_SEAMLESS_SWITCH_SIGNED_CHAT"));

  private static final long TIMEOUT_MILLIS = Long.getLong(PROPERTY + ".timeout-ms", 5000);

  private static final long QUIT_GAP_MILLIS = Long.getLong(PROPERTY + ".quit-gap-ms", 150);

  private static final Map<String, String> LAST_FINGERPRINT = new ConcurrentHashMap<>();

  private SeamlessSwitch() {
  }

  /**
   * Whether the feature is switched on for this proxy.
   *
   * @return true if seamless switching may happen
   */
  public static boolean enabled() {
    return ENABLED;
  }

  /**
   * Keeps the fingerprint a server just sent, for the next player heading there.
   *
   * @param server the server name
   * @param version the protocol version the data was sent in
   * @param fingerprint the fingerprint, or null if the server sent nothing
   */
  public static void remember(String server, ProtocolVersion version,
      @Nullable String fingerprint) {
    if (fingerprint == null) {
      LAST_FINGERPRINT.remove(key(server, version));
    } else {
      LAST_FINGERPRINT.put(key(server, version), fingerprint);
    }
  }

  private static String key(String server, ProtocolVersion version) {
    return server + '\u0000' + version.getProtocol();
  }

  /**
   * Decides how a backend that just accepted a switching player's login gets configured.
   *
   * @param server the proxy
   * @param serverConn the new backend connection, in the configuration state
   * @param regular the handler that configures it through the client
   * @param transition creates the handler that waits for the backend's JoinGame
   * @return a handler that configures the backend without the client, or null to go the regular
   *     way
   */
  public static @Nullable MinecraftSessionHandler handlerFor(VelocityServer server,
      VelocityServerConnection serverConn, MinecraftSessionHandler regular,
      Supplier<MinecraftSessionHandler> transition) {
    if (!ENABLED) {
      return null;
    }
    final String listened = listenedConfigurationEvent(server.getEventManager()::hasSubscribers);
    if (listened != null) {
      if (LISTENERS_REPORTED.compareAndSet(false, true)) {
        LISTENERS_LOGGER.info("[seamless] off while a plugin listens to {}: switches go through the "
            + "configuration state so the plugin sees it", listened);
      }
      return null;
    }
    final ConnectedPlayer player = serverConn.getPlayer();
    final MinecraftConnection client = player.getConnection();
    final ProtocolVersion version = player.getProtocolVersion();
    final Candidate candidate = new Candidate(version,
        serverConn.ensureConnected().getProtocolVersion(),
        client.getActiveSessionHandler() instanceof ClientPlaySessionHandler
            && client.getState() == StateRegistry.PLAY,
        player.getConnectedServer() != null,
        player.getSeamlessState().hasAnswer(),
        player.isOnlineMode(),
        player.getRegistryFingerprint(),
        LAST_FINGERPRINT.get(key(serverConn.getServerInfo().getName(), version)));
    if (ineligible(candidate, SIGNED_CHAT) != null) {
      return null;
    }
    player.setSwitchObservation(
        new SwitchObservation(player.getUsername(), SwitchObservation.Kind.SWITCH));
    return new SeamlessConfigHandler(server, serverConn, regular, transition, TIMEOUT_MILLIS,
        QUIT_GAP_MILLIS);
  }

  private static final List<Class<?>> CONFIGURATION_EVENTS = List.of(
      PlayerEnterConfigurationEvent.class, PlayerEnteredConfigurationEvent.class,
      PlayerConfigurationEvent.class, PlayerFinishConfigurationEvent.class,
      PlayerFinishedConfigurationEvent.class);
  private static final Logger LISTENERS_LOGGER = LogManager.getLogger(SeamlessSwitch.class);
  private static final AtomicBoolean LISTENERS_REPORTED = new AtomicBoolean();

  /**
   * Names the first configuration event a plugin listens to. A seamless switch keeps the client
   * out of the configuration state, so those listeners would never run for it.
   *
   * @param subscribed whether a plugin listens to an event class
   * @return the simple name of a listened event, or null if none is
   */
  static @Nullable String listenedConfigurationEvent(Predicate<Class<?>> subscribed) {
    for (final Class<?> event : CONFIGURATION_EVENTS) {
      if (subscribed.test(event)) {
        return event.getSimpleName();
      }
    }
    return null;
  }

  record Candidate(ProtocolVersion client, ProtocolVersion backend, boolean clientInPlay,
      boolean connected, boolean knownPacksAnswered, boolean signedChat,
      @Nullable String holding, @Nullable String remembered) {
  }

  static @Nullable String ineligible(Candidate candidate, boolean signedChatAllowed) {
    if (candidate.client().lessThan(ProtocolVersion.MINECRAFT_1_20_5)
        || !ClientResidue.supports(candidate.client())) {
      return "client version";
    }
    if (candidate.backend() != candidate.client()) {
      return "backend version";
    }
    if (!candidate.clientInPlay() || !candidate.connected()) {
      return "not playing on a server";
    }
    if (!candidate.knownPacksAnswered()) {
      return "known packs answer unknown";
    }
    if (candidate.signedChat() && !signedChatAllowed) {
      return "signed chat";
    }
    if (candidate.holding() == null || !candidate.holding().equals(candidate.remembered())) {
      return "registries differ or destination unknown";
    }
    return null;
  }

  /**
   * Ends a seamless switch in flight when the server the player is leaving drops them first, so
   * the switch finishes through the configuration state instead of a kick redirecting the player
   * elsewhere while the destination is still being configured.
   *
   * @param player the player
   * @param from the server that dropped the player
   * @return true if a seamless switch took over, and the kick must not be handled
   */
  public static boolean previousServerLeft(ConnectedPlayer player, RegisteredServer from) {
    if (!ENABLED) {
      return false;
    }
    final VelocityServerConnection current = player.getConnectedServer();
    final VelocityServerConnection inFlight = player.getConnectionInFlight();
    if (current == null || inFlight == null || !current.getServer().equals(from)) {
      return false;
    }
    final MinecraftConnection backend = inFlight.getConnection();
    if (backend == null
        || !(backend.getActiveSessionHandler() instanceof SeamlessConfigHandler seamless)
        || !seamless.inProgress()) {
      return false;
    }
    seamless.previousServerLeft();
    return true;
  }

  /**
   * Notes the known packs a backend offers the client.
   *
   * @param player the player
   * @param offer the offer
   * @param version the protocol version
   */
  public static void knownPacksOffered(ConnectedPlayer player, KnownPacksPacket offer,
      ProtocolVersion version) {
    if (ENABLED) {
      player.getSeamlessState().offered(offer, version);
    }
  }

  /**
   * Notes the client's known packs answer.
   *
   * @param player the player
   * @param answer the answer
   * @return true if the proxy already answered for the client, so it must not be forwarded
   */
  public static boolean knownPacksAnswered(ConnectedPlayer player, KnownPacksPacket answer) {
    return ENABLED && player.getSeamlessState().answered(answer);
  }

  /**
   * Drops what is held for a player that left.
   *
   * @param player the player
   */
  public static void playerLeft(ConnectedPlayer player) {
    if (ENABLED) {
      player.getSeamlessState().reset();
    }
  }

  /**
   * Looks at a play packet a backend sent that Velocity passes through undecoded.
   *
   * @param player the player
   * @param version the protocol version of the backend connection
   * @param packet the raw packet
   */
  public static void observe(ConnectedPlayer player, ProtocolVersion version, ByteBuf packet) {
    if (ENABLED) {
      player.getSeamlessState().residue().observe(version, packet);
    }
  }

  /**
   * Notes a backend's boss bar.
   *
   * @param player the player
   * @param added true for an add, false for a remove
   * @param id the boss bar
   */
  public static void bossBar(ConnectedPlayer player, boolean added, UUID id) {
    if (ENABLED) {
      player.getSeamlessState().residue().bossBar(added, id);
    }
  }

  /**
   * Forgets the client-side leftovers, because the client is being put through the configuration
   * state and loses them anyway.
   *
   * @param player the player
   */
  public static void clientReset(ConnectedPlayer player) {
    if (ENABLED) {
      player.getSeamlessState().reset();
    }
  }

  /**
   * Undoes what the previous backend left on the client, right before the new JoinGame.
   *
   * @param player the player
   */
  public static void beforeFastSwitch(ConnectedPlayer player) {
    if (!ENABLED) {
      return;
    }
    final MinecraftConnection client = player.getConnection();
    if (player.getBundleHandler().isInBundleSession()) {
      player.getBundleHandler().toggleBundleSession();
      client.delayedWrite(BundleDelimiterPacket.INSTANCE);
    }
    for (ByteBuf packet : player.getSeamlessState().residue().undo(player.getProtocolVersion())) {
      client.delayedWrite(packet);
    }
  }

  /**
   * Sends what the new backend sent during its configuration phase that the client still needs,
   * right after the new JoinGame.
   *
   * @param player the player
   */
  public static void afterFastSwitch(ConnectedPlayer player) {
    if (!ENABLED) {
      return;
    }
    for (MinecraftPacket packet : player.getSeamlessState().takeAfterJoin()) {
      player.getConnection().delayedWrite(packet);
    }
  }
}
