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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec
import java.util.concurrent.TimeUnit
import pl.spcode.navauth.velocity.infra.offlineencryption.ExchangeResult
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionExchange
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineKeyExchange
import unit.offlineencryption.fake.FakeConnection
import unit.offlineencryption.fake.FakeKeyExchangeInternals
import unit.offlineencryption.fake.FakeLoginInternals
import unit.offlineencryption.fake.KeyExchangeClient
import unit.offlineencryption.fake.KeyExchangeKeys
import unit.offlineencryption.fake.ReceivedKeyResponse
import unit.offlineencryption.fake.ReceivedOptionsApplied
import unit.offlineencryption.fake.SentApplyEncryption
import unit.offlineencryption.fake.SentKeyRequest

/**
 * The Minecraft 26.4 exchange on a Netty channel, with real X25519, HKDF and AES: a client that
 * answers like a vanilla 26.4 client ends up encrypting and decrypting exactly as the proxy does.
 */
class OfflineKeyExchangeTests :
  FunSpec({
    lateinit var internals: FakeLoginInternals
    lateinit var keyExchange: FakeKeyExchangeInternals
    lateinit var channel: EmbeddedChannel
    lateinit var connection: FakeConnection

    fun started(username: String = "Steve", protocol: Int = 778) =
      OfflineKeyExchange(
          internals,
          keyExchange,
          connection,
          channel,
          username,
          protocol,
          SecureRandom(),
        )
        .also { it.start() }

    fun sentRequest(): SentKeyRequest = channel.readOutbound<SentKeyRequest>().shouldNotBeNull()

    fun respond(
      request: SentKeyRequest,
      client: KeyExchangeClient,
      authenticate: Boolean = false,
    ) {
      val (publicKey, signature) =
        client.answer(request.publicKey, request.serverId, request.salt, authenticate)
      channel.writeInbound(ReceivedKeyResponse(publicKey, signature))
    }

    fun bytes(buffer: ByteBuf): ByteArray =
      ByteArray(buffer.readableBytes()).also {
        buffer.readBytes(it)
        buffer.release()
      }

    fun handlerInPipeline() = channel.pipeline().get(OfflineEncryptionExchange.HANDLER_NAME) != null

    beforeTest {
      internals = FakeLoginInternals()
      keyExchange = FakeKeyExchangeInternals()
      channel = EmbeddedChannel()
      connection = FakeConnection(channel)
    }

    test("the request: server id 'server', a new X25519 key, do not authenticate") {
      started()

      val request = sentRequest()
      request.serverId shouldBe "server"
      request.authenticate shouldBe false
      KeyExchangeKeys.publicKey(request.publicKey).shouldNotBeNull()
      channel.pipeline().names().indexOf(OfflineEncryptionExchange.HANDLER_NAME) shouldBe
        channel.pipeline().names().indexOf(FakeLoginInternals.HANDLER) - 1
    }

    test("each exchange uses a new key and a new salt") {
      started()
      val first = sentRequest()
      channel = EmbeddedChannel()
      connection = FakeConnection(channel)
      started()
      val second = sentRequest()

      (second.publicKey contentEquals first.publicKey) shouldBe false
      (second.salt == first.salt) shouldBe false
    }

    test("a correct answer: Apply Options, then the cipher on Options Applied; both sides agree") {
      val exchange = started()
      val client = KeyExchangeClient()

      respond(sentRequest(), client)

      // only Apply Options is written, and the cipher waits for the client's confirmation
      channel.readOutbound<Any>() shouldBe SentApplyEncryption
      channel.readOutbound<Any>().shouldBeNull()
      exchange.result.isDone shouldBe false
      keyExchange.enabled.shouldBeEmpty()

      channel.writeInbound(ReceivedOptionsApplied)

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      keyExchange.enabled.single().signature shouldBe client.keys.signature
      handlerInPipeline() shouldBe false
      connection.received.shouldBeEmpty()

      val fromProxy = "Set Compression".toByteArray()
      channel.writeAndFlush(Unpooled.wrappedBuffer(fromProxy))
      val onTheWire = bytes(channel.readOutbound<ByteBuf>().shouldNotBeNull())
      (onTheWire contentEquals fromProxy) shouldBe false
      client.decrypt(onTheWire) shouldBe fromProxy

      val fromClient = "Login Acknowledged".toByteArray()
      channel.writeInbound(Unpooled.wrappedBuffer(client.encrypt(fromClient)))
      bytes(connection.received.single() as ByteBuf) shouldBe fromClient
    }

    data class WrongAnswer(
      val name: String,
      val client: KeyExchangeClient,
      val authenticate: Boolean,
    )
    listOf(
        WrongAnswer("another name", KeyExchangeClient(username = "steve"), false),
        WrongAnswer("another protocol", KeyExchangeClient(protocol = 777), false),
        WrongAnswer("authenticate = true", KeyExchangeClient(), true),
      )
      .forEach { case ->
        test("a signature made with ${case.name} fails; nothing written, no cipher") {
          val exchange = started()

          respond(sentRequest(), case.client, case.authenticate)

          exchange.result.getNow(null) shouldBe
            ExchangeResult.Failed("wrong key exchange signature")
          channel.readOutbound<Any>().shouldBeNull()
          keyExchange.enabled.shouldBeEmpty()
          handlerInPipeline() shouldBe false
        }
      }

    test("a wrong signature fails") {
      val exchange = started()
      val request = sentRequest()
      val (publicKey, signature) =
        KeyExchangeClient().answer(request.publicKey, request.serverId, request.salt)
      signature[0] = (signature[0] + 1).toByte()

      channel.writeInbound(ReceivedKeyResponse(publicKey, signature))

      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("wrong key exchange signature")
      keyExchange.enabled.shouldBeEmpty()
    }

    val x448 =
      KeyPairGenerator.getInstance("XDH")
        .apply { initialize(NamedParameterSpec.X448) }
        .generateKeyPair()
        .public
        .encoded
    listOf("an X448 key" to x448, "garbage" to byteArrayOf(1, 2, 3), "no key" to ByteArray(0))
      .forEach { (name, key) ->
        test("$name as the client's key fails") {
          val exchange = started()
          sentRequest()

          channel.writeInbound(ReceivedKeyResponse(key, ByteArray(32)))

          exchange.result.getNow(null) shouldBe
            ExchangeResult.Failed("the client's key is not valid")
          channel.readOutbound<Any>().shouldBeNull()
          keyExchange.enabled.shouldBeEmpty()
        }
      }

    test("Options Applied before Apply Options fails") {
      val exchange = started()
      sentRequest()

      channel.writeInbound(ReceivedOptionsApplied)

      exchange.result.getNow(null) shouldBe
        ExchangeResult.Failed("Options Applied before Apply Options")
      keyExchange.enabled.shouldBeEmpty()
    }

    test("a second Encryption Response fails") {
      val exchange = started()
      val request = sentRequest()
      respond(request, KeyExchangeClient())

      respond(request, KeyExchangeClient())

      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("a second Encryption Response")
      keyExchange.enabled.shouldBeEmpty()
      handlerInPipeline() shouldBe false
    }

    test("other login packets pass on to Velocity in order, during and after the exchange") {
      val exchange = started()
      val request = sentRequest()

      channel.writeInbound("login plugin response")
      respond(request, KeyExchangeClient())
      channel.writeInbound("cookie response")
      channel.writeInbound(ReceivedOptionsApplied)
      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      channel.writeInbound(ReceivedOptionsApplied)

      connection.received shouldBe
        listOf("login plugin response", "cookie response", ReceivedOptionsApplied)
    }

    listOf("before the answer" to false, "after Apply Options" to true).forEach { (step, answered)
      ->
      test("no Options Applied within the time limit ($step) fails; a late one is not used") {
        channel.freezeTime()
        val exchange = started()
        val request = sentRequest()
        if (answered) respond(request, KeyExchangeClient())

        channel.advanceTimeBy(OfflineEncryptionExchange.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
        channel.runScheduledPendingTasks()

        exchange.result.getNow(null) shouldBe ExchangeResult.Failed("no answer within 10 s")
        handlerInPipeline() shouldBe false
        channel.writeInbound(ReceivedOptionsApplied)
        keyExchange.enabled.shouldBeEmpty()
      }

      test("the client leaving $step ends the exchange, and the timeout with it") {
        channel.freezeTime()
        val exchange = started()
        val request = sentRequest()
        if (answered) respond(request, KeyExchangeClient())

        channel.close()

        exchange.result.getNow(null) shouldBe ExchangeResult.Closed
        channel.runScheduledPendingTasks() shouldBe -1L
        keyExchange.enabled.shouldBeEmpty()
      }
    }

    test("an error before sending: nothing written, the player continues unencrypted") {
      keyExchange.failOnRequest = IllegalStateException("packet class changed")

      val exchange = started()

      exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.NotSent>()
      channel.readOutbound<Any>().shouldBeNull()
      handlerInPipeline() shouldBe false
    }

    test("Apply Options that cannot be written fails the exchange") {
      val exchange = started()
      val request = sentRequest()
      channel
        .pipeline()
        .addFirst(
          object : ChannelOutboundHandlerAdapter() {
            override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
              promise.setFailure(IllegalStateException("cannot encode"))
            }
          }
        )

      respond(request, KeyExchangeClient())

      exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.Failed>().reason shouldBe
        "Apply Options could not be sent"
      keyExchange.enabled.shouldBeEmpty()
    }

    test("an error while switching the cipher on fails the exchange") {
      keyExchange.failOnEnable = IllegalStateException("cipher factory changed")
      val exchange = started()
      respond(sentRequest(), KeyExchangeClient())

      channel.writeInbound(ReceivedOptionsApplied)

      val result = exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.Failed>()
      result.reason shouldBe "the cipher could not be switched on"
      result.cause.shouldBeInstanceOf<IllegalStateException>()
      handlerInPipeline() shouldBe false
    }

    test("a connection Velocity encrypts already is not asked") {
      channel.pipeline().addFirst("cipher-decoder", ChannelOutboundHandlerAdapter())

      val exchange = started()

      exchange.result.getNow(null) shouldBe
        ExchangeResult.NotSent("the connection is encrypted already")
      channel.readOutbound<Any>().shouldBeNull()
    }
  })
