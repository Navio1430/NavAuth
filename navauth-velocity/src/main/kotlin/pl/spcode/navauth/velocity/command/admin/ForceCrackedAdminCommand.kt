/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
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

package pl.spcode.navauth.velocity.command.admin

import com.google.inject.Inject
import com.velocitypowered.api.command.CommandSource
import dev.rollczi.litecommands.annotations.argument.Arg
import dev.rollczi.litecommands.annotations.async.Async
import dev.rollczi.litecommands.annotations.command.Command
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import dev.rollczi.litecommands.annotations.permission.Permission
import java.util.Optional
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.validator.PasswordValidator
import pl.spcode.navauth.common.command.user.UserArgumentResolver
import pl.spcode.navauth.common.command.user.UsernameOrUuidRaw
import pl.spcode.navauth.common.extension.StringExtensions.Companion.applyPlaceholders
import pl.spcode.navauth.common.shared.utils.StringUtils.Companion.generateRandomString
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.multification.VelocityMultification
import pl.spcode.navauth.velocity.util.CommandSourceUtils

@Command(name = "forcecracked")
@Permission(Permissions.ADMIN_FORCE_CRACKED)
class ForceCrackedAdminCommand
@Inject
constructor(
  val userService: UserService,
  val userArgumentResolver: UserArgumentResolver,
  val userCredentialsService: UserCredentialsService,
  val passwordValidator: PasswordValidator,
  val multification: VelocityMultification,
) {

  companion object {
    private val logger: Logger = LoggerFactory.getLogger(ForceCrackedAdminCommand::class.java)
  }

  @Async
  @Execute
  @Description(
    "Forces a premium user account into non-premium (cracked) mode.",
    "Generates or assigns a new password and updates the user’s authentication data accordingly.",
  )
  fun forceCrackedMode(
    @Context sender: CommandSource,
    @Arg(value = "username|uuid") usernameOrUuidRaw: UsernameOrUuidRaw,
    @Arg(value = "newPassword") newPasswordOpt: Optional<String>,
  ) {
    val user = userArgumentResolver.resolve(usernameOrUuidRaw)

    if (!user.isPremium) {
      multification
        .create(sender) { it.multification.adminCmdAccountIsAlreadyNonPremiumError }
        .placeholder("%USERNAME%", user.username.value)
        .send()
      return
    }

    // a password the admin chose follows the password rules; a generated one is not checked
    if (newPasswordOpt.isPresent && !passwordValidator.isValid(newPasswordOpt.get())) {
      multification.send(sender) { it.multification.registerPasswordInvalidError }
      return
    }

    val newPassword = newPasswordOpt.orElseGet { generateRandomString(8) }

    try {
      userCredentialsService
        .enqueueHashPassword(newPassword, user.uuid.value)
        .thenAccept { hashedPassword ->
          userService.migrateToNonPremium(user, hashedPassword)

          val passwordText =
            if (CommandSourceUtils.isConsoleOrRcon(sender)) {
              "$newPassword"
            } else {
              val placeholders = mapOf(Pair("PASSWORD", newPassword))
              multification.config.adminCopyPasswordText.applyPlaceholders(placeholders)
            }

          multification
            .create(sender) { it.multification.adminCmdAccountMigratedToNonPremiumSuccess }
            .placeholder("%USERNAME%", user.username.value)
            .placeholder("%PASSWORD_TEXT%", passwordText)
            .send()
        }
        .exceptionally { ex ->
          logger.error("Could not switch '{}' to non-premium", user.username.value, ex)
          multification.send(sender) { it.multification.unexpectedErrorOccurred }
          null
        }
    } catch (_: EncryptionTaskAlreadyQueuedException) {
      multification.create(sender) { it.multification.processAlreadyInProgressError }.send()
    }
  }
}
