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
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.TimeUnit
import pl.spcode.navauth.velocity.infra.offlineencryption.ExchangeResult
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionExchange
import pl.spcode.navauth.velocity.infra.offlineencryption.RotatingKeyPair
import unit.offlineencryption.fake.FakeConnection
import unit.offlineencryption.fake.FakeLoginInternals
import unit.offlineencryption.fake.ReceivedResponse
import unit.offlineencryption.fake.SentRequest
import unit.offlineencryption.fake.TestClient

/**
 * The exchange on a Netty channel, with real RSA and AES: a client that answers like a vanilla
 * 1.20.5+ client ends up encrypting and decrypting exactly as the proxy does.
 */
class OfflineEncryptionExchangeTests :
  FunSpec({
    val keyPair: KeyPair =
      KeyPairGenerator.getInstance("RSA")
        .apply { initialize(RotatingKeyPair.RSA_KEY_BITS) }
        .generateKeyPair()

    lateinit var internals: FakeLoginInternals
    lateinit var channel: EmbeddedChannel
    lateinit var connection: FakeConnection

    fun exchange() =
      OfflineEncryptionExchange(internals, connection, channel, keyPair, SecureRandom())

    fun started() = exchange().also { it.start() }

    fun sentRequest(): SentRequest = channel.readOutbound<SentRequest>().shouldNotBeNull()

    fun bytes(buffer: ByteBuf): ByteArray =
      ByteArray(buffer.readableBytes()).also {
        buffer.readBytes(it)
        buffer.release()
      }

    fun respond(
      request: SentRequest,
      client: TestClient,
      secret: ByteArray = client.secret,
      verifyToken: ByteArray = request.verifyToken,
    ) {
      val (encryptedSecret, encryptedToken) = client.answer(request.publicKey, verifyToken, secret)
      channel.writeInbound(ReceivedResponse(encryptedSecret, encryptedToken))
    }

    fun handlerInPipeline() = channel.pipeline().get(OfflineEncryptionExchange.HANDLER_NAME) != null

    beforeTest {
      internals = FakeLoginInternals()
      channel = EmbeddedChannel()
      connection = FakeConnection(channel)
    }

    test("the request tells the client not to authenticate and carries a 1024-bit RSA key") {
      started()

      val request = sentRequest()
      request.authenticate shouldBe false
      request.verifyToken.size shouldBe OfflineEncryptionExchange.VERIFY_TOKEN_LENGTH
      (TestClient.publicKey(request.publicKey) as RSAPublicKey).modulus.bitLength() shouldBe 1024
      channel.pipeline().names().indexOf(OfflineEncryptionExchange.HANDLER_NAME) shouldBe
        channel.pipeline().names().indexOf(FakeLoginInternals.HANDLER) - 1
    }

    test("a correct answer switches the cipher on and both sides agree in both directions") {
      val exchange = started()
      val client = TestClient()

      respond(sentRequest(), client)

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      internals.enabledSecrets.single() shouldBe client.secret
      handlerInPipeline() shouldBe false
      connection.received.shouldBeEmpty()

      val fromProxy = "Login Success".toByteArray()
      channel.writeAndFlush(Unpooled.wrappedBuffer(fromProxy))
      val onTheWire = bytes(channel.readOutbound<ByteBuf>().shouldNotBeNull())
      (onTheWire contentEquals fromProxy) shouldBe false
      client.decrypt(onTheWire) shouldBe fromProxy

      val fromClient = "Login Acknowledged".toByteArray()
      channel.writeInbound(Unpooled.wrappedBuffer(client.encrypt(fromClient)))
      bytes(connection.received.single() as ByteBuf) shouldBe fromClient
    }

    test("each exchange uses a new verify token") {
      started()
      val first = sentRequest()
      channel = EmbeddedChannel()
      connection = FakeConnection(channel)
      started()

      (sentRequest().verifyToken contentEquals first.verifyToken) shouldBe false
    }

    test("a wrong verify token fails without switching the cipher on") {
      val exchange = started()
      val request = sentRequest()

      respond(
        request,
        TestClient(),
        verifyToken = request.verifyToken.map { (it + 1).toByte() }.toByteArray(),
      )

      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("wrong verify token")
      internals.enabledSecrets.shouldBeEmpty()
      handlerInPipeline() shouldBe false
    }

    listOf(15, 17, 32).forEach { size ->
      test("a shared secret of $size bytes fails") {
        val exchange = started()

        respond(sentRequest(), TestClient(), secret = ByteArray(size) { 7 })

        exchange.result.getNow(null) shouldBe ExchangeResult.Failed("shared secret of $size bytes")
        internals.enabledSecrets.shouldBeEmpty()
      }
    }

    test("an answer that is not encrypted with the request's key fails") {
      val exchange = started()
      sentRequest()

      channel.writeInbound(ReceivedResponse(ByteArray(128) { 1 }, ByteArray(128) { 2 }))

      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("the answer cannot be decrypted")
      internals.enabledSecrets.shouldBeEmpty()
    }

    test("other login packets pass on to Velocity in order, before and after the answer") {
      val exchange = started()
      val request = sentRequest()

      channel.writeInbound("login plugin response")
      respond(request, TestClient())
      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      channel.writeInbound("cookie response")

      // after the switch the fake cipher only touches bytes; other objects pass as they are
      connection.received shouldBe listOf("login plugin response", "cookie response")
    }

    test("a second answer after the exchange goes to Velocity, not to NavAuth") {
      val exchange = started()
      val request = sentRequest()
      val client = TestClient()
      respond(request, client)

      val second = ReceivedResponse(ByteArray(1), ByteArray(1))
      channel.writeInbound(second)

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      internals.enabledSecrets.size shouldBe 1
      connection.received shouldBe listOf(second)
    }

    test("no answer within the time limit fails; a late answer is not used") {
      channel.freezeTime()
      val exchange = started()
      val request = sentRequest()

      channel.advanceTimeBy(OfflineEncryptionExchange.TIMEOUT.toMillis() - 1, TimeUnit.MILLISECONDS)
      channel.runScheduledPendingTasks()
      exchange.result.isDone shouldBe false

      channel.advanceTimeBy(1, TimeUnit.MILLISECONDS)
      channel.runScheduledPendingTasks()
      exchange.result.getNow(null) shouldBe ExchangeResult.Failed("no answer within 10 s")
      handlerInPipeline() shouldBe false

      respond(request, TestClient())
      internals.enabledSecrets.shouldBeEmpty()
    }

    test("the client leaving during the exchange ends it, and the timeout with it") {
      channel.freezeTime()
      val exchange = started()
      sentRequest()

      channel.close()

      exchange.result.getNow(null) shouldBe ExchangeResult.Closed
      channel.advanceTimeBy(1, TimeUnit.MINUTES)
      channel.runScheduledPendingTasks()
      exchange.result.getNow(null) shouldBe ExchangeResult.Closed
    }

    test("the handler removed by something else after the request: the exchange fails") {
      channel.freezeTime()
      val exchange = started()
      sentRequest()

      channel.pipeline().remove(OfflineEncryptionExchange.HANDLER_NAME)

      exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.Failed>().reason shouldBe
        "the exchange's handler was removed"
      channel.runScheduledPendingTasks() shouldBe -1L
    }

    test("a finished exchange leaves no scheduled task behind") {
      channel.freezeTime()
      val exchange = started()

      respond(sentRequest(), TestClient())

      exchange.result.getNow(null) shouldBe ExchangeResult.Encrypted
      channel.runScheduledPendingTasks() shouldBe -1L
    }

    test("a closed connection is not asked") {
      channel.close()

      val exchange = started()

      exchange.result.getNow(null) shouldBe ExchangeResult.Closed
      channel.readOutbound<Any>().shouldBeNull()
    }

    data class Guard(val name: String, val setUp: () -> Unit, val reason: String)
    listOf(
        Guard(
          "not in the login state",
          { connection.loginState = false },
          "the connection is not in the login state",
        ),
        Guard(
          "whose Login Success was sent",
          { connection.beforeLoginSuccess = false },
          "Velocity's login is past its start (Login Success may be sent already)",
        ),
        Guard(
          "already encrypted",
          { channel.pipeline().addFirst("cipher-decoder", ChannelInboundHandlerAdapter()) },
          "the connection is encrypted already",
        ),
        Guard(
          "compression on",
          { channel.pipeline().addFirst("compression-decoder", ChannelInboundHandlerAdapter()) },
          "compression is on already (Velocity's login order changed)",
        ),
        Guard(
          "no Velocity handler",
          { channel.pipeline().remove(FakeLoginInternals.HANDLER) },
          "Velocity's packet handler is missing",
        ),
        Guard(
          "exchange running",
          {
            channel
              .pipeline()
              .addFirst(OfflineEncryptionExchange.HANDLER_NAME, ChannelInboundHandlerAdapter())
          },
          "an exchange runs already",
        ),
      )
      .forEach { guard ->
        test("a connection ${guard.name} is not asked; nothing is written") {
          guard.setUp()

          val exchange = started()

          exchange.result.getNow(null) shouldBe ExchangeResult.NotSent(guard.reason)
          channel.readOutbound<Any>().shouldBeNull()
          channel.pipeline().get(OfflineEncryptionExchange.HANDLER_NAME).let {
            if (guard.name != "exchange running") it.shouldBeNull()
          }
        }
      }

    test("an error before sending: nothing written, the player continues unencrypted") {
      internals.failOnRequest = IllegalStateException("packet class changed")

      val exchange = started()

      val result = exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.NotSent>()
      result.cause.shouldBeInstanceOf<IllegalStateException>()
      channel.readOutbound<Any>().shouldBeNull()
      handlerInPipeline() shouldBe false
    }

    test(
      "a request Velocity's encoder refuses: nothing reached the client, it continues unencrypted"
    ) {
      channel.freezeTime()
      channel
        .pipeline()
        .addFirst(
          object : ChannelOutboundHandlerAdapter() {
            override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
              promise.setFailure(IllegalStateException("cannot encode"))
            }
          }
        )

      val exchange = started()

      val result = exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.NotSent>()
      result.reason shouldBe "the request could not be encoded"
      handlerInPipeline() shouldBe false
      channel.runScheduledPendingTasks() shouldBe -1L
    }

    test("an error while switching the cipher on fails the exchange") {
      internals.failOnEnable = IllegalStateException("cipher factory changed")
      val exchange = started()

      respond(sentRequest(), TestClient())

      val result = exchange.result.getNow(null).shouldBeInstanceOf<ExchangeResult.Failed>()
      result.reason shouldBe "the cipher could not be switched on"
      result.cause.shouldBeInstanceOf<IllegalStateException>()
      handlerInPipeline() shouldBe false
    }
  })
