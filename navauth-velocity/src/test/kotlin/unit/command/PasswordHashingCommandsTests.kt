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

import com.eternalcode.multification.notice.Notice
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.InetSocketAddress
import java.util.Optional
import java.util.UUID
import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.common.application.auth.session.AuthSessionService
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.validator.PasswordValidator
import pl.spcode.navauth.common.command.user.UserArgumentResolver
import pl.spcode.navauth.common.command.user.UsernameOrUuidRaw
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.auth.session.AuthSession
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.velocity.command.admin.ForceCrackedAdminCommand
import pl.spcode.navauth.velocity.command.user.RegisterCommand
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification

/**
 * Commands that hash a new password while `hashingAlgorithm` is set to an algorithm that can only
 * check imported hashes: they answer with `unexpectedErrorOccurred` and change nothing.
 */
class PasswordHashingCommandsTests :
  FunSpec({
    val messages = MessagesConfig()

    /** The real service; its queue is a strict mock, so queueing a task would fail the test. */
    fun credentialsService() =
      UserCredentialsService(
        mockk(relaxed = true),
        mockk(relaxed = true),
        CredentialsHasherFactory(
          PasswordsConfig().apply { hashingAlgorithm = HashingAlgorithm.SHA256 }
        ),
        mockk(),
        mockk(relaxed = true),
      )

    fun player(): Player {
      val player = mockk<Player>(relaxed = true)
      every { player.username } returns "Player"
      every { player.uniqueId } returns UUID.randomUUID()
      every { player.remoteAddress } returns InetSocketAddress("127.0.0.1", 25565)
      every { player.getPermissionValue(any()) } returns Tristate.UNDEFINED
      return player
    }

    /** Records every message sent, as its notice from [messages]. */
    fun multification(sent: MutableList<Notice>): VelocityMultification {
      val multification = mockk<VelocityMultification>()
      every { multification.send(any(), any()) } answers
        {
          sent += secondArg<(MessagesConfig) -> Notice>()(messages)
        }
      every { multification.config } returns messages
      return multification
    }

    test("/register answers with the unexpected error after the registering message") {
      val session = mockk<AuthSession<VelocityPlayerAdapter>>(relaxed = true)
      every { session.getSessionType() } returns AuthSessionType.REGISTER
      every { session.isAuthenticated } returns false
      val authSessionService = mockk<AuthSessionService<VelocityPlayerAdapter>>()
      every { authSessionService.findSession(any()) } returns session
      val passwordValidator = mockk<PasswordValidator>()
      every { passwordValidator.isValid(any()) } returns true
      val userService = mockk<UserService>(relaxed = true)
      val sent = mutableListOf<Notice>()

      RegisterCommand(
          authSessionService,
          userService,
          credentialsService(),
          passwordValidator,
          multification(sent),
        )
        .register(player(), "password1", "password1")

      sent shouldBe
        listOf(
          messages.multification.registeringInfo,
          messages.multification.unexpectedErrorOccurred,
        )
      verify(exactly = 0) { userService.createAndStoreUserWithNewCredentials(any(), any()) }
      verify(exactly = 0) { session.authenticate() }
    }

    test("/forcecracked answers with the unexpected error and keeps the account premium") {
      val uuid = UUID.randomUUID()
      val user = User.premium(UserUuid(uuid), Username("Player"), MojangId(uuid))
      val userArgumentResolver = mockk<UserArgumentResolver>()
      every { userArgumentResolver.resolve(any()) } returns user
      val userService = mockk<UserService>(relaxed = true)
      val sent = mutableListOf<Notice>()

      ForceCrackedAdminCommand(
          userService,
          userArgumentResolver,
          credentialsService(),
          PasswordValidator(PasswordsConfig()),
          multification(sent),
        )
        .forceCrackedMode(player(), UsernameOrUuidRaw("Player"), Optional.of("password1"))

      sent shouldBe listOf(messages.multification.unexpectedErrorOccurred)
      verify(exactly = 0) { userService.migrateToNonPremium(any(), any()) }
    }
  })
