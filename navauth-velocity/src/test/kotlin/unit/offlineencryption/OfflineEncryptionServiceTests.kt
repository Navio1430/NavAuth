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

import com.eternalcode.multification.notice.Notice
import com.google.inject.Guice
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.event.PostOrder
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.permission.PermissionsSetupEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.permission.PermissionProvider
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.server.RegisteredServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.UUID
import kotlin.reflect.full.findAnnotation
import pl.spcode.navauth.common.application.auth.handshake.AuthHandshakeSessionService
import pl.spcode.navauth.common.application.auth.username.PostUsernameResolutionState
import pl.spcode.navauth.common.application.auth.username.UsernameResResult
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.domain.auth.handshake.EncryptionType
import pl.spcode.navauth.common.module.YamlConfigModule
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionService
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersionProbe
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionRuntime
import pl.spcode.navauth.velocity.infra.offlineencryption.RotatingKeyPair
import pl.spcode.navauth.velocity.listener.velocity.OfflineEncryptionListeners
import pl.spcode.navauth.velocity.multification.BlankNotices
import pl.spcode.navauth.velocity.multification.VelocityMultification
import unit.offlineencryption.fake.FakeConnection
import unit.offlineencryption.fake.FakeKeyExchangeInternals
import unit.offlineencryption.fake.FakeLoginInternals
import unit.offlineencryption.fake.KeyExchangeClient
import unit.offlineencryption.fake.MutableClock
import unit.offlineencryption.fake.ReceivedKeyResponse
import unit.offlineencryption.fake.ReceivedOptionsApplied
import unit.offlineencryption.fake.ReceivedResponse
import unit.offlineencryption.fake.SentApplyEncryption
import unit.offlineencryption.fake.SentKeyRequest
import unit.offlineencryption.fake.SentRequest
import unit.offlineencryption.fake.TestClient

/**
 * Which players are encrypted at PermissionsSetup, what happens to them when it fails, and the
 * notice every player gets on join.
 */
