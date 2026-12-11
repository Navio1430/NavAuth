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

import io.netty.channel.Channel
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/** Result of [ViaVersionProbe.find]. */
sealed interface ViaVersionLookup {
  data class Found(val probe: ClientVersionProbe) : ViaVersionLookup

  data class Missing(val member: String, val cause: Throwable) : ViaVersionLookup
}

/**
 * Real client versions from the ViaVersion plugin on the proxy, through its public API, by
 * reflection (NavAuth does not compile against it). ViaVersion shows Velocity a version Velocity
 * supports: a newer client looks like Velocity's newest version, an old one like 1.13. Only a
 * connection that ViaVersion does not translate (client version = the version Velocity sees) is
 * [ClientVersion.Native].
 */
class ViaVersionProbe
private constructor(
  private val getManager: Method,
  private val getConnectionManager: Method,
  private val getConnections: Method,
  private val getChannel: Method,
  private val getProtocolInfo: Method,
  private val clientProtocolOf: (Any) -> Int,
  private val serverProtocolOf: (Any) -> Int,
) : ClientVersionProbe {

  override fun clientVersion(channel: Channel, proxyProtocol: Int): ClientVersion {
    val manager = call(getManager, null) ?: return ClientVersion.Unknown("ViaVersion not running")
    val connections = call(getConnections, call(getConnectionManager, manager)) as Collection<*>
    val user =
      connections.firstOrNull { it != null && call(getChannel, it) === channel }
        ?: return ClientVersion.Unknown("connection unknown to ViaVersion")
    val info =
      call(getProtocolInfo, user) ?: return ClientVersion.Unknown("no ViaVersion protocol info")
    val client = clientProtocolOf(info)
    val server = serverProtocolOf(info)
    return when {
      client != server -> ClientVersion.Translated(client, server)
      server != proxyProtocol ->
        ClientVersion.Unknown("ViaVersion reports $server, Velocity sees $proxyProtocol")
      else -> ClientVersion.Native(client)
    }
  }

  companion object {
    const val PLUGIN_ID = "viaversion"
    const val VIA_CLASS = "com.viaversion.viaversion.api.Via"
    const val USER_CONNECTION_CLASS = "com.viaversion.viaversion.api.connection.UserConnection"

    /**
     * Looks up ViaVersion's API in [classLoader] (ViaVersion's). Never throws. The class names are
     * parameters for tests only.
     */
    fun find(
      classLoader: ClassLoader,
      viaClass: String = VIA_CLASS,
      userConnectionClass: String = USER_CONNECTION_CLASS,
    ): ViaVersionLookup {
      var member = ""
      fun <T> step(description: String, block: () -> T): T {
        member = description
        return block()
      }
      return try {
        fun type(name: String): Class<*> =
          step("class $name") { Class.forName(name, false, classLoader) }
        fun Class<*>.method(name: String): Method =
          step("method ${simpleName}.$name") { getMethod(name) }

        val getManager = type(viaClass).method("getManager")
        val getConnectionManager = getManager.returnType.method("getConnectionManager")
        val getConnections = getConnectionManager.returnType.method("getConnections")
        val userConnection = type(userConnectionClass)
        val getChannel = userConnection.method("getChannel")
        step("return type of UserConnection.getChannel") {
          require(Channel::class.java.isAssignableFrom(getChannel.returnType))
        }
        val getProtocolInfo = userConnection.method("getProtocolInfo")
        val info = getProtocolInfo.returnType
        val clientProtocolOf =
          step("client version of ProtocolInfo") {
            versionReader(info, "protocolVersion", "getProtocolVersion")
          }
        val serverProtocolOf =
          step("server version of ProtocolInfo") {
            versionReader(info, "serverProtocolVersion", "getServerProtocolVersion")
          }
        ViaVersionLookup.Found(
          ViaVersionProbe(
            getManager,
            getConnectionManager,
            getConnections,
            getChannel,
            getProtocolInfo,
            clientProtocolOf,
            serverProtocolOf,
          )
        )
      } catch (e: Throwable) {
        ViaVersionLookup.Missing(member, e)
      }
    }

    /**
     * ViaVersion 5 returns a version object (`protocolVersion().getVersion()`), older releases a
     * number (`getProtocolVersion()`).
     */
    private fun versionReader(
      info: Class<*>,
      objectGetter: String,
      intGetter: String,
    ): (Any) -> Int {
      val asObject = info.methods.firstOrNull { it.name == objectGetter && it.parameterCount == 0 }
      if (asObject != null && !asObject.returnType.isPrimitive) {
        val getVersion = asObject.returnType.getMethod("getVersion")
        return { call(getVersion, call(asObject, it)) as Int }
      }
      val asInt = info.getMethod(intGetter)
      require(asInt.returnType == Int::class.javaPrimitiveType) {
        "$intGetter returns ${asInt.returnType}"
      }
      return { call(asInt, it) as Int }
    }

    private fun call(method: Method, target: Any?): Any? =
      try {
        method.invoke(target)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }
  }
}
