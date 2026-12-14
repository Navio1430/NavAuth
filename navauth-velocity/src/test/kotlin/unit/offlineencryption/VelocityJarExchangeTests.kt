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

import com.velocitypowered.api.network.ProtocolVersion
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.security.KeyPairGenerator
import java.security.SecureRandom
import pl.spcode.navauth.velocity.infra.offlineencryption.ExchangeResult
import pl.spcode.navauth.velocity.infra.offlineencryption.KeyExchangeLookup
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionExchange
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineKeyExchange
import pl.spcode.navauth.velocity.infra.offlineencryption.ReflectiveVelocityKeyExchangeInternals
import pl.spcode.navauth.velocity.infra.offlineencryption.ReflectiveVelocityLoginInternals
import pl.spcode.navauth.velocity.infra.offlineencryption.RotatingKeyPair
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityInternalsLookup
import unit.offlineencryption.fake.KeyExchangeClient
import unit.offlineencryption.fake.KeyExchangeKeys
import unit.offlineencryption.fake.TestClient

/**
 * Offline encryption against a real Velocity jar (`./gradlew :navauth-velocity:test
 * -PvelocityJar=<velocity.jar>`; skipped without it): NavAuth finds every member it needs, and a
 * login connection built from Velocity's own codecs and cipher is encrypted with a client that
 * speaks the protocol byte by byte. Run it after every Velocity update.
 */
