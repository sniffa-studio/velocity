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
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RegistryFingerprintTest {

  private static ByteBuf registry(String id, int... entries) {
    final ByteBuf buf = Unpooled.buffer();
    ProtocolUtils.writeString(buf, id);
    for (int entry : entries) {
      buf.writeByte(entry);
    }
    return buf;
  }

  private static Map<String, String> parts(ByteBuf... registries) {
    final RegistryFingerprint fingerprint = new RegistryFingerprint();
    for (ByteBuf registry : registries) {
      fingerprint.recordRegistry(registry);
    }
    fingerprint.finish();
    return fingerprint.parts();
  }

  @Test
  void namesEachRegistryItSaw() {
    final Map<String, String> parts = parts(registry("minecraft:biome", 1, 2), registry("minecraft:enchantment", 3));
    assertEquals(Set.of("registry minecraft:biome", "registry minecraft:enchantment"), parts.keySet());
  }

  @Test
  void onlyTheChangedRegistryGetsAnotherHash() {
    final Map<String, String> before = parts(registry("minecraft:biome", 1, 2), registry("minecraft:enchantment", 3));
    final Map<String, String> after = parts(registry("minecraft:biome", 1, 2), registry("minecraft:enchantment", 4));
    assertEquals(before.get("registry minecraft:biome"), after.get("registry minecraft:biome"));
    assertNotEquals(before.get("registry minecraft:enchantment"), after.get("registry minecraft:enchantment"));
  }

  @Test
  void theSwitchLineNamesWhatDiffers() {
    final SwitchObservation observation = new SwitchObservation("tester", SwitchObservation.Kind.SWITCH);
    observation.partsCompared(
        parts(registry("minecraft:biome", 1), registry("minecraft:enchantment", 3)),
        parts(registry("minecraft:biome", 1), registry("minecraft:enchantment", 4)));
    observation.configurationFinished("lobby", "aaaa", "bbbb");
    assertEquals("not skippable, registries differ (aaaa -> bbbb) in registry minecraft:enchantment",
        observation.verdict());
  }
}
