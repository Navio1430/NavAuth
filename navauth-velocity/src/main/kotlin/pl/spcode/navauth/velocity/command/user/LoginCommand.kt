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
import dev.rollczi.litecommands.annotations.command.RootCommand
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import java.util.Optional
import kotlin.jvm.optionals.getOrNull
import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.auth.session.AuthSessionService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.command.exception.MissingPermissionException
import pl.spcode.navauth.common.infra.auth.LoginAuthSession
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.infra.auth.VelocityLoginAuthSession
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification

// we use inverted permission in this command
@RootCommand
class LoginCommand
@Inject
constructor(
  val authSessionService: AuthSessionService<VelocityPlayerAdapter>,
  val multification: VelocityMultification,
) {

  @Async
  @Execute(name = "login")
  @Description(
    "Logs in into account using password (and 2FA code if set).",
    "Password parameter is always required (check `/2fa` command which is responsible for 2FA code only).",
    "If you want to disable this command for specific group, then set ",
    "their `${Permissions.USER_LOGIN}` permission value to **FALSE**.",
  )
  fun login(
    @Context sender: Player,
    @Arg(value = "password") password: String,
    @Arg(value = "2fa") twoFactorCode: Optional<String>,
  ) {
    // if permission is set explicitly to FALSE
    if (sender.getPermissionValue(Permissions.USER_LOGIN) == Tristate.FALSE) {
      throw MissingPermissionException(Permissions.USER_LOGIN)
    }

    val uniqueSessionId = VelocityUniqueSessionId(sender)
    val session = authSessionService.findSession(uniqueSessionId)
    if (session?.isHeld == true) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }
    if (session?.getSessionType() != AuthSessionType.LOGIN || session.isAuthenticated) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }

    session as VelocityLoginAuthSession

    if (session.userCredentials.isTwoFactorEnabled) {
      if (!twoFactorCode.isPresent) {
        multification.send(sender) { it.multification.twoFactorCodeRequiredError }
        return
      }
    }

    authenticate(sender, session, password, twoFactorCode.getOrNull())
  }

  @Async
  @Execute(name = "2fa")
  @Description(
    "Logs in into account using 2FA code.",
    "Works only if user account has TOTP2FA code set as the only one required to authenticate.",
    "If you want to disable this command for specific group, then set ",
    "their `${Permissions.USER_LOGIN}` permission value to **FALSE**.",
  )
  fun loginViaTwoFactor(@Context sender: Player, @Arg(value = "code") code: String) {
    // if permission is set explicitly to FALSE
    if (sender.getPermissionValue(Permissions.USER_LOGIN) == Tristate.FALSE) {
      throw MissingPermissionException(Permissions.USER_LOGIN)
    }

    val uniqueSessionId = VelocityUniqueSessionId(sender)
    val session = authSessionService.findSession(uniqueSessionId)
    if (session?.isHeld == true) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }
    if (session?.getSessionType() != AuthSessionType.LOGIN || session.isAuthenticated) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }

    session as VelocityLoginAuthSession

    if (!session.userCredentials.isTwoFactorEnabled || session.userCredentials.isPasswordRequired) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }

    authenticate(sender, session, null, code)
  }

  fun authenticate(
    sender: Player,
    session: VelocityLoginAuthSession,
    password: String?,
    code: String?,
  ) {
    try {
      val attempt = session.enqueueAuthTask(password, code)
      // a wrong 2FA code is refused at once: its answer must not come before this line
      if (!attempt.isDone) {
        multification.send(sender) { it.multification.loggingInInfo }
      }
      attempt.whenComplete { result, throwable ->
        if (throwable != null) {
          multification.send(sender) { it.multification.unexpectedErrorOccurred }
          return@whenComplete
        }
        when (result) {
          LoginAuthSession.AuthTaskResult.WrongCredentials -> {
            multification.send(sender) { it.multification.wrongCredentialsError }
          }
          LoginAuthSession.AuthTaskResult.FailedTooManyAttempts -> {
            // handled by VelocityLoginAuthSession.onTooManyLoginAttempts
          }
          LoginAuthSession.AuthTaskResult.Success -> {
            // handled by VelocityLoginAuthSession.onAuthenticated
          }
          LoginAuthSession.AuthTaskResult.CredentialsChanged -> {
            // handled by VelocityLoginAuthSession.onCredentialsChanged
          }
        }
      }
    } catch (_: EncryptionTaskAlreadyQueuedException) {
      multification.send(sender) { it.multification.alreadyTryingToLoginError }
    }
  }
}
