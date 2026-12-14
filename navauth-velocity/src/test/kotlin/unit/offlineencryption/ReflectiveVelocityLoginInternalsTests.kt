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
import com.velocitypowered.api.proxy.Player
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import io.netty.channel.embedded.EmbeddedChannel
import pl.spcode.navauth.velocity.infra.offlineencryption.KeyExchangeLookup
import pl.spcode.navauth.velocity.infra.offlineencryption.ReflectiveVelocityKeyExchangeInternals
import pl.spcode.navauth.velocity.infra.offlineencryption.ReflectiveVelocityLoginInternals
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityClassNames
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityInternalsLookup
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityLoginInternals
import unit.offlineencryption.fake.AuthSessionHandlerWithoutState
import unit.offlineencryption.fake.ConnectionWithoutEnableEncryption
import unit.offlineencryption.fake.FakeAuthSessionHandler
import unit.offlineencryption.fake.FakeConnectedPlayer
import unit.offlineencryption.fake.FakeConnections
import unit.offlineencryption.fake.FakeDirection
import unit.offlineencryption.fake.FakeEncryptionRequestPacket
import unit.offlineencryption.fake.FakeEncryptionResponsePacket
import unit.offlineencryption.fake.FakeLoginState
import unit.offlineencryption.fake.FakeMinecraftConnection
import unit.offlineencryption.fake.FakeState
import unit.offlineencryption.fake.PlayerOfConnectionWithoutEnableEncryption
import unit.offlineencryption.fake.RequestIgnoringAuthenticateField
import unit.offlineencryption.fake.RequestThrowingOnEncode
import unit.offlineencryption.fake.RequestWithIntAuthenticateField
import unit.offlineencryption.fake.RequestWithoutAuthenticateField
import unit.offlineencryption.fake.ResponseWithoutSecret

/**
 * The lookup of Velocity's internals: against classes shaped like Velocity's it finds and uses
 * every member; anything missing or changed makes it unavailable with the member named, and it
 * never throws (a Velocity update must never stop the proxy or the logins).
 */
