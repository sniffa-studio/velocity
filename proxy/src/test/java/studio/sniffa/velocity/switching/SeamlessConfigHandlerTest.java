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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.velocitypowered.api.event.player.ServerResourcePackSendEvent;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.connection.MinecraftConnection;
import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
import com.velocitypowered.proxy.connection.backend.VelocityServerConnection;
import com.velocitypowered.proxy.connection.client.ClientPlaySessionHandler;
import com.velocitypowered.proxy.connection.client.ConnectedPlayer;
import com.velocitypowered.proxy.connection.player.resourcepack.handler.ModernResourcePackHandler;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.protocol.MinecraftPacket;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import com.velocitypowered.proxy.protocol.StateRegistry;
import com.velocitypowered.proxy.protocol.packet.KeepAlivePacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackRequestPacket;
import com.velocitypowered.proxy.protocol.packet.ResourcePackResponsePacket;
import com.velocitypowered.proxy.protocol.packet.config.FinishedUpdatePacket;
import com.velocitypowered.proxy.protocol.packet.config.KnownPacksPacket;
import com.velocitypowered.proxy.protocol.packet.config.RegistrySyncPacket;
import com.velocitypowered.proxy.protocol.packet.config.TagsUpdatePacket;
import com.velocitypowered.proxy.util.VelocityChannelRegistrar;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.ResourceLeakDetector;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class SeamlessConfigHandlerTest {

  private static final ProtocolVersion VERSION = ProtocolVersion.MINECRAFT_26_2;

  private EmbeddedChannel channel;
  private VelocityServer server;
  private VelocityEventManager events;
  private VelocityServerConnection serverConn;
  private MinecraftConnection backend;
  private ConnectedPlayer player;
  private SeamlessState state;
  private ClientPlaySessionHandler playHandler;
  private MinecraftSessionHandler regular;
  private MinecraftSessionHandler transition;
  private VelocityServerConnection previous;
  private final List<Object> written = new ArrayList<>();

  @BeforeAll
  static void paranoid() {
    ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
  }

  @BeforeEach
  void setUp() {
    channel = new EmbeddedChannel();
    server = mock(VelocityServer.class);
    events = mock(VelocityEventManager.class);
    when(server.getEventManager()).thenReturn(events);
    when(server.getChannelRegistrar()).thenReturn(mock(VelocityChannelRegistrar.class));

    backend = mock(MinecraftConnection.class);
    when(backend.eventLoop()).thenReturn(channel.eventLoop());
    when(backend.getProtocolVersion()).thenReturn(VERSION);
    doAnswer(invocation -> {
      final Object packet = invocation.getArgument(0);
      written.add(packet instanceof MinecraftPacket ? packet.getClass() : packet);
      ReferenceCountUtil.release(packet);
      return null;
    }).when(backend).write(any());

    state = new SeamlessState();
    playHandler = mock(ClientPlaySessionHandler.class);
    when(playHandler.doSwitch()).thenReturn(CompletableFuture.completedFuture(null));
    final MinecraftConnection client = mock(MinecraftConnection.class);
    when(client.getActiveSessionHandler()).thenReturn(playHandler);

    previous = mock(VelocityServerConnection.class);
    player = mock(ConnectedPlayer.class);
    when(player.getSeamlessState()).thenReturn(state);
    when(player.getConnection()).thenReturn(client);
    when(player.getProtocolVersion()).thenReturn(VERSION);
    when(player.getUsername()).thenReturn("player");
    when(player.getConnectedServer()).thenReturn(previous);
    when(player.getRegistryParts()).thenReturn(Map.of());

    serverConn = mock(VelocityServerConnection.class);
    when(serverConn.ensureConnected()).thenReturn(backend);
    when(serverConn.getConnection()).thenReturn(backend);
    when(serverConn.isActive()).thenReturn(true);
    when(serverConn.getPlayer()).thenReturn(player);
    when(serverConn.getServerInfo()).thenReturn(
        new ServerInfo("s2", InetSocketAddress.createUnresolved("s2", 25565)));

    regular = mock(MinecraftSessionHandler.class);
    transition = mock(MinecraftSessionHandler.class);
  }

  @AfterEach
  void tearDown() {
    channel.finishAndReleaseAll();
  }

  private SeamlessConfigHandler handler(long timeoutMillis) {
    final SeamlessConfigHandler handler =
        new SeamlessConfigHandler(server, serverConn, regular, () -> transition, timeoutMillis, 0);
    handler.activated();
    return handler;
  }

  private static void deliver(SeamlessConfigHandler handler, MinecraftPacket packet) {
    try {
      if (!packet.handle(handler)) {
        handler.handleGeneric(packet);
      }
    } finally {
      ReferenceCountUtil.release(packet);
    }
  }

  private static RegistrySyncPacket registry(String name) {
    final ByteBuf wire = Unpooled.buffer();
    ProtocolUtils.writeString(wire, name);
    wire.writeBytes(new byte[] {1, 2, 3});
    final RegistrySyncPacket packet = new RegistrySyncPacket();
    packet.decode(wire, ProtocolUtils.Direction.CLIENTBOUND, VERSION);
    wire.release();
    return packet;
  }

  private static TagsUpdatePacket tags() {
    final ByteBuf wire = Unpooled.buffer();
    ProtocolUtils.writeVarInt(wire, 1);
    ProtocolUtils.writeString(wire, "minecraft:block");
    ProtocolUtils.writeVarInt(wire, 1);
    ProtocolUtils.writeString(wire, "minecraft:logs");
    ProtocolUtils.writeVarIntArray(wire, new int[] {1, 2});
    final TagsUpdatePacket packet = new TagsUpdatePacket();
    packet.decode(wire, ProtocolUtils.Direction.CLIENTBOUND, VERSION);
    wire.release();
    return packet;
  }

  private static KnownPacksPacket packs(String version) {
    final ByteBuf wire = Unpooled.buffer();
    ProtocolUtils.writeVarInt(wire, 1);
    ProtocolUtils.writeString(wire, "minecraft");
    ProtocolUtils.writeString(wire, "core");
    ProtocolUtils.writeString(wire, version);
    final KnownPacksPacket packet = new KnownPacksPacket();
    packet.decode(wire, ProtocolUtils.Direction.CLIENTBOUND, VERSION);
    wire.release();
    return packet;
  }

  private String fingerprintOf(String registryName) {
    final RegistryFingerprint expected = new RegistryFingerprint();
    final RegistrySyncPacket packet = registry(registryName);
    expected.recordRegistry(packet.content());
    packet.release();
    final TagsUpdatePacket tags = tags();
    expected.recordTags(tags, VERSION);
    return expected.finish();
  }

  private KnownPacksPacket primeKnownPacks() {
    final KnownPacksPacket answer = packs("26.2");
    state.offered(packs("26.2"), VERSION);
    state.answered(answer);
    return answer;
  }

  @Test
  void matchingRegistriesFinishWithoutTheClient() {
    primeKnownPacks();
    when(player.getRegistryFingerprint()).thenReturn(fingerprintOf("minecraft:biome"));
    final SeamlessConfigHandler handler = handler(5000);
    final RegistrySyncPacket registry = registry("minecraft:biome");

    deliver(handler, packs("26.2"));
    deliver(handler, new KeepAlivePacket());
    deliver(handler, registry);
    deliver(handler, tags());
    deliver(handler, FinishedUpdatePacket.INSTANCE);
    assertEquals(List.of(KnownPacksPacket.class, KeepAlivePacket.class), written);
    verify(previous).disconnect();
    deliver(handler, new KeepAlivePacket());
    channel.runPendingTasks();
    channel.runScheduledPendingTasks();

    assertEquals(0, registry.refCnt());
    assertEquals(List.of(KnownPacksPacket.class, KeepAlivePacket.class, KeepAlivePacket.class,
        FinishedUpdatePacket.class), written);
    final InOrder order = inOrder(previous, backend);
    order.verify(previous).disconnect();
    order.verify(backend).write(FinishedUpdatePacket.INSTANCE);
    order.verify(backend).setActiveSessionHandler(StateRegistry.PLAY, transition);
    verify(player).setConnectedServer(null);
    verify(playHandler, never()).doSwitch();
    assertFalse(handler.inProgress());
  }

  @Test
  void changedRegistriesReplayEverythingInOrderThroughTheRegularHandler() {
    primeKnownPacks();
    when(player.getRegistryFingerprint()).thenReturn(fingerprintOf("minecraft:biome"));
    final SeamlessConfigHandler handler = handler(5000);
    final RegistrySyncPacket registry = registry("minecraft:dimension_type");
    final TagsUpdatePacket tags = tags();

    deliver(handler, packs("26.2"));
    deliver(handler, registry);
    deliver(handler, tags);
    deliver(handler, FinishedUpdatePacket.INSTANCE);
    assertEquals(1, registry.refCnt());

    verify(playHandler).doSwitch();
    verify(backend).setAutoReading(false);
    channel.runPendingTasks();

    final InOrder order = inOrder(backend, regular);
    order.verify(backend).setActiveSessionHandler(StateRegistry.CONFIG, regular);
    order.verify(backend).setAutoReading(true);
    order.verify(regular).handleGeneric(any(KnownPacksPacket.class));
    order.verify(regular).handleGeneric(registry);
    order.verify(regular).handleGeneric(tags);
    order.verify(regular).handleGeneric(FinishedUpdatePacket.INSTANCE);
    order.verify(backend, never()).setAutoReading(eq(true));
    assertEquals(0, registry.refCnt());
    assertTrue(state.answered(packs("26.2")), "the client's answer to the replayed offer is swallowed");
    assertFalse(state.answered(packs("26.2")));
  }

  @Test
  void packetsArrivingWhileFallingBackAreReplayedAfterTheKeptOnes() {
    primeKnownPacks();
    when(player.getRegistryFingerprint()).thenReturn("something else");
    final SeamlessConfigHandler handler = handler(5000);
    final RegistrySyncPacket kept = registry("minecraft:biome");
    final RegistrySyncPacket late = registry("minecraft:late");

    deliver(handler, kept);
    deliver(handler, FinishedUpdatePacket.INSTANCE);
    deliver(handler, late);
    channel.runPendingTasks();

    final InOrder order = inOrder(regular);
    order.verify(regular).handleGeneric(kept);
    order.verify(regular).handleGeneric(FinishedUpdatePacket.INSTANCE);
    order.verify(regular).handleGeneric(late);
    assertEquals(0, kept.refCnt());
    assertEquals(0, late.refCnt());
  }

  @Test
  void failedReplayReleasesWhatIsStillHeld() {
    when(player.getRegistryFingerprint()).thenReturn("something else");
    final SeamlessConfigHandler handler = handler(5000);
    final RegistrySyncPacket kept = registry("minecraft:biome");
    final RegistrySyncPacket late = registry("minecraft:late");
    doThrow(new IllegalStateException("broken")).when(regular).handleGeneric(kept);

    deliver(handler, kept);
    deliver(handler, FinishedUpdatePacket.INSTANCE);
    deliver(handler, late);
    channel.runPendingTasks();

    assertEquals(0, kept.refCnt());
    assertEquals(0, late.refCnt());
    verify(regular, never()).handleGeneric(late);
    verify(player).disconnect(any());
  }

  @Test
  void slowBackendFallsBack() throws InterruptedException {
    final SeamlessConfigHandler handler = handler(1);
    final RegistrySyncPacket registry = registry("minecraft:biome");
    deliver(handler, registry);
    Thread.sleep(20);
    channel.runScheduledPendingTasks();
    verify(playHandler).doSwitch();
    channel.runPendingTasks();
    verify(regular).handleGeneric(registry);
    assertEquals(0, registry.refCnt());
  }

  @Test
  void disconnectInTheMiddleReleasesEverything() {
    final SeamlessConfigHandler handler = handler(5000);
    final RegistrySyncPacket registry = registry("minecraft:biome");
    deliver(handler, registry);
    handler.disconnected();
    assertEquals(0, registry.refCnt());
    verify(regular).disconnected();
    verify(playHandler, never()).doSwitch();
  }

  @Test
  void previousServerLeavingFallsBack() {
    final SeamlessConfigHandler handler = handler(5000);
    assertTrue(handler.inProgress());
    handler.previousServerLeft();
    assertFalse(handler.inProgress());
    verify(playHandler).doSwitch();
  }

  @Test
  void resourcePackWithProxyListenersFallsBack() {
    final ModernResourcePackHandler packs = mock(ModernResourcePackHandler.class);
    when(packs.hasPackAppliedByHash(any())).thenReturn(true);
    when(player.resourcePackHandler()).thenReturn(packs);
    when(events.hasSubscribers(ServerResourcePackSendEvent.class)).thenReturn(true);
    final SeamlessConfigHandler handler = handler(5000);

    final ResourcePackRequestPacket request = new ResourcePackRequestPacket();
    request.setId(UUID.randomUUID());
    request.setUrl("https://example.invalid/pack.zip");
    request.setHash("0123456789abcdef0123456789abcdef01234567");
    deliver(handler, request);

    verify(playHandler).doSwitch();
    verify(backend, never()).write(argThat(p -> p instanceof ResourcePackResponsePacket));
  }
}
