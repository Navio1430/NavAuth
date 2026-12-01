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
import java.util.concurrent.CompletableFuture
import net.kyori.adventure.text.minimessage.MiniMessage
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.command.exception.MissingPermissionException
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.TOTP2FA
import pl.spcode.navauth.common.shared.qr.QRCodeGenerator
import pl.spcode.navauth.velocity.application.totp.TotpSetupSessionFactory
import pl.spcode.navauth.velocity.application.totp.TotpSetupSessionService
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification

// we use inverted permission in this command
// todo generate command aliases in docs
@RootCommand
class TwoFactorSetupCommand
@Inject
constructor(
  val userService: UserService,
  val userCredentialsService: UserCredentialsService,
  val totpSetupSessionFactory: TotpSetupSessionFactory,
  val totpSetupSessionService: TotpSetupSessionService,
  val twoFactorAuthConfig: TwoFactorAuthConfig,
  val messages: MessagesConfig,
  val multification: VelocityMultification,
) {

  @Async
  @Execute(name = "setup2fa", aliases = ["enable2fa"])
  @Description("Starts 2FA setup process.")
  fun setupTwoFactor(
    @Context sender: Player,
    @Arg(value = "current_password") currentPassword: Optional<String>,
  ) {
    // if permission is set explicitly to FALSE
    if (sender.getPermissionValue(Permissions.USER_TWO_FACTOR_SETUP) == Tristate.FALSE) {
      throw MissingPermissionException(Permissions.USER_TWO_FACTOR_SETUP)
    }

    val user = userService.findUserByUuid(UserUuid(sender.uniqueId))!!
    val credentials = userCredentialsService.findCredentials(user)
    if (credentials?.isTwoFactorEnabled == true) {
      multification.send(sender) { it.multification.twoFactorAlreadyEnabledError }
      return
    }

    if (credentials?.isPasswordRequired == true) {
      if (currentPassword.isEmpty) {
        multification.send(sender) { it.multification.passwordRequiredError }
        return
      }

      try {
        userCredentialsService
          .enqueueVerifyPassword(credentials, currentPassword.get(), sender.uniqueId)
          .whenComplete { isCorrect, throwable ->
            CompletableFuture.supplyAsync {
              if (throwable != null) {
                multification.send(sender) { it.multification.unexpectedErrorOccurred }
                return@supplyAsync
              }
              if (!isCorrect) {
                multification.send(sender) { it.multification.wrongCredentialsError }
                return@supplyAsync
              }

              startSetupSession(sender)
            }
          }
      } catch (_: EncryptionTaskAlreadyQueuedException) {
        multification.send(sender) { it.multification.processAlreadyInProgressError }
      }
      return
    }

    // No password: only a connection Mojang authenticated in this session proves the owner, so
    // the setup starts without a password step only then.
    if (!sender.isOnlineMode) {
      multification.send(sender) { it.multification.cantUseThisCommandNowError }
      return
    }
    startSetupSession(sender)
  }

  private fun startSetupSession(sender: Player) {
    val secret = TOTP2FA().generateSecret()
    val session = totpSetupSessionFactory.createSession(VelocityPlayerAdapter(sender), secret)
    totpSetupSessionService.registerSession(UserUuid(sender.uniqueId), session)

    val remainingSeconds = TotpSetupSessionService.SESSION_LIFETIME_SECONDS
    multification
      .create()
      .player(sender.uniqueId)
      .notice(messages.multification.twoFactorSetupInstruction)
      .placeholder("%SECRET%", secret.value)
      .placeholder("%REMAINING_SECONDS%", remainingSeconds.toString())
      .send()
  }

  @Async
  @Execute(name = "verify2fa", aliases = ["complete2fa"])
  @Description("Completes 2FA setup process.")
  fun completeTwoFactorSetup(@Context sender: Player, @Arg(value = "2fa_code") code: String) {
    val user = userService.findUserByUuid(UserUuid(sender.uniqueId))!!

    if (userCredentialsService.findCredentials(user)?.isTwoFactorEnabled == true) {
      multification.send(sender) { it.multification.twoFactorAlreadyEnabledError }
      return
    }

    val session = totpSetupSessionService.findSession(UserUuid(sender.uniqueId))
    if (session == null) {
      multification.send(sender) { it.multification.twoFactorSessionNotFound }
      return
    }

    if (!userCredentialsService.verifySetupCode(user.uuid, session.secret, code)) {
      multification.send(sender) { it.multification.twoFactorWrongCodeError }
      return
    }

    userService.enableTwoFactorAuth(user, session.secret)
    totpSetupSessionService.closeSession(UserUuid(sender.uniqueId))
    multification.send(sender) { it.multification.twoFactorEnabledSuccess }
  }

  @Execute(name = "generate2faqr")
  @Description(
    "Command used to generate QR code with otp totp data.",
    "Available only if 2FA setup session is found.",
  )
  fun generateQrCode(@Context sender: Player) {
    val session = totpSetupSessionService.findSession(UserUuid(sender.uniqueId))
    if (session == null) {
      multification.send(sender) { it.multification.twoFactorSessionNotFound }
      return
    }

    val issuer = twoFactorAuthConfig.issuer
    val label = sender.username
    val qrData = "otpauth://totp/${label}?secret=${session.secret.value}&issuer=${issuer}"

    val generator = QRCodeGenerator()
    val matrix = generator.generateQRMatrix(qrData)
    val grid = generator.bitMatrixToGrid(matrix)
    val unicodeGrid = generator.gridToMinecraftUnicodeWithMiniMessage(grid)

    val message = MiniMessage.miniMessage().deserialize(unicodeGrid.joinToString("\n"))
    sender.sendMessage(message)
  }
}
