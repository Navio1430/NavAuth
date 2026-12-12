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
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.KeyPair
import java.security.PublicKey
import java.security.SecureRandom
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityKeyExchangeInternals.SessionKeys

/** Result of [ReflectiveVelocityKeyExchangeInternals.find]. */
sealed interface KeyExchangeLookup {
  data class Found(val internals: VelocityKeyExchangeInternals) : KeyExchangeLookup

  /** [member] is missing or not what NavAuth expects, e.g. a Velocity build without 26.4. */
  data class Missing(val member: String, val cause: Throwable) : KeyExchangeLookup
}

/**
 * [VelocityKeyExchangeInternals] through reflection on the running Velocity. Every member is looked
 * up once by [find]; a Velocity build without Minecraft 26.4 has none of them, and then only 26.4
 * players are not asked.
 */
class ReflectiveVelocityKeyExchangeInternals
private constructor(
  private val generateKeyPair: Method,
  private val parsePublicKey: Method,
  private val deriveServerSide: Method,
  private val integrityDigest: Method,
  private val newRequest: Constructor<*>,
  private val setServerId: Method,
  private val setPublicKey: Method,
  private val setSalt: Method,
  private val shouldAuthenticate: Field,
  private val getPublicKey: Method,
  private val getSignature: Method,
  private val newApplyOptions: Constructor<*>,
  private val encryptionOption: Byte,
  private val optionsApplied: Class<*>,
  private val enableEncryption: Method,
) : VelocityKeyExchangeInternals {

  override fun newKeyPair(random: SecureRandom): KeyPair =
    call(generateKeyPair, null, random) as KeyPair

  override fun newKeyRequest(serverId: String, publicKey: ByteArray, salt: Long): Any =
    buildRequest(
      newRequest,
      setServerId,
      setPublicKey,
      setSalt,
      shouldAuthenticate,
      serverId,
      publicKey,
      salt,
    )

  override fun clientKeyOf(response: Any): ByteArray = call(getPublicKey, response) as ByteArray

  override fun signatureOf(response: Any): ByteArray = call(getSignature, response) as ByteArray

  override fun sessionKeys(
    keyPair: KeyPair,
    serverId: String,
    clientKey: ByteArray,
    username: String,
    protocol: Int,
    salt: Long,
  ): SessionKeys {
    val clientPublicKey = call(parsePublicKey, null, clientKey) as PublicKey
    val keys =
      call(
        deriveServerSide,
        null,
        keyPair,
        serverId,
        clientPublicKey,
        username,
        protocol,
        salt,
        false,
      ) ?: error("no session keys")
    return SessionKeys(call(integrityDigest, keys) as ByteArray, keys)
  }

  override fun newApplyEncryption(): Any = construct(newApplyOptions, encryptionOption)

  override fun isOptionsApplied(packet: Any): Boolean = optionsApplied.isInstance(packet)

  override fun enableEncryption(connection: Any, keys: SessionKeys) {
    call(enableEncryption, connection, keys.velocityKeys)
  }

  companion object {

    /** Minecraft 26.4, the protocol of the key exchange. */
    const val PROTOCOL = 778

    /**
     * Looks up every member in [classLoader] (Velocity's) and checks that a 26.4 Encryption Request
     * encodes as Minecraft 26.4 reads it (salt, server id, key, then "do not authenticate") and
     * that Apply Options encodes as the encryption option alone. Never throws: anything missing or
     * different is a [KeyExchangeLookup.Missing] naming the member.
     */
    fun find(
      classLoader: ClassLoader,
      names: VelocityClassNames = VelocityClassNames(),
    ): KeyExchangeLookup {
      var member = ""
      fun <T> step(description: String, block: () -> T): T {
        member = description
        return block()
      }

      return try {
        val version =
          step("Minecraft 26.4 (protocol $PROTOCOL) in Velocity's protocol versions") {
            ProtocolVersion.getProtocolVersion(PROTOCOL).also {
              require(it.protocol == PROTOCOL) { "unknown protocol" }
            }
          }
        fun type(name: String): Class<*> =
          step("class $name") { Class.forName(name, false, classLoader) }
        fun Class<*>.method(name: String, vararg parameters: Class<*>): Method =
          step("method ${simpleName}.$name") { getMethod(name, *parameters) }
        fun Class<*>.staticMethod(name: String, vararg parameters: Class<*>): Method =
          method(name, *parameters).also {
            step("static method ${simpleName}.$name") {
              require(Modifier.isStatic(it.modifiers)) { "is not static" }
            }
          }
        fun Method.mustReturn(expected: Class<*>) =
          step("return type of ${declaringClass.simpleName}.$name") {
            require(expected.isAssignableFrom(returnType)) { "returns $returnType" }
          }

        val exchange = type(names.sessionKeyExchange)
        val sessionKeys = type(names.sessionKeys)
        val generateKeyPair = exchange.staticMethod("generateKeyPair", SecureRandom::class.java)
        generateKeyPair.mustReturn(KeyPair::class.java)
        val parsePublicKey = exchange.staticMethod("parsePublicKey", ByteArray::class.java)
        parsePublicKey.mustReturn(PublicKey::class.java)
        val deriveServerSide =
          exchange.staticMethod(
            "deriveServerSide",
            KeyPair::class.java,
            String::class.java,
            PublicKey::class.java,
            String::class.java,
            Int::class.javaPrimitiveType!!,
            Long::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
          )
        deriveServerSide.mustReturn(sessionKeys)
        val integrityDigest = sessionKeys.method("integrityDigest")
        integrityDigest.mustReturn(ByteArray::class.java)

        val connection = type(names.minecraftConnection)
        val enableEncryption = connection.method("enableEncryption", sessionKeys)

        val request = type(names.encryptionRequest)
        val newRequest = step("constructor ${request.simpleName}()") { request.getConstructor() }
        val setServerId = request.method("setServerId", String::class.java)
        val setPublicKey = request.method("setPublicKey", ByteArray::class.java)
        val setSalt = request.method("setSalt", Long::class.javaPrimitiveType!!)
        val shouldAuthenticate =
          step("field ${request.simpleName}.shouldAuthenticate") {
            request.getDeclaredField("shouldAuthenticate").also {
              require(it.type == Boolean::class.javaPrimitiveType) { "is ${it.type}" }
              it.isAccessible = true
            }
          }

        val response = type(names.encryptionResponse)
        val getPublicKey = response.method("getPublicKey")
        getPublicKey.mustReturn(ByteArray::class.java)
        val getSignature = response.method("getSignature")
        getSignature.mustReturn(ByteArray::class.java)

        val applyOptions = type(names.applyOptions)
        val newApplyOptions =
          step("constructor ${applyOptions.simpleName}(byte)") {
            applyOptions.getConstructor(Byte::class.javaPrimitiveType)
          }
        val encryptionOption =
          step("constant ConnectionOptions.ENCRYPTION") {
            type(names.connectionOptions).getField("ENCRYPTION").getByte(null)
          }
        val optionsApplied = type(names.optionsApplied)

        val direction = type(names.packetDirection)
        val clientbound =
          step("enum constant ${direction.simpleName}.CLIENTBOUND") {
            direction.enumConstants.single { (it as Enum<*>).name == "CLIENTBOUND" }
          }
        fun encoded(packet: Any): ByteArray {
          val encode =
            packet.javaClass.method(
              "encode",
              ByteBuf::class.java,
              direction,
              ProtocolVersion::class.java,
            )
          val buffer = Unpooled.buffer()
          try {
            call(encode, packet, buffer, clientbound, version)
            return ByteBufUtil.getBytes(buffer)
          } finally {
            buffer.release()
          }
        }
        step("${request.simpleName} encoded for Minecraft 26.4") {
          val salt = 0x0102030405060708L
          val key = byteArrayOf(9, 10, 11)
          fun encodedRequest(authenticate: Boolean): ByteArray {
            val packet =
              buildRequest(
                newRequest,
                setServerId,
                setPublicKey,
                setSalt,
                shouldAuthenticate,
                "ab",
                key,
                salt,
              )
            shouldAuthenticate.setBoolean(packet, authenticate)
            return encoded(packet)
          }
          // salt (8 bytes), server id (length 2, "ab"), key (length 3), authenticate
          val expected =
            byteArrayOf(
              1,
              2,
              3,
              4,
              5,
              6,
              7,
              8,
              2,
              'a'.code.toByte(),
              'b'.code.toByte(),
              3,
              9,
              10,
              11,
            )
          require(encodedRequest(authenticate = false) contentEquals expected + 0) {
            "not salt, server id, key and authenticate = false"
          }
          require(encodedRequest(authenticate = true) contentEquals expected + 1) {
            "the last byte is not the authenticate flag"
          }
        }
        step("${applyOptions.simpleName} encoded for Minecraft 26.4") {
          require(
            encoded(construct(newApplyOptions, encryptionOption)) contentEquals byteArrayOf(1)
          ) {
            "not the encryption option alone"
          }
        }

        KeyExchangeLookup.Found(
          ReflectiveVelocityKeyExchangeInternals(
            generateKeyPair,
            parsePublicKey,
            deriveServerSide,
            integrityDigest,
            newRequest,
            setServerId,
            setPublicKey,
            setSalt,
            shouldAuthenticate,
            getPublicKey,
            getSignature,
            newApplyOptions,
            encryptionOption,
            optionsApplied,
            enableEncryption,
          )
        )
      } catch (e: Throwable) {
        KeyExchangeLookup.Missing(member, e)
      }
    }

    private fun buildRequest(
      constructor: Constructor<*>,
      setServerId: Method,
      setPublicKey: Method,
      setSalt: Method,
      shouldAuthenticate: Field,
      serverId: String,
      publicKey: ByteArray,
      salt: Long,
    ): Any {
      val packet = construct(constructor)
      call(setServerId, packet, serverId)
      call(setPublicKey, packet, publicKey)
      call(setSalt, packet, salt)
      shouldAuthenticate.setBoolean(packet, false)
      return packet
    }

    private fun construct(constructor: Constructor<*>, vararg arguments: Any?): Any =
      try {
        constructor.newInstance(*arguments)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }

    private fun call(method: Method, target: Any?, vararg arguments: Any?): Any? =
      try {
        method.invoke(target, *arguments)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }
  }
}