class OfflineEncryptionServiceTests :
  FunSpec({
    val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
    val address = InetSocketAddress(InetAddress.getByName("192.0.2.7"), 50000)

    lateinit var internals: FakeLoginInternals
    lateinit var keyExchange: FakeKeyExchangeInternals
    lateinit var handshakes: AuthHandshakeSessionService
    lateinit var messages: MessagesConfig
    var probe = ClientVersionProbe.NO_TRANSLATION

    fun runtime(
      enabled: Boolean = true,
      available: Boolean = true,
      keys: RotatingKeyPair = RotatingKeyPair { keyPair },
      keyExchangeAvailable: Boolean = true,
    ) =
      OfflineEncryptionRuntime(
        enabled,
        if (available) internals else null,
        if (available) keys else null,
        { channel, protocol -> probe.clientVersion(channel, protocol) },
        keyExchange = if (available && keyExchangeAvailable) keyExchange else null,
      )

    fun service(runtime: OfflineEncryptionRuntime = runtime()) =
      OfflineEncryptionService(runtime, handshakes, messages)

    fun player(
      name: String = "Steve",
      onlineMode: Boolean = false,
      protocol: ProtocolVersion = ProtocolVersion.MINECRAFT_1_21_4,
      handshake: EncryptionType? = EncryptionType.NONE,
      connected: Boolean = true,
      /** A protocol number the compile-time Velocity API may not know (26.4). */
      protocolNumber: Int? = null,
    ): Player {
      val player = mockk<Player>(relaxed = true)
      every { player.username } returns name
      every { player.uniqueId } returns UUID.randomUUID()
      every { player.remoteAddress } returns address
      if (protocolNumber != null) {
        val version = mockk<ProtocolVersion>()
        every { version.protocol } returns protocolNumber
        every { player.protocolVersion } returns version
      } else {
        every { player.protocolVersion } returns protocol
      }
      every { player.isOnlineMode } returns onlineMode
      every { player.isActive } returns true
      if (handshake != null) {
        handshakes.createSession(
          VelocityUniqueSessionId(name, address),
          null,
          name,
          UsernameResResult.Success(handshake, PostUsernameResolutionState.NO_CHANGE),
        )
      }
      if (connected) internals.connections[player] = FakeConnection(EmbeddedChannel())
      return player
    }

    fun channelOf(player: Player): EmbeddedChannel = internals.connections.getValue(player).channel

    /** Runs what the service queued on the player's event loop and returns the request sent. */
    fun requestTo(player: Player): SentRequest {
      val channel = channelOf(player)
      channel.runPendingTasks()
      return channel.readOutbound<SentRequest>().shouldNotBeNull()
    }

    fun answer(player: Player, request: SentRequest, verifyToken: ByteArray = request.verifyToken) {
      val (secret, token) = TestClient().answer(request.publicKey, verifyToken)
      channelOf(player).writeInbound(ReceivedResponse(secret, token))
    }

    beforeTest {
      internals = FakeLoginInternals()
      keyExchange = FakeKeyExchangeInternals()
      handshakes = AuthHandshakeSessionService()
      messages = MessagesConfig()
      probe = ClientVersionProbe.NO_TRANSLATION
    }

    context("encryption at PermissionsSetup") {
      test("a cracked 1.21.4 player is encrypted and the login goes on") {
        val player = player()

        val done = service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        done.isDone shouldBe false
        answer(player, requestTo(player))

        done.isDone shouldBe true
        internals.enabledSecrets.size shouldBe 1
        verify(exactly = 0) { player.disconnect(any()) }
      }

      test("a cracked 26.4 player is encrypted with the key exchange and the login goes on") {
        val player = player(protocolNumber = 778)
        val done = service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        val channel = channelOf(player)
        channel.runPendingTasks()
        val request = channel.readOutbound<SentKeyRequest>().shouldNotBeNull()

        // the keys are made with the Login Start name and the client's protocol
        val (publicKey, signature) =
          KeyExchangeClient("Steve", 778).answer(request.publicKey, request.serverId, request.salt)
        channel.writeInbound(ReceivedKeyResponse(publicKey, signature))
        channel.readOutbound<Any>() shouldBe SentApplyEncryption
        done.isDone shouldBe false
        channel.writeInbound(ReceivedOptionsApplied)

        done.isDone shouldBe true
        keyExchange.enabled.size shouldBe 1
        internals.enabledSecrets.size shouldBe 0
        verify(exactly = 0) { player.disconnect(any()) }
      }

      test("a failed 26.4 exchange disconnects the player") {
        val player = player(protocolNumber = 778)
        service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        val channel = channelOf(player)
        channel.runPendingTasks()
        val request = channel.readOutbound<SentKeyRequest>().shouldNotBeNull()

        val (publicKey, signature) =
          KeyExchangeClient("Alex", 778).answer(request.publicKey, request.serverId, request.salt)
        channel.writeInbound(ReceivedKeyResponse(publicKey, signature))

        verify(exactly = 1) {
          player.disconnect(messages.offlineEncryptionFailedKickMessage.toComponent())
        }
        keyExchange.enabled.size shouldBe 0
      }

      test("a 26.4 player is not asked when Velocity has no 26.4 key exchange; 26.3 still is") {
        val service = service(runtime(keyExchangeAvailable = false))
        val newer = player(name = "Alex", protocolNumber = 778)
        service.encryptBeforeLoginCompletes(newer).shouldBeNull()
        channelOf(newer).runPendingTasks()
        channelOf(newer).readOutbound<Any>().shouldBeNull()

        val older = player(name = "Bea", protocolNumber = 777)
        service.encryptBeforeLoginCompletes(older).shouldNotBeNull()
        requestTo(older).authenticate shouldBe false
      }

      test("a 26.3 player gets the RSA exchange while the key exchange is available") {
        val player = player(protocolNumber = 777)
        service().encryptBeforeLoginCompletes(player).shouldNotBeNull()

        answer(player, requestTo(player))

        internals.enabledSecrets.size shouldBe 1
        keyExchange.enabled.size shouldBe 0
      }

      test("a new key every hour; an exchange in flight keeps the key it started with") {
        val clock = MutableClock()
        val service = service(runtime(keys = RotatingKeyPair.rsa(SecureRandom(), clock)))
        val first = player(name = "Alex")
        val firstDone = service.encryptBeforeLoginCompletes(first).shouldNotBeNull()
        val firstRequest = requestTo(first)
        val sameHour = player(name = "Bea")
        service.encryptBeforeLoginCompletes(sameHour).shouldNotBeNull()

        clock.advance(RotatingKeyPair.LIFETIME)
        val nextHour = player(name = "Cid")
        service.encryptBeforeLoginCompletes(nextHour).shouldNotBeNull()

        requestTo(sameHour).publicKey shouldBe firstRequest.publicKey
        requestTo(nextHour).publicKey shouldNotBe firstRequest.publicKey
        answer(first, firstRequest)
        firstDone.isDone shouldBe true
        internals.enabledSecrets.size shouldBe 1
        verify(exactly = 0) { first.disconnect(any()) }
      }

      test(
        "a failed exchange disconnects the player; the login waits until the connection closed"
      ) {
        val player = player()
        val done = service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        val request = requestTo(player)

        answer(player, request, verifyToken = ByteArray(4))

        verify(exactly = 1) {
          player.disconnect(messages.offlineEncryptionFailedKickMessage.toComponent())
        }
        internals.enabledSecrets.size shouldBe 0
        done.isDone shouldBe false
        channelOf(player).close()
        done.isDone shouldBe true
      }

      test("a player who is no longer active is closed directly") {
        val player = player()
        every { player.isActive } returns false
        val done = service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        val request = requestTo(player)

        answer(player, request, verifyToken = ByteArray(4))

        channelOf(player).isOpen shouldBe false
        done.isDone shouldBe true
      }

      test("an exchange that did not start lets the player continue unencrypted") {
        val player = player()
        internals.connections.getValue(player).loginState = false

        val done = service().encryptBeforeLoginCompletes(player).shouldNotBeNull()
        channelOf(player).runPendingTasks()

        done.isDone shouldBe true
        channelOf(player).readOutbound<Any>().shouldBeNull()
        verify(exactly = 0) { player.disconnect(any()) }
      }

      data class Skipped(val name: String, val player: () -> Player)
      listOf(
          Skipped("premium (online mode)") { player(onlineMode = true) },
          Skipped("premium handshake reached offline") {
            player(handshake = EncryptionType.ENFORCE_PREMIUM)
          },
          Skipped("without a handshake session") { player(handshake = null) },
          Skipped("on 1.20.4 (older than 1.20.5)") {
            player(protocol = ProtocolVersion.MINECRAFT_1_20_3)
          },
          Skipped("not Velocity's player object") { player(connected = false) },
          Skipped("whose version another plugin translates") {
            probe = ClientVersionProbe { _, _ -> ClientVersion.Translated(778, 774) }
            player()
          },
          Skipped("whose version check fails") {
            probe = ClientVersionProbe { _, _ -> error("plugin API changed") }
            player()
          },
        )
        .forEach { case ->
          test("a player ${case.name} is not asked") {
            val player = case.player()

            service().encryptBeforeLoginCompletes(player).shouldBeNull()

            internals.connections[player]?.channel?.let {
              it.runPendingTasks()
              it.readOutbound<Any>().shouldBeNull()
            }
          }
        }

      test("nothing happens while the feature is off or Velocity lacks what it needs") {
        val player = player()

        service(runtime(enabled = false, available = false))
          .encryptBeforeLoginCompletes(player)
          .shouldBeNull()
        service(runtime(enabled = true, available = false))
          .encryptBeforeLoginCompletes(player)
          .shouldBeNull()
      }
    }

    context("join notice") {
      test("a cracked player whose connection has the cipher gets the encrypted notice") {
        val player = player()
        channelOf(player).pipeline().addFirst("cipher-decoder", ChannelInboundHandlerAdapter())

        service().joinNotice(player) shouldBe messages.multification.connectionEncryptedInfo
      }

      test("a cracked player without the cipher gets the not encrypted notice") {
        service().joinNotice(player()) shouldBe messages.multification.connectionNotEncryptedInfo
      }

      test("a premium player gets the encrypted notice, also when Velocity lacks the internals") {
        val premium = player(onlineMode = true, connected = false)

        service().joinNotice(premium) shouldBe messages.multification.connectionEncryptedInfo
        service(runtime(available = false)).joinNotice(premium) shouldBe
          messages.multification.connectionEncryptedInfo
        service(runtime(available = false)).joinNotice(player(name = "Alex")) shouldBe
          messages.multification.connectionNotEncryptedInfo
      }

      test("no notice while the feature is off") {
        service(runtime(enabled = false, available = false)).joinNotice(player()).shouldBeNull()
      }

      test("an empty notice is not sent; a sound alone is") {
        listOf(Notice.chat(""), Notice.chat("", "  "), Notice.empty(), Notice.title(" ")).forEach {
          messages.multification.connectionNotEncryptedInfo = it
          service().joinNotice(player()).shouldBeNull()
        }
        val sound = Notice.sound("minecraft:block.note_block.pling")
        messages.multification.connectionNotEncryptedInfo = sound
        service().joinNotice(player()) shouldBe sound
      }

      test("'', [] and {} in messages.yml are empty notices") {
        val file = Files.createTempFile("navauth-messages", ".yml").toFile().also { it.delete() }
        Guice.createInjector(YamlConfigModule(MessagesConfig::class, file))
        val text =
          file
            .readText()
            .replace(Regex("(?m)^  connectionEncryptedInfo:.*$"), "  connectionEncryptedInfo: ''")
            .replace(
              Regex("(?m)^  connectionNotEncryptedInfo:(.|\\R)*?(?=^  \\w)"),
              "  connectionNotEncryptedInfo: []\n",
            )
            .replace(Regex("(?m)^  premiumAuthSuccess:.*$"), "  premiumAuthSuccess: {}")
        file.writeText(text)

        val loaded =
          Guice.createInjector(YamlConfigModule(MessagesConfig::class, file))
            .getInstance(MessagesConfig::class.java)
            .multification

        BlankNotices.isBlank(loaded.connectionEncryptedInfo) shouldBe true
        BlankNotices.isBlank(loaded.connectionNotEncryptedInfo) shouldBe true
        BlankNotices.isBlank(loaded.premiumAuthSuccess) shouldBe true
        BlankNotices.isBlank(MessagesConfig().multification.connectionEncryptedInfo) shouldBe false
      }
    }

    context("listeners") {
      val sent = mutableListOf<Pair<CommandSource, Notice>>()
      fun listeners(service: OfflineEncryptionService): OfflineEncryptionListeners {
        val multification = mockk<VelocityMultification>()
        every { multification.send(any(), any()) } answers
          {
            sent += firstArg<CommandSource>() to secondArg<(MessagesConfig) -> Notice>()(messages)
          }
        return OfflineEncryptionListeners(service, multification)
      }
      beforeTest { sent.clear() }

      test("PermissionsSetup runs first and makes the login wait for the exchange") {
        OfflineEncryptionListeners::onPermissionsSetup.findAnnotation<Subscribe>()!!.order shouldBe
          PostOrder.FIRST
        val player = player()

        listeners(service())
          .onPermissionsSetup(PermissionsSetupEvent(player, mockk<PermissionProvider>()))
          .shouldNotBeNull()
      }

      test("PermissionsSetup of the console or of a skipped player has nothing to wait for") {
        val listeners = listeners(service())

        listeners
          .onPermissionsSetup(PermissionsSetupEvent(mockk<CommandSource>(), mockk()))
          .shouldBeNull()
        listeners
          .onPermissionsSetup(PermissionsSetupEvent(player(onlineMode = true), mockk()))
          .shouldBeNull()
      }

      test("an unexpected error at PermissionsSetup lets the player continue unencrypted") {
        val service = mockk<OfflineEncryptionService>()
        every { service.encryptBeforeLoginCompletes(any()) } throws IllegalStateException("bug")

        listeners(service)
          .onPermissionsSetup(PermissionsSetupEvent(player(), mockk()))
          .shouldBeNull()
      }

      test("the notice is sent once, on the first server of the join") {
        val listeners = listeners(service())
        val player = player()

        listeners.onServerPostConnect(ServerPostConnectEvent(player, null as RegisteredServer?))
        listeners.onServerPostConnect(ServerPostConnectEvent(player, mockk<RegisteredServer>()))

        sent shouldBe listOf(player to messages.multification.connectionNotEncryptedInfo)
      }

      test("no notice while the feature is off") {
        listeners(service(runtime(enabled = false, available = false)))
          .onServerPostConnect(ServerPostConnectEvent(player(), null as RegisteredServer?))

        sent shouldBe emptyList()
      }

      test("a changed text is used without a restart (/navauth reload)") {
        val listeners = listeners(service())
        val reloaded = Notice.chat("reloaded")
        messages.multification.connectionNotEncryptedInfo = reloaded

        listeners.onServerPostConnect(ServerPostConnectEvent(player(), null as RegisteredServer?))

        sent.single().second shouldBe reloaded
      }
    }
  })
