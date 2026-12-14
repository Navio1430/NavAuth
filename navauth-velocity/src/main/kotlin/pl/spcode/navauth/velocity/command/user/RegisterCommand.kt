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

package pl.spcode.navauth.velocity.command.user

import com.google.inject.Inject
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import dev.rollczi.litecommands.annotations.argument.Arg
import dev.rollczi.litecommands.annotations.async.Async
import dev.rollczi.litecommands.annotations.command.Command
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.auth.session.AuthSessionService
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.validator.PasswordValidator
import pl.spcode.navauth.common.command.exception.MissingPermissionException
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification

// we use inverted permission in this command
@Command(name = "register")
class RegisterCommand
@Inject
constructor(
  val authSessionService: AuthSessionService<VelocityPlayerAdapter>,
  val userService: UserService,
  val userCredentialsService: UserCredentialsService,
  val passwordValidator: PasswordValidator,
  val multification: VelocityMultification,
) {

  companion object {
    private val logger: Logger = LoggerFactory.getLogger(RegisterCommand::class.java)
  }

  @Async
  @Execute
  @Description(
    "Creates a new account with specified password.",
    "Applicable only for non-premium players.",
    "If you want to disable this command for specific group, then set ",
    "their `${Permissions.USER_REGISTER}` permission value to **FALSE**.",
  )
  fun register(
    @Context sender: Player,
    @Arg(value = "password") password: String,
    @Arg(value = "repeat_password") repeatPassword: String,
  ) {
    // if permission is set explicitly to FALSE
    if (sender.getPermissionValue(Permissions.USER_REGISTER) == Tristate.FALSE) {
      throw MissingPermissionException(Permissions.USER_REGISTER)
    }

    val session = authSessionService.findSession(VelocityUniqueSessionId(sender))
    if (session?.isHeld == true) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }
    if (session?.getSessionType() != AuthSessionType.REGISTER || session.isAuthenticated) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }

    if (!passwordValidator.isValid(password)) {
      multification.send(sender) { it.multification.registerPasswordInvalidError }
      return
    }

    if (password != repeatPassword) {
      multification.send(sender) { it.multification.registerPasswordsMustMatchError }
      return
    }

    val hashing =
      try {
        userCredentialsService.enqueueHashPassword(password, sender.uniqueId)
      } catch (_: EncryptionTaskAlreadyQueuedException) {
        multification.send(sender) { it.multification.processAlreadyInProgressError }
        return
      }
    // sent before the result is handled, so the success or error message always comes after it
    multification.send(sender) { it.multification.registeringInfo }
    hashing
      .thenAccept { hashedPassword ->
        userService.createAndStoreUserWithNewCredentials(
          User.nonPremium(UserUuid(sender.uniqueId), Username(sender.username)),
          hashedPassword,
        )
        // register session will send success message
        session.authenticate()
      }
      .exceptionally { ex ->
        // the account was not created: the session stays unauthenticated
        logger.error("Could not create the account of {}", sender.username, ex)
        multification.send(sender) { it.multification.unexpectedErrorOccurred }
        null
      }
  }
}
