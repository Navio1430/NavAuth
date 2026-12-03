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

package unit.command

import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.Optional
import java.util.UUID
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.velocity.application.totp.TotpSetupSessionFactory
import pl.spcode.navauth.velocity.application.totp.TotpSetupSessionService
import pl.spcode.navauth.velocity.application.totp.TwoFactorQrMapSender
import pl.spcode.navauth.velocity.application.totp.TwoFactorSetupService
import pl.spcode.navauth.velocity.command.user.TwoFactorSetupCommand
import pl.spcode.navauth.velocity.multification.VelocityMultification

/** /setup2fa shows the secret only as a QR code on a map, never in chat. */
class TwoFactorQrMapSetupTests :
  FunSpec({
    class Fixture(
      available: Boolean = true,
      config: TwoFactorAuthConfig = TwoFactorAuthConfig(),
    ) {
      val uuid: UUID = UUID.randomUUID()
      val user = User.premium(UserUuid(uuid), Username("Player"), MojangId(uuid))
      val userService = mockk<UserService>(relaxed = true)
      val credentialsService = mockk<UserCredentialsService>()
      val sessions = TotpSetupSessionService()
      val multification = mockk<VelocityMultification>(relaxed = true)
      val qrMap = mockk<TwoFactorQrMapSender>(relaxed = true)
      val player = mockk<Player>(relaxed = true)
      val service: TwoFactorSetupService
      val command: TwoFactorSetupCommand

      init {
        every { userService.findUserByUuid(UserUuid(uuid)) } returns user
        every { credentialsService.findCredentials(user) } returns null
        every { qrMap.available } returns available
        every { player.username } returns "Player"
        every { player.uniqueId } returns uuid
        every { player.isOnlineMode } returns true
        every { player.getPermissionValue(any()) } returns Tristate.UNDEFINED
        service =
          TwoFactorSetupService(
            userService,
            credentialsService,
            TotpSetupSessionFactory(),
            sessions,
            config,
            MessagesConfig(),
            multification,
            qrMap,
            mockk(relaxed = true),
          )
        command =
          TwoFactorSetupCommand(
            userService,
            credentialsService,
            sessions,
            TwoFactorAuthConfig(),
            MessagesConfig(),
            multification,
            service,
          )
      }
    }

    test("/setup2fa puts the QR code of the new secret on a map") {
      val f = Fixture()

      f.command.setupTwoFactor(f.player, Optional.empty())

      val secret = f.sessions.findSession(UserUuid(f.uuid)).shouldNotBeNull().secret
      verify(exactly = 1) {
        f.qrMap.show(
          f.player,
          match { it.startsWith("otpauth://totp/Player?secret=${secret.value}") },
        )
      }
    }

    test("the account name and issuer of the config go into the QR code") {
      val config =
        TwoFactorAuthConfig().apply {
          issuer = "My Server"
          accountName = "MS:%USERNAME%"
        }
      val f = Fixture(config = config)

      f.command.setupTwoFactor(f.player, Optional.empty())

      val secret = f.sessions.findSession(UserUuid(f.uuid)).shouldNotBeNull().secret
      verify(exactly = 1) {
        f.qrMap.show(f.player, "otpauth://totp/MS:Player?secret=${secret.value}&issuer=My%20Server")
      }
    }

    test("the chat instructions never carry the secret and point to the map and /verify2fa") {
      val text =
        MessagesConfig().multification.twoFactorSetupScanMap.parts().joinToString { it.toString() }
      text shouldNotContain "%SECRET%"
      text shouldContain "/verify2fa"
      text shouldContain "map"
    }

    test("without PacketEvents /setup2fa refuses and starts no session") {
      val f = Fixture(available = false)

      f.command.setupTwoFactor(f.player, Optional.empty())

      f.sessions.findSession(UserUuid(f.uuid)).shouldBeNull()
      verify(exactly = 0) { f.qrMap.show(any(), any()) }
      verify(exactly = 1) { f.multification.send(f.player, any()) }
    }

    test("/generate2faqr shows the map of the running session again") {
      val f = Fixture()
      f.command.generateQrCode(f.player)
      verify(exactly = 0) { f.qrMap.show(any(), any()) }

      f.command.setupTwoFactor(f.player, Optional.empty())
      f.command.generateQrCode(f.player)
      verify(exactly = 2) { f.qrMap.show(f.player, any()) }
    }

    test("the map goes away when 2FA is enabled, and stays after a wrong code") {
      val f = Fixture()
      f.command.setupTwoFactor(f.player, Optional.empty())
      val secret = f.sessions.findSession(UserUuid(f.uuid)).shouldNotBeNull().secret

      every { f.credentialsService.verifySetupCode(f.user.uuid, secret, "111111") } returns false
      f.service.complete(f.player, "111111") shouldBe
        TwoFactorSetupService.CompleteResult.WRONG_CODE
      verify(exactly = 0) { f.qrMap.hide(f.player) }

      every { f.credentialsService.verifySetupCode(f.user.uuid, secret, "222222") } returns true
      f.service.complete(f.player, "222222") shouldBe TwoFactorSetupService.CompleteResult.ENABLED
      verify(exactly = 1) { f.qrMap.hide(f.player) }
    }
  })
