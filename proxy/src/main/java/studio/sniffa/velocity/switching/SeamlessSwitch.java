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

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.BundleDelimiterPacket;
import io.netty.buffer.ByteBuf;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Switches a player between two servers without the configuration state, when the destination
 * would send the client exactly the registries and tags it already holds.
 *
 * <p>Off unless the proxy is started with {@code -Dsniffa.seamless-switch=true} or the environment
 * variable {@code SNIFFA_SEAMLESS_SWITCH=true}. Off, none of this runs.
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

  private static final long TIMEOUT_MILLIS = Long.getLong(PROPERTY + ".timeout-ms", 5000);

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
    final ConnectedPlayer player = serverConn.getPlayer();
    final MinecraftConnection client = player.getConnection();
    final ProtocolVersion version = player.getProtocolVersion();
    final String holding = player.getRegistryFingerprint();
    final boolean eligible = version.noLessThan(ProtocolVersion.MINECRAFT_1_20_5)
        && ClientResidue.supports(version)
        && serverConn.ensureConnected().getProtocolVersion() == version
        && client.getActiveSessionHandler() instanceof ClientPlaySessionHandler
        && client.getState() == StateRegistry.PLAY
        && player.getConnectedServer() != null
        && player.getSeamlessState().hasAnswer()
        && holding != null
        && holding.equals(LAST_FINGERPRINT.get(key(serverConn.getServerInfo().getName(), version)));
    if (!eligible) {
      return null;
    }
    player.setSwitchObservation(
        new SwitchObservation(player.getUsername(), SwitchObservation.Kind.SWITCH));
    return new SeamlessConfigHandler(server, serverConn, regular, transition, TIMEOUT_MILLIS);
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
    player.getSeamlessState().residue().clear();
    player.getSeamlessState().discardAfterJoin();
  }

  /**
   * Undoes what the previous backend left on the client, right before the new JoinGame.
   *
   * @param player the player
   */
  public static void beforeFastSwitch(ConnectedPlayer player) {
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
    for (MinecraftPacket packet : player.getSeamlessState().takeAfterJoin()) {
      player.getConnection().delayedWrite(packet);
    }
  }
}
