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
import io.netty.channel.ChannelHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Real client versions when ViaVersion translates on the proxy. ViaVersion shows Velocity a version
 * Velocity supports: a newer client looks like Velocity's newest version, an old one like a
 * supported one. It puts its decoder (`via-decoder`, before Velocity's `minecraft-decoder`) and its
 * encoder (`via-encoder`) into every client connection's pipeline from the handshake on; both carry
 * the connection's `UserConnection`, whose protocol info holds the client's version and the version
 * Velocity sees. They are read by reflection: NavAuth does not compile against ViaVersion.
 *
 * ViaVersion's own connection list cannot be used: a connection joins it only at Login Success,
 * after PermissionsSetup, where NavAuth asks.
 *
 * - no ViaVersion handler in the pipeline: [ClientVersion.Native], Velocity's version;
 * - a handler whose two versions are equal (not translated) and equal to Velocity's: native;
 * - different versions: [ClientVersion.Translated];
 * - a handler NavAuth cannot read, or any error: [ClientVersion.Unknown] (never asked).
 *
 * [handlerNames] and [packagePrefixes] tell ViaVersion's handlers apart (by pipeline name, or by a
 * class or interface of the handler); they are parameters for tests only.
 */
class ViaVersionProbe(
  private val handlerNames: Set<String> = HANDLER_NAMES,
  private val packagePrefixes: List<String> = PACKAGE_PREFIXES,
) : ClientVersionProbe {

  override fun clientVersion(channel: Channel, proxyProtocol: Int): ClientVersion {
    val translators =
      channel.pipeline().toList().filter { (name, handler) -> isTranslator(name, handler) }
    if (translators.isEmpty()) return ClientVersion.Native(proxyProtocol)
    // the decoder first: its connection is the one of the client's packets
    val handlers = translators.sortedBy { (name, _) -> name != DECODER_NAME }.map { it.value }
    return try {
      val info =
        handlers.firstNotNullOfOrNull { protocolInfoOf(it) }
          ?: return ClientVersion.Unknown(
            "ViaVersion's connection cannot be read (${handlers.first().javaClass.name})"
          )
      val client = versionOf(info, "protocolVersion", "getProtocolVersion")
      val server = versionOf(info, "serverProtocolVersion", "getServerProtocolVersion")
      when {
        client == null || server == null ->
          ClientVersion.Unknown("ViaVersion has no version for this connection yet")
        client != server -> ClientVersion.Translated(client, server)
        server != proxyProtocol ->
          ClientVersion.Unknown("ViaVersion reports $server, Velocity sees $proxyProtocol")
        else -> ClientVersion.Native(client)
      }
    } catch (e: Throwable) {
      ClientVersion.Unknown("ViaVersion's connection cannot be read: $e")
    }
  }

  private fun isTranslator(name: String, handler: ChannelHandler): Boolean =
    name in handlerNames ||
      hierarchy(handler.javaClass).any { type -> packagePrefixes.any { type.name.startsWith(it) } }

  /** The handler's protocol info: through `connection()`, or a field holding the connection. */
  private fun protocolInfoOf(handler: ChannelHandler): Any? {
    val user = USER_CONNECTION.get(handler.javaClass)?.invoke(handler) ?: return null
    return call(publicMethod(user.javaClass, "getProtocolInfo") ?: return null, user)
  }

  /** `protocolVersion().getVersion()` of current releases, the number getter of older ones. */
  private fun versionOf(info: Any, objectGetter: String, intGetter: String): Int? {
    val asObject = publicMethod(info.javaClass, objectGetter)
    if (asObject != null && !asObject.returnType.isPrimitive) {
      val version = call(asObject, info) ?: return null
      val number = call(publicMethod(version.javaClass, "getVersion")!!, version) as Int
      return number.takeIf { it >= 0 }
    }
    val asInt = publicMethod(info.javaClass, intGetter) ?: error("no $intGetter")
    return (call(asInt, info) as Int).takeIf { it >= 0 }
  }

  companion object {
    const val DECODER_NAME = "via-decoder"
    const val ENCODER_NAME = "via-encoder"

    /** ViaVersion's default handler names (`ViaInjector.getDecoderName`, `getEncoderName`). */
    val HANDLER_NAMES = setOf(DECODER_NAME, ENCODER_NAME)

    /** ViaVersion's classes, for handlers added under other names. */
    val PACKAGE_PREFIXES = listOf("com.viaversion.")

    /** How to get the `UserConnection` of a handler class, or `null` when it has none. */
    private val USER_CONNECTION =
      object : ClassValue<((Any) -> Any?)?>() {
        override fun computeValue(type: Class<*>): ((Any) -> Any?)? {
          // current releases: ViaChannelHandler.connection()
          publicMethod(type, "connection")?.let { method ->
            return { call(method, it) }
          }
          // older releases: a private field (`info`) of the connection's type
          val field =
            generateSequence(type) { it.superclass }
              .flatMap { it.declaredFields.asSequence() }
              .firstOrNull { field -> publicMethod(field.type, "getProtocolInfo") != null }
              ?: return null
          if (!field.trySetAccessible()) return null
          return { field.get(it) }
        }
      }

    private fun hierarchy(type: Class<*>): Sequence<Class<*>> =
      generateSequence(type) { it.superclass }.flatMap { sequenceOf(it) + interfacesOf(it) }

    private fun interfacesOf(type: Class<*>): Sequence<Class<*>> =
      type.interfaces.asSequence().flatMap { sequenceOf(it) + interfacesOf(it) }

    private fun publicMethod(type: Class<*>, name: String): Method? =
      type.methods
        .firstOrNull { it.name == name && it.parameterCount == 0 }
        ?.also { it.trySetAccessible() }

    private fun call(method: Method, target: Any): Any? =
      try {
        method.invoke(target)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }
  }
}
