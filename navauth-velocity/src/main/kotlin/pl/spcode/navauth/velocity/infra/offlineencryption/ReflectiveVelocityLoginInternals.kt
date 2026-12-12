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

import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.proxy.Player
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Names of the Velocity classes [ReflectiveVelocityLoginInternals] uses; tests point it at fakes.
 */
data class VelocityClassNames(
  val connectedPlayer: String = "com.velocitypowered.proxy.connection.client.ConnectedPlayer",
  val minecraftConnection: String = "com.velocitypowered.proxy.connection.MinecraftConnection",
  val authSessionHandler: String = "com.velocitypowered.proxy.connection.client.AuthSessionHandler",
  val connections: String = "com.velocitypowered.proxy.network.Connections",
  val encryptionRequest: String =
    "com.velocitypowered.proxy.protocol.packet.EncryptionRequestPacket",
  val encryptionResponse: String =
    "com.velocitypowered.proxy.protocol.packet.EncryptionResponsePacket",
  val packetDirection: String = "com.velocitypowered.proxy.protocol.ProtocolUtils\$Direction",
  // Minecraft 26.4 (optional, ReflectiveVelocityKeyExchangeInternals)
  val sessionKeyExchange: String = "com.velocitypowered.proxy.crypto.SessionKeyExchange",
  val sessionKeys: String = "com.velocitypowered.proxy.crypto.SessionKeyExchange\$SessionKeys",
  val applyOptions: String =
    "com.velocitypowered.proxy.protocol.packet.ClientboundApplyOptionsPacket",
  val optionsApplied: String =
    "com.velocitypowered.proxy.protocol.packet.ServerboundOptionsAppliedPacket",
  val connectionOptions: String = "com.velocitypowered.proxy.protocol.packet.ConnectionOptions",
)

/** Result of [ReflectiveVelocityLoginInternals.find]. */
sealed interface VelocityInternalsLookup {
  data class Found(val internals: VelocityLoginInternals) : VelocityInternalsLookup

  /** [member] is missing or not what NavAuth expects, e.g. after a Velocity update. */
  data class Missing(val member: String, val cause: Throwable) : VelocityInternalsLookup
}

/**
 * [VelocityLoginInternals] through reflection on the running Velocity. Every member is looked up
 * once by [find]; NavAuth has no compile dependency on Velocity's proxy classes.
 */
