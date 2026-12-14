/*
 * NavAuth
 * Copyright © 2026 Oliwier Fijas (Navio1430)
 *
 * NavAuth is free software; You can redistribute it and/or modify it under the terms of:
 * the GNU Affero General Public License version 3 as published by the Free Software Foundation.
 *
 * NavAuth is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with NavAuth. If not, see <https://www.gnu.org/licenses/>
 * and navigate to version 3 of the GNU Affero General Public License.
 *
 */
package unit.offlineencryption

import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.PluginDescription
import com.velocitypowered.api.proxy.ProxyServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.every
import io.mockk.mockk
import java.util.Optional
import pl.spcode.navauth.velocity.infra.offlineencryption.PacketEventsCompatibility

/** Shaped like PacketEvents' `ClientVersion` of a release that knows Minecraft 26.4. */
enum class ClientVersionWith264(private val protocolVersion: Int) {
  V_26_3(777),
  V_26_4(778);

  fun getProtocolVersion(): Int = protocolVersion

  companion object {
    @JvmStatic
    fun getById(protocol: Int) = entries.lastOrNull { it.protocolVersion <= protocol } ?: V_26_3
  }
}

/**
 * Shaped like PacketEvents' `ClientVersion` of a release before 26.4: newer numbers clamp to 26.3.
 */
enum class ClientVersionWithout264(private val protocolVersion: Int) {
  V_26_2(776),
  V_26_3(777);

  fun getProtocolVersion(): Int = protocolVersion

  companion object {
    @JvmStatic
    fun getById(protocol: Int) = entries.lastOrNull { it.protocolVersion <= protocol } ?: V_26_2
  }
}

/**
 * PacketEvents encodes every packet the proxy writes: a release that does not know Minecraft 26.4
 * fails 26.4's Apply Options, so the 26.4 key exchange stays off with it, and only with it.
 */
class PacketEventsCompatibilityTests :
  FunSpec({
    val loader = javaClass.classLoader

    fun proxy(packetEventsVersion: String?): ProxyServer {
      val proxy = mockk<ProxyServer>(relaxed = true)
      if (packetEventsVersion == null) {
        every { proxy.pluginManager.getPlugin("packetevents") } returns Optional.empty()
      } else {
        val description = mockk<PluginDescription>()
        every { description.version } returns Optional.of(packetEventsVersion)
        val plugin = mockk<PluginContainer>()
        every { plugin.description } returns description
        // any object of the plugin's class loader (here the tests', where PacketEvents 2.14.0 is)
        every { plugin.instance } returns Optional.of(ClientVersionWith264.V_26_4)
        every { proxy.pluginManager.getPlugin("packetevents") } returns Optional.of(plugin)
      }
      return proxy
    }

    test("without PacketEvents nothing stops the key exchange") {
      PacketEventsCompatibility.keyExchangeBlocker(proxy(null)).shouldBeNull()
    }

    test("PacketEvents 2.14.0 (the API NavAuth compiles against) does not know 26.4") {
      PacketEventsCompatibility.knowsProtocol(loader, 778) shouldBe false
      PacketEventsCompatibility.knowsProtocol(loader, 777) shouldBe true
      PacketEventsCompatibility.keyExchangeBlocker(proxy("2.14.0")) shouldBe
        "PacketEvents 2.14.0 does not support Minecraft 26.4; update PacketEvents (2.15.0 or newer)"
    }

    test("a release that knows 26.4 lets the key exchange run") {
      PacketEventsCompatibility.knowsProtocol(
        loader,
        778,
        ClientVersionWith264::class.java.name,
      ) shouldBe true
      PacketEventsCompatibility.keyExchangeBlocker("2.15.0") {
          PacketEventsCompatibility.knowsProtocol(
            loader,
            778,
            ClientVersionWith264::class.java.name,
          )
        }
        .shouldBeNull()
    }

    test("a release that clamps 778 to its newest version stops the key exchange") {
      PacketEventsCompatibility.knowsProtocol(
        loader,
        778,
        ClientVersionWithout264::class.java.name,
      ) shouldBe false
      PacketEventsCompatibility.keyExchangeBlocker("2.14.0") {
          PacketEventsCompatibility.knowsProtocol(
            loader,
            778,
            ClientVersionWithout264::class.java.name,
          )
        }
        .shouldBe(
          "PacketEvents 2.14.0 does not support Minecraft 26.4; update PacketEvents (2.15.0 or newer)"
        )
    }

    test(
      "a check that fails stops the key exchange (26.4 players join unencrypted, never kicked)"
    ) {
      PacketEventsCompatibility.keyExchangeBlocker("9.0.0") {
          PacketEventsCompatibility.knowsProtocol(loader, 778, "no.such.ClientVersion")
        }!!
        .shouldStartWith("PacketEvents 9.0.0 could not be checked for Minecraft 26.4 support")
    }
  })
