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
package pl.spcode.navauth.velocity.infra.offlineencryption

import com.velocitypowered.api.proxy.ProxyServer
import java.lang.reflect.InvocationTargetException

/**
 * Whether the installed PacketEvents plugin can carry the Minecraft 26.4 key exchange. PacketEvents
 * encodes every packet the proxy writes; a release that does not know 26.4 cannot map 26.4's Apply
 * Options packet and fails the write, so every 26.4 key exchange would end in a disconnect.
 *
 * The check asks PacketEvents' own `ClientVersion.getById(778)`: a release that knows 26.4 returns
 * its 26.4 constant (protocol 778); an older one clamps the number to its newest version (2.14.0:
 * 26.3, protocol 777). Looked up by name, so it works with any release and never loads PacketEvents
 * classes when the plugin is not installed.
 */
object PacketEventsCompatibility {

  /** Plugin id of PacketEvents. */
  const val PLUGIN_ID = "packetevents"

  /** PacketEvents' enum of client versions (its API, every 2.x release). */
  const val CLIENT_VERSION_CLASS = "com.github.retrooper.packetevents.protocol.player.ClientVersion"

  /** The first PacketEvents release with Minecraft 26.4, for the log line. */
  const val FIRST_RELEASE_WITH_26_4 = "2.15.0"

  /**
   * Why the 26.4 key exchange must stay off because of PacketEvents, or `null` when it may run
   * (PacketEvents not installed, or it knows 26.4).
   */
  fun keyExchangeBlocker(proxyServer: ProxyServer): String? {
    val plugin = proxyServer.pluginManager.getPlugin(PLUGIN_ID).orElse(null) ?: return null
    val version = plugin.description.version.orElse("(unknown version)")
    val classLoader = plugin.instance.map { it.javaClass.classLoader }.orElse(javaClass.classLoader)
    return keyExchangeBlocker(version) { knowsProtocol(classLoader, PROTOCOL_26_4) }
  }

  /**
   * Why the 26.4 key exchange must stay off with PacketEvents [version] installed, or `null` when
   * [knows264] says it supports 26.4. A check that fails counts as "does not support": 26.4 players
   * then join unencrypted instead of being disconnected.
   */
  fun keyExchangeBlocker(version: String, knows264: () -> Boolean): String? {
    val supported =
      try {
        knows264()
      } catch (e: Throwable) {
        return "PacketEvents $version could not be checked for Minecraft 26.4 support ($e); " +
          "update PacketEvents ($FIRST_RELEASE_WITH_26_4 or newer) or NavAuth"
      }
    return if (supported) null
    else
      "PacketEvents $version does not support Minecraft 26.4; update PacketEvents " +
        "($FIRST_RELEASE_WITH_26_4 or newer)"
  }

  /**
   * Whether PacketEvents' client version enum ([className], found in [classLoader]) has a version
   * of exactly [protocol]. Throws when the class or its methods are missing.
   */
  fun knowsProtocol(
    classLoader: ClassLoader,
    protocol: Int,
    className: String = CLIENT_VERSION_CLASS,
  ): Boolean {
    val type = Class.forName(className, true, classLoader)
    return try {
      val version = type.getMethod("getById", Int::class.javaPrimitiveType).invoke(null, protocol)
      type.getMethod("getProtocolVersion").invoke(version) == protocol
    } catch (e: InvocationTargetException) {
      throw e.cause ?: e
    }
  }

  private const val PROTOCOL_26_4 = ReflectiveVelocityKeyExchangeInternals.PROTOCOL
}