class ReflectiveVelocityLoginInternals
private constructor(
  override val handlerName: String,
  override val cipherDecoderName: String,
  override val compressionDecoderName: String,
  private val connectedPlayer: Class<*>,
  private val getConnection: Method,
  private val getChannel: Method,
  private val getState: Method,
  private val loginState: Any,
  private val enableEncryption: Method,
  private val getActiveSessionHandler: Method,
  private val authSessionHandler: Class<*>,
  private val authLoginState: Field,
  private val authLoginStart: Any,
  private val newRequest: Constructor<*>,
  private val setPublicKey: Method,
  private val setVerifyToken: Method,
  private val shouldAuthenticate: Field,
  private val response: Class<*>,
  private val getSharedSecret: Method,
  private val getVerifyToken: Method,
) : VelocityLoginInternals {

  override fun connectionOf(player: Player): Any? =
    if (connectedPlayer.isInstance(player)) call(getConnection, player) else null

  override fun channelOf(connection: Any): Channel = call(getChannel, connection) as Channel

  override fun isInLoginState(connection: Any): Boolean = call(getState, connection) === loginState

  override fun isBeforeLoginSuccess(connection: Any): Boolean {
    val handler = call(getActiveSessionHandler, connection) ?: return false
    return authSessionHandler.isInstance(handler) && authLoginState.get(handler) === authLoginStart
  }

  override fun newEncryptionRequest(publicKey: ByteArray, verifyToken: ByteArray): Any =
    buildRequest(
      newRequest,
      setPublicKey,
      setVerifyToken,
      shouldAuthenticate,
      publicKey,
      verifyToken,
    )

  override fun isEncryptionResponse(packet: Any): Boolean = response.isInstance(packet)

  override fun sharedSecretOf(response: Any): ByteArray =
    call(getSharedSecret, response) as ByteArray

  override fun verifyTokenOf(response: Any): ByteArray = call(getVerifyToken, response) as ByteArray

  override fun enableEncryption(connection: Any, sharedSecret: ByteArray) {
    call(enableEncryption, connection, sharedSecret)
  }

  companion object {

    /**
     * Looks up every member in [classLoader] (Velocity's) and checks that an Encryption Request
     * really says "do not authenticate" when encoded for Minecraft 1.20.5, and that Velocity's
     * login session handler has the state that tells whether Login Success was sent. Never throws:
     * anything missing or different is a [VelocityInternalsLookup.Missing] naming the member.
     */
    fun find(
      classLoader: ClassLoader,
      names: VelocityClassNames = VelocityClassNames(),
    ): VelocityInternalsLookup {
      var member = ""
      fun <T> step(description: String, block: () -> T): T {
        member = description
        return block()
      }

      return try {
        fun type(name: String): Class<*> =
          step("class $name") { Class.forName(name, false, classLoader) }
        fun Class<*>.method(name: String, vararg parameters: Class<*>): Method =
          step("method ${simpleName}.$name") { getMethod(name, *parameters) }
        fun Method.mustReturn(expected: Class<*>) =
          step("return type of ${declaringClass.simpleName}.$name") {
            require(expected.isAssignableFrom(returnType)) { "returns $returnType" }
          }
        fun Class<*>.constant(name: String): String =
          step("constant ${simpleName}.$name") { getField(name).get(null) as String }

        val connectedPlayer = type(names.connectedPlayer)
        val connection = type(names.minecraftConnection)
        val getConnection = connectedPlayer.method("getConnection")
        getConnection.mustReturn(connection)
        val getChannel = connection.method("getChannel")
        getChannel.mustReturn(Channel::class.java)
        val getState = connection.method("getState")
        val loginState =
          step("enum constant ${getState.returnType.simpleName}.LOGIN") {
            getState.returnType.enumConstants.single { (it as Enum<*>).name == "LOGIN" }
          }
        val enableEncryption = connection.method("enableEncryption", ByteArray::class.java)
        val getActiveSessionHandler = connection.method("getActiveSessionHandler")

        // the login's session handler: START until it sends Login Success
        val authSessionHandler = type(names.authSessionHandler)
        val authLoginState =
          step("field ${authSessionHandler.simpleName}.loginState") {
            authSessionHandler.getDeclaredField("loginState").also {
              require(it.type.isEnum) { "is ${it.type}" }
              it.isAccessible = true
            }
          }
        val authLoginStart =
          step("enum constant ${authLoginState.type.simpleName}.START") {
            authLoginState.type.enumConstants.single { (it as Enum<*>).name == "START" }
          }

        val connections = type(names.connections)
        val handlerName = connections.constant("HANDLER")
        val cipherDecoderName = connections.constant("CIPHER_DECODER")
        val compressionDecoderName = connections.constant("COMPRESSION_DECODER")

        val request = type(names.encryptionRequest)
        val newRequest = step("constructor ${request.simpleName}()") { request.getConstructor() }
        val setPublicKey = request.method("setPublicKey", ByteArray::class.java)
        val setVerifyToken = request.method("setVerifyToken", ByteArray::class.java)
        val shouldAuthenticate =
          step("field ${request.simpleName}.shouldAuthenticate") {
            request.getDeclaredField("shouldAuthenticate").also {
              require(it.type == Boolean::class.javaPrimitiveType) { "is ${it.type}" }
              it.isAccessible = true
            }
          }

        val response = type(names.encryptionResponse)
        val getSharedSecret = response.method("getSharedSecret")
        getSharedSecret.mustReturn(ByteArray::class.java)
        val getVerifyToken = response.method("getVerifyToken")
        getVerifyToken.mustReturn(ByteArray::class.java)

        val direction = type(names.packetDirection)
        val clientbound =
          step("enum constant ${direction.simpleName}.CLIENTBOUND") {
            direction.enumConstants.single { (it as Enum<*>).name == "CLIENTBOUND" }
          }
        val encode =
          request.method(
            "encode",
            ByteBuf::class.java,
            direction,
            ProtocolVersion::class.java,
          )
        step("${request.simpleName} encoded for Minecraft 1.20.5 (authenticate flag)") {
          fun lastByte(authenticate: Boolean): Int {
            val packet =
              buildRequest(
                newRequest,
                setPublicKey,
                setVerifyToken,
                shouldAuthenticate,
                byteArrayOf(1, 2, 3),
                byteArrayOf(4, 5, 6, 7),
              )
            shouldAuthenticate.setBoolean(packet, authenticate)
            val buffer = Unpooled.buffer()
            try {
              call(encode, packet, buffer, clientbound, ProtocolVersion.MINECRAFT_1_20_5)
              return buffer.getByte(buffer.writerIndex() - 1).toInt()
            } finally {
              buffer.release()
            }
          }
          require(lastByte(authenticate = false) == 0 && lastByte(authenticate = true) == 1) {
            "the last byte is not the authenticate flag"
          }
        }

        VelocityInternalsLookup.Found(
          ReflectiveVelocityLoginInternals(
            handlerName,
            cipherDecoderName,
            compressionDecoderName,
            connectedPlayer,
            getConnection,
            getChannel,
            getState,
            loginState,
            enableEncryption,
            getActiveSessionHandler,
            authSessionHandler,
            authLoginState,
            authLoginStart,
            newRequest,
            setPublicKey,
            setVerifyToken,
            shouldAuthenticate,
            response,
            getSharedSecret,
            getVerifyToken,
          )
        )
      } catch (e: Throwable) {
        VelocityInternalsLookup.Missing(member, e)
      }
    }

    private fun buildRequest(
      constructor: Constructor<*>,
      setPublicKey: Method,
      setVerifyToken: Method,
      shouldAuthenticate: Field,
      publicKey: ByteArray,
      verifyToken: ByteArray,
    ): Any {
      val packet =
        try {
          constructor.newInstance()
        } catch (e: InvocationTargetException) {
          throw e.cause ?: e
        }
      call(setPublicKey, packet, publicKey)
      call(setVerifyToken, packet, verifyToken)
      shouldAuthenticate.setBoolean(packet, false)
      return packet
    }

    private fun call(method: Method, target: Any, vararg arguments: Any?): Any? =
      try {
        method.invoke(target, *arguments)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }
  }
}