class VelocityJarExchangeTests :
  FunSpec({
    val jar = System.getProperty("navauth.velocityJar")?.let(::File)?.takeIf { it.isFile }

    // the build puts the jar first on the class path, so its classes and the Velocity API come from
    // the same build (log4j2-test.xml keeps Velocity's log4j on the console)
    val velocity: ClassLoader by lazy {
      URLClassLoader(arrayOf(jar!!.toURI().toURL()), javaClass.classLoader)
    }

    fun type(name: String): Class<*> = Class.forName(name, true, velocity)

    fun constant(type: Class<*>, name: String): Any =
      type.enumConstants.single { (it as Enum<*>).name == name }

    fun handler(name: String, vararg arguments: Any): ChannelHandler {
      val type = type("com.velocitypowered.proxy.protocol.netty.$name")
      return type.constructors
        .single { it.parameterCount == arguments.size }
        .newInstance(*arguments) as ChannelHandler
    }

    fun writeVarInt(out: ByteArrayOutputStream, value: Int) {
      var rest = value
      while (rest and 0x7F.inv() != 0) {
        out.write((rest and 0x7F) or 0x80)
        rest = rest ushr 7
      }
      out.write(rest)
    }

    fun frame(body: ByteArrayOutputStream.() -> Unit): ByteArray {
      val content = ByteArrayOutputStream().apply(body).toByteArray()
      return ByteArrayOutputStream()
        .apply {
          writeVarInt(this, content.size)
          write(content)
        }
        .toByteArray()
    }

    fun ByteBuf.readVarInt(): Int {
      var value = 0
      var shift = 0
      while (true) {
        val byte = readByte().toInt()
        value = value or ((byte and 0x7F) shl shift)
        if (byte and 0x80 == 0) return value
        shift += 7
      }
    }

    fun ByteBuf.readByteArray(): ByteArray = ByteArray(readVarInt()).also { readBytes(it) }

    fun outbound(channel: EmbeddedChannel): ByteArray {
      val out = ByteArrayOutputStream()
      while (true) {
        val buffer = channel.readOutbound<ByteBuf>() ?: break
        out.write(ByteArray(buffer.readableBytes()).also { buffer.readBytes(it) })
        buffer.release()
      }
      return out.toByteArray()
    }

    /**
     * A login connection as Velocity's server channel initializer builds it, with Velocity's login
     * session handler in [loginState] (made without its constructor, which needs a running proxy).
     */
    fun loginConnection(
      loginState: String,
      protocol: ProtocolVersion = ProtocolVersion.MINECRAFT_1_21_4,
    ): Pair<EmbeddedChannel, Any> {
      val direction = type("com.velocitypowered.proxy.protocol.ProtocolUtils\$Direction")
      val serverbound = constant(direction, "SERVERBOUND")
      val clientbound = constant(direction, "CLIENTBOUND")

      // the pipeline of Velocity's server channel initializer
      val channel = EmbeddedChannel()
      val pipeline = channel.pipeline()
      pipeline.addLast("frame-decoder", handler("MinecraftVarintFrameDecoder", serverbound))
      pipeline.addLast(
        "frame-encoder",
        type("com.velocitypowered.proxy.protocol.netty.MinecraftVarintLengthEncoder")
          .getField("INSTANCE")
          .get(null) as ChannelHandler,
      )
      pipeline.addLast("minecraft-decoder", handler("MinecraftDecoder", serverbound))
      pipeline.addLast("minecraft-encoder", handler("MinecraftEncoder", clientbound))
      val connectionType = type("com.velocitypowered.proxy.connection.MinecraftConnection")
      val connection =
        connectionType.constructors
          .single { it.parameterCount == 2 && it.parameterTypes[0] == Channel::class.java }
          .newInstance(channel, null)
      pipeline.addLast("handler", connection as ChannelHandler)
      connectionType
        .getMethod("setProtocolVersion", ProtocolVersion::class.java)
        .invoke(connection, protocol)
      val stateRegistry = type("com.velocitypowered.proxy.protocol.StateRegistry")
      connectionType
        .getMethod("setState", stateRegistry)
        .invoke(connection, constant(stateRegistry, "LOGIN"))
      val authSessionHandler =
        type("com.velocitypowered.proxy.connection.client.AuthSessionHandler")
      val sessionHandler = unsafeAllocate(authSessionHandler)
      authSessionHandler.getDeclaredField("loginState").apply {
        isAccessible = true
        set(sessionHandler, constant(this.type, loginState))
      }
      connectionType.getDeclaredField("activeSessionHandler").apply {
        isAccessible = true
        set(connection, sessionHandler)
      }
      return channel to connection
    }

    test("every member NavAuth uses exists in this Velocity build").config(enabled = jar != null) {
      ReflectiveVelocityLoginInternals.find(velocity)
        .shouldBeInstanceOf<VelocityInternalsLookup.Found>()
    }

    test("Velocity's login connection is encrypted with a byte-level 1.21.4 client").config(
      enabled = jar != null
    ) {
      val internals =
        ReflectiveVelocityLoginInternals.find(velocity)
          .shouldBeInstanceOf<VelocityInternalsLookup.Found>()
          .internals
      val (channel, connection) = loginConnection("START")
      val pipeline = channel.pipeline()

      val keyPair =
        KeyPairGenerator.getInstance("RSA")
          .apply { initialize(RotatingKeyPair.RSA_KEY_BITS) }
          .generateKeyPair()
      val exchange =
        OfflineEncryptionExchange(internals, connection, channel, keyPair, SecureRandom())
      exchange.start()
      val received = mutableListOf<Any>()
      pipeline.addBefore(
        "handler",
        "recorder",
        object : ChannelInboundHandlerAdapter() {
          override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            received += msg
          }
        },
      )

      // Encryption Request, as the client reads it
      val request = Unpooled.wrappedBuffer(outbound(channel))
      request.readVarInt() shouldBe request.readableBytes()
      request.readVarInt() shouldBe 0x01
      String(request.readByteArray()) shouldBe ""
      val publicKey = request.readByteArray()
      val verifyToken = request.readByteArray()
      request.readBoolean() shouldBe false // do not authenticate with Mojang
      request.readableBytes() shouldBe 0

      // Encryption Response; the client encrypts everything after it
      val client = TestClient()
      val (secret, token) = client.answer(publicKey, verifyToken)
      channel.writeInbound(
        Unpooled.wrappedBuffer(
          frame {
            writeVarInt(this, 0x01)
            writeVarInt(this, secret.size)
            write(secret)
            writeVarInt(this, token.size)
            write(token)
          }
        )
      )

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      pipeline.get("cipher-decoder").shouldNotBeNull()
      pipeline.get("cipher-encoder").shouldNotBeNull()
      pipeline.get(OfflineEncryptionExchange.HANDLER_NAME) shouldBe null

      // what Velocity sends next (Set Compression 256), as the client decrypts it
      val setCompression =
        type("com.velocitypowered.proxy.protocol.packet.SetCompressionPacket")
          .getConstructor(Int::class.javaPrimitiveType)
          .newInstance(256)
      channel.writeAndFlush(setCompression)
      client.decrypt(outbound(channel)) shouldBe byteArrayOf(3, 0x03, 0x80.toByte(), 0x02)

      // what the client sends at the end of the login (Login Acknowledged), encrypted
      channel.writeInbound(
        Unpooled.wrappedBuffer(client.encrypt(frame { writeVarInt(this, 0x03) }))
      )
      received.single().javaClass.simpleName shouldBe "LoginAcknowledgedPacket"
    }

    // the Velocity API on the class path is the jar's: it knows 26.4 when the jar supports it
    val minecraft264 = ProtocolVersion.getProtocolVersion(778)
    val jarHas264 = jar != null && minecraft264 != ProtocolVersion.UNKNOWN

    test("the 26.4 key exchange is found exactly when this Velocity build supports 26.4").config(
      enabled = jar != null
    ) {
      val lookup = ReflectiveVelocityKeyExchangeInternals.find(velocity)
      if (jarHas264) {
        lookup.shouldBeInstanceOf<KeyExchangeLookup.Found>()
      } else {
        lookup.shouldBeInstanceOf<KeyExchangeLookup.Missing>().member shouldBe
          "Minecraft 26.4 (protocol 778) in Velocity's protocol versions"
      }
    }

    test("Velocity's 26.4 login connection is encrypted with a byte-level 26.4 client").config(
      enabled = jarHas264
    ) {
      val internals =
        ReflectiveVelocityLoginInternals.find(velocity)
          .shouldBeInstanceOf<VelocityInternalsLookup.Found>()
          .internals
      val keyExchange =
        ReflectiveVelocityKeyExchangeInternals.find(velocity)
          .shouldBeInstanceOf<KeyExchangeLookup.Found>()
          .internals
      val (channel, connection) = loginConnection("START", minecraft264)
      val pipeline = channel.pipeline()

      val exchange =
        OfflineKeyExchange(
          internals,
          keyExchange,
          connection,
          channel,
          "Steve",
          778,
          SecureRandom(),
        )
      exchange.start()
      val received = mutableListOf<Any>()
      pipeline.addBefore(
        "handler",
        "recorder",
        object : ChannelInboundHandlerAdapter() {
          override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            received += msg
          }
        },
      )

      // 26.4 Encryption Request, as the client reads it
      val request = Unpooled.wrappedBuffer(outbound(channel))
      request.readVarInt() shouldBe request.readableBytes()
      request.readVarInt() shouldBe 0x01
      val salt = request.readLong()
      String(request.readByteArray()) shouldBe "server"
      val serverKey = request.readByteArray()
      KeyExchangeKeys.publicKey(serverKey) // an X25519 key
      request.readBoolean() shouldBe false // do not authenticate with Mojang
      request.readableBytes() shouldBe 0

      // Encryption Response: the client's key and its signature (32 bytes, no length)
      val client = KeyExchangeClient("Steve", 778)
      val (clientKey, signature) = client.answer(serverKey, "server", salt)
      channel.writeInbound(
        Unpooled.wrappedBuffer(
          frame {
            writeVarInt(this, 0x01)
            writeVarInt(this, clientKey.size)
            write(clientKey)
            write(signature)
          }
        )
      )

      // Apply Options (encryption), unencrypted; the cipher waits for the client
      outbound(channel) shouldBe byteArrayOf(2, 0x06, 0x01)
      exchange.result.isDone shouldBe false
      pipeline.get("cipher-decoder") shouldBe null

      // Options Applied, the client's last unencrypted packet
      channel.writeInbound(Unpooled.wrappedBuffer(frame { writeVarInt(this, 0x05) }))

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      pipeline.get("cipher-decoder").shouldNotBeNull()
      pipeline.get("cipher-encoder").shouldNotBeNull()
      pipeline.get(OfflineEncryptionExchange.HANDLER_NAME) shouldBe null
      received.size shouldBe 0

      // what Velocity sends next (Set Compression 256), as the client decrypts it
      val setCompression =
        type("com.velocitypowered.proxy.protocol.packet.SetCompressionPacket")
          .getConstructor(Int::class.javaPrimitiveType)
          .newInstance(256)
      channel.writeAndFlush(setCompression)
      client.decrypt(outbound(channel)) shouldBe byteArrayOf(3, 0x03, 0x80.toByte(), 0x02)

      // what the client sends at the end of the login (Login Acknowledged), encrypted
      channel.writeInbound(
        Unpooled.wrappedBuffer(client.encrypt(frame { writeVarInt(this, 0x03) }))
      )
      received.single().javaClass.simpleName shouldBe "LoginAcknowledgedPacket"
    }

    test("a 26.4 client that signs for another name is refused before Apply Options").config(
      enabled = jarHas264
    ) {
      val internals =
        ReflectiveVelocityLoginInternals.find(velocity)
          .shouldBeInstanceOf<VelocityInternalsLookup.Found>()
          .internals
      val keyExchange =
        ReflectiveVelocityKeyExchangeInternals.find(velocity)
          .shouldBeInstanceOf<KeyExchangeLookup.Found>()
          .internals
      val (channel, connection) = loginConnection("START", minecraft264)
      val exchange =
        OfflineKeyExchange(
          internals,
          keyExchange,
          connection,
          channel,
          "Steve",
          778,
          SecureRandom(),
        )
      exchange.start()
      val request = Unpooled.wrappedBuffer(outbound(channel))
      request.readVarInt()
      request.readVarInt()
      val salt = request.readLong()
      request.readByteArray()
      val serverKey = request.readByteArray()

      val (clientKey, signature) = KeyExchangeClient("Alex", 778).answer(serverKey, "server", salt)
      channel.writeInbound(
        Unpooled.wrappedBuffer(
          frame {
            writeVarInt(this, 0x01)
            writeVarInt(this, clientKey.size)
            write(clientKey)
            write(signature)
          }
        )
      )

      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("wrong key exchange signature")
      outbound(channel).size shouldBe 0
      channel.pipeline().get("cipher-decoder") shouldBe null
    }

    test("a connection whose Login Success Velocity sent already is not asked").config(
      enabled = jar != null
    ) {
      val internals =
        ReflectiveVelocityLoginInternals.find(velocity)
          .shouldBeInstanceOf<VelocityInternalsLookup.Found>()
          .internals
      val (channel, connection) = loginConnection("SUCCESS_SENT")
      val keyPair =
        KeyPairGenerator.getInstance("RSA")
          .apply { initialize(RotatingKeyPair.RSA_KEY_BITS) }
          .generateKeyPair()

      val exchange =
        OfflineEncryptionExchange(internals, connection, channel, keyPair, SecureRandom())
      exchange.start()

      exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.NotSent>()
      outbound(channel).size shouldBe 0
      internals.isBeforeLoginSuccess(loginConnection("START").second) shouldBe true
    }
  })

/** An instance of [type] made without running a constructor (test setup only). */
private fun unsafeAllocate(type: Class<*>): Any {
  val unsafe = Class.forName("sun.misc.Unsafe")
  val instance = unsafe.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
  return unsafe.getMethod("allocateInstance", Class::class.java).invoke(instance, type)
}
