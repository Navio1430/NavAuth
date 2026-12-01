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
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.validator.PasswordValidator
import pl.spcode.navauth.common.command.user.UserArgumentResolver
import pl.spcode.navauth.common.command.user.UsernameOrUuidRaw
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.velocity.command.admin.ForceChangePasswordAdminCommand
import pl.spcode.navauth.velocity.command.admin.ForceCrackedAdminCommand
import pl.spcode.navauth.velocity.command.user.ChangePasswordCommand
import pl.spcode.navauth.velocity.multification.VelocityMultification

/** Commands that set a password the sender chose check it against `passwordsConfig`. */
class PasswordRulesCommandsTests :
  FunSpec({
    val messages = MessagesConfig()
    val validator = PasswordValidator(PasswordsConfig())
    // too short for the default rules (5 characters, a lowercase letter and a digit)
    val invalidPassword = "ab1"

    fun player(): Player {
      val player = mockk<Player>(relaxed = true)
      every { player.username } returns "Player"
      every { player.uniqueId } returns UUID.randomUUID()
      every { player.getPermissionValue(any()) } returns Tristate.UNDEFINED
      return player
    }

    fun multification(sent: MutableList<Notice>): VelocityMultification {
      val multification = mockk<VelocityMultification>(relaxed = true)
      every { multification.send(any(), any()) } answers
        {
          sent += secondArg<(MessagesConfig) -> Notice>()(messages)
        }
      every { multification.config } returns messages
      return multification
    }

    fun crackedUser() = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Player"))

    fun premiumUser(): User {
      val uuid = UUID.randomUUID()
      return User.premium(UserUuid(uuid), Username("Player"), MojangId(uuid))
    }

    test("/changepassword refuses a new password that breaks the rules before checking anything") {
      val user = crackedUser()
      val userService = mockk<UserService>()
      every { userService.findUserByExactUsername(any()) } returns user
      val credentialsService = mockk<UserCredentialsService>()
      every { credentialsService.findCredentials(user) } returns
        UserCredentials.create(
          user,
          HashedPassword(PasswordHash("\$2a\$10\$hash"), HashingAlgorithm.BCRYPT),
          null,
        )
      val sent = mutableListOf<Notice>()

      ChangePasswordCommand(userService, credentialsService, validator, multification(sent))
        .changePassword(player(), "current1", invalidPassword)

      sent shouldBe listOf(messages.multification.registerPasswordInvalidError)
      verify(exactly = 0) { credentialsService.enqueueVerifyPassword(any(), any(), any()) }
      verify(exactly = 0) { credentialsService.updatePassword(any(), any()) }
    }

    test("/forcesetpassword refuses a password that breaks the rules") {
      val user = crackedUser()
      val resolver = mockk<UserArgumentResolver>()
      every { resolver.resolve(any()) } returns user
      val credentialsService = mockk<UserCredentialsService>()
      val sent = mutableListOf<Notice>()

      ForceChangePasswordAdminCommand(
          mockk(relaxed = true),
          credentialsService,
          resolver,
          validator,
          multification(sent),
        )
        .forceSetPassword(player(), UsernameOrUuidRaw("Player"), invalidPassword)

      sent shouldBe listOf(messages.multification.registerPasswordInvalidError)
      verify(exactly = 0) { credentialsService.updatePassword(any(), any()) }
    }

    test("/forcecracked refuses a chosen password that breaks the rules") {
      val resolver = mockk<UserArgumentResolver>()
      every { resolver.resolve(any()) } returns premiumUser()
      val credentialsService = mockk<UserCredentialsService>()
      val sent = mutableListOf<Notice>()

      ForceCrackedAdminCommand(
          mockk(relaxed = true),
          resolver,
          credentialsService,
          validator,
          multification(sent),
        )
        .forceCrackedMode(player(), UsernameOrUuidRaw("Player"), Optional.of(invalidPassword))

      sent shouldBe listOf(messages.multification.registerPasswordInvalidError)
      verify(exactly = 0) { credentialsService.enqueueHashPassword(any(), any()) }
    }

    test("/forcecracked without a password hashes a generated one") {
      val resolver = mockk<UserArgumentResolver>()
      every { resolver.resolve(any()) } returns premiumUser()
      val credentialsService = mockk<UserCredentialsService>()
      every { credentialsService.enqueueHashPassword(any(), any()) } returns CompletableFuture()
      val sent = mutableListOf<Notice>()

      ForceCrackedAdminCommand(
          mockk(relaxed = true),
          resolver,
          credentialsService,
          validator,
          multification(sent),
        )
        .forceCrackedMode(player(), UsernameOrUuidRaw("Player"), Optional.empty())

      sent shouldBe emptyList()
      verify(exactly = 1) { credentialsService.enqueueHashPassword(any(), any()) }
    }
  })