class ReflectiveVelocityLoginInternalsTests :
  FunSpec({
    val fakeNames =
      VelocityClassNames(
        connectedPlayer = FakeConnectedPlayer::class.java.name,
        minecraftConnection = FakeMinecraftConnection::class.java.name,
        authSessionHandler = FakeAuthSessionHandler::class.java.name,
        connections = FakeConnections::class.java.name,
        encryptionRequest = FakeEncryptionRequestPacket::class.java.name,
        encryptionResponse = FakeEncryptionResponsePacket::class.java.name,
        packetDirection = FakeDirection::class.java.name,
      )

    fun find(names: VelocityClassNames = fakeNames) =
      ReflectiveVelocityLoginInternals.find(javaClass.classLoader, names)

    fun found(): VelocityLoginInternals =
      find().shouldBeInstanceOf<VelocityInternalsLookup.Found>().internals

    fun missing(names: VelocityClassNames): String =
      find(names).shouldBeInstanceOf<VelocityInternalsLookup.Missing>().member

    test("every member is found in classes shaped like Velocity's") {
      val internals = found()

      internals.handlerName shouldBe "handler"
      internals.cipherDecoderName shouldBe "cipher-decoder"
      internals.compressionDecoderName shouldBe "compression-decoder"
    }

    test("the connection, its channel and its state are read from Velocity's player") {
      val internals = found()
      val channel = EmbeddedChannel()
      val connection = FakeMinecraftConnection(channel, FakeState.LOGIN)
      val player = mockk<FakeConnectedPlayer>()
      every { player.getConnection() } returns connection

      internals.connectionOf(player) shouldBeSameInstanceAs connection
      internals.channelOf(connection) shouldBeSameInstanceAs channel
      internals.isInLoginState(connection) shouldBe true
      connection.currentState = FakeState.PLAY
      internals.isInLoginState(connection) shouldBe false
      internals.connectionOf(mockk<Player>()).shouldBeNull()
    }

    test("Login Success not sent yet: Velocity's login handler in its first state") {
      val internals = found()
      val connection = FakeMinecraftConnection(EmbeddedChannel(), FakeState.LOGIN)

      internals.isBeforeLoginSuccess(connection) shouldBe true
      connection.sessionHandler = FakeAuthSessionHandler(FakeLoginState.SUCCESS_SENT)
      internals.isBeforeLoginSuccess(connection) shouldBe false
      connection.sessionHandler = FakeAuthSessionHandler(FakeLoginState.ACKNOWLEDGED)
      internals.isBeforeLoginSuccess(connection) shouldBe false
      // another session handler (a plugin's, or the next phase's), or none
      connection.sessionHandler = Any()
      internals.isBeforeLoginSuccess(connection) shouldBe false
      connection.sessionHandler = null
      internals.isBeforeLoginSuccess(connection) shouldBe false
    }

    test("a login session handler without its state") {
      missing(fakeNames.copy(authSessionHandler = AuthSessionHandlerWithoutState::class.java.name))
        .shouldContain("loginState")
    }

    test("the request says do not authenticate; the response and the cipher are Velocity's") {
      val internals = found()
      val connection = FakeMinecraftConnection(EmbeddedChannel(), FakeState.LOGIN)

      val request = internals.newEncryptionRequest(byteArrayOf(1), byteArrayOf(2))
      request.shouldBeInstanceOf<FakeEncryptionRequestPacket>().authenticates shouldBe false

      val response = FakeEncryptionResponsePacket(byteArrayOf(3), byteArrayOf(4))
      internals.isEncryptionResponse(response) shouldBe true
      internals.isEncryptionResponse(request) shouldBe false
      internals.sharedSecretOf(response) shouldBe byteArrayOf(3)
      internals.verifyTokenOf(response) shouldBe byteArrayOf(4)

      internals.enableEncryption(connection, byteArrayOf(5, 6))
      connection.secret shouldBe byteArrayOf(5, 6)
    }

    test("a class Velocity no longer has") {
      missing(fakeNames.copy(connections = "com.example.Gone")) shouldBe "class com.example.Gone"
    }

    test("a request without the authenticate field") {
      missing(fakeNames.copy(encryptionRequest = RequestWithoutAuthenticateField::class.java.name))
        .shouldContain("shouldAuthenticate")
    }

    test("an authenticate field of another type") {
      missing(fakeNames.copy(encryptionRequest = RequestWithIntAuthenticateField::class.java.name))
        .shouldContain("shouldAuthenticate")
    }

    test("a request whose encoding does not follow the field") {
      missing(fakeNames.copy(encryptionRequest = RequestIgnoringAuthenticateField::class.java.name))
        .shouldContain("authenticate flag")
    }

    test("a request whose encoder throws") {
      missing(fakeNames.copy(encryptionRequest = RequestThrowingOnEncode::class.java.name))
        .shouldContain("authenticate flag")
    }

    test("a connection without enableEncryption") {
      missing(
          fakeNames.copy(
            connectedPlayer = PlayerOfConnectionWithoutEnableEncryption::class.java.name,
            minecraftConnection = ConnectionWithoutEnableEncryption::class.java.name,
          )
        )
        .shouldContain("enableEncryption")
    }

    test("a response without the shared secret") {
      missing(fakeNames.copy(encryptionResponse = ResponseWithoutSecret::class.java.name))
        .shouldContain("getSharedSecret")
    }

    test("a player class whose connection is of another type") {
      missing(
          fakeNames.copy(minecraftConnection = ConnectionWithoutEnableEncryption::class.java.name)
        )
        .shouldContain("getConnection")
    }

    test("the real Velocity class names are the defaults") {
      VelocityClassNames().encryptionRequest shouldBe
        "com.velocitypowered.proxy.protocol.packet.EncryptionRequestPacket"
    }

    test("without Velocity on the class path the internals are missing, no exception") {
      // -PvelocityJar puts a proxy jar on the class path (VelocityJarExchangeTests)
      val noProxyClasses = ClassLoader.getPlatformClassLoader()
      ReflectiveVelocityLoginInternals.find(noProxyClasses)
        .shouldBeInstanceOf<VelocityInternalsLookup.Missing>()
        .member shouldBe "class com.velocitypowered.proxy.connection.client.ConnectedPlayer"
    }

    test("the 26.4 key exchange of a Velocity without it is missing, no exception") {
      val noProxyClasses = ClassLoader.getPlatformClassLoader()
      val member =
        ReflectiveVelocityKeyExchangeInternals.find(noProxyClasses)
          .shouldBeInstanceOf<KeyExchangeLookup.Missing>()
          .member
      // the Velocity API on the class path decides which comes first
      if (ProtocolVersion.getProtocolVersion(778) == ProtocolVersion.UNKNOWN) {
        member shouldBe "Minecraft 26.4 (protocol 778) in Velocity's protocol versions"
      } else {
        member shouldBe "class com.velocitypowered.proxy.crypto.SessionKeyExchange"
      }
      ReflectiveVelocityKeyExchangeInternals.find(javaClass.classLoader, fakeNames)
        .shouldBeInstanceOf<KeyExchangeLookup.Missing>()
    }
  })
