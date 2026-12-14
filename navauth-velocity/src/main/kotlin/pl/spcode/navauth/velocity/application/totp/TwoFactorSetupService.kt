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

package pl.spcode.navauth.velocity.application.totp

import com.google.inject.Inject
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.Player
import java.util.concurrent.TimeUnit
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.TOTP2FA
import pl.spcode.navauth.common.shared.qr.QRCodeGenerator
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification
import pl.spcode.navauth.velocity.scheduler.NavAuthScheduler

/**
 * The 2FA setup of `/setup2fa`, `/generate2faqr` and `/verify2fa`. The secret is never sent in chat
 * (Minecraft writes chat to the player's log files): its QR code is shown on a map in the hand.
 */
@Singleton
class TwoFactorSetupService
@Inject
constructor(
  val userService: UserService,
  val userCredentialsService: UserCredentialsService,
  val sessionFactory: TotpSetupSessionFactory,
  val sessionService: TotpSetupSessionService,
  val twoFactorAuthConfig: TwoFactorAuthConfig,
  val messages: MessagesConfig,
  val multification: VelocityMultification,
  val qrMapSender: TwoFactorQrMapSender,
  val scheduler: NavAuthScheduler,
) {

  enum class CompleteResult {
    ENABLED,
    ALREADY_ENABLED,
    NO_SESSION,
    WRONG_CODE,
  }

  /** Answers when the setup cannot be shown (no PacketEvents). Returns false when it may start. */
  fun refuseIfUnavailable(player: Player): Boolean {
    if (qrMapSender.available) return false
    multification.send(player) { it.multification.twoFactorSetupUnavailable }
    return true
  }

  /** Starts a new setup session (replacing an older one) and shows its QR map. */
  fun start(player: Player) {
    if (refuseIfUnavailable(player)) return

    val secret = TOTP2FA().generateSecret()
    val session = sessionFactory.createSession(VelocityPlayerAdapter(player), secret)
    sessionService.registerSession(UserUuid(player.uniqueId), session)

    showMap(player, session)

    // the map goes when its session expires, unless a newer session shows its own map
    scheduler
      .buildTask(
        Runnable {
          val current = sessionService.findSession(UserUuid(player.uniqueId))
          if (current == null || current === session) qrMapSender.hide(player)
        }
      )
      .delay(TotpSetupSessionService.SESSION_LIFETIME_SECONDS + 1, TimeUnit.SECONDS)
      .schedule()
  }

  /** `/generate2faqr`: the map of the running session again. Returns false without a session. */
  fun showAgain(player: Player): Boolean {
    if (refuseIfUnavailable(player)) return true
    val session = sessionService.findSession(UserUuid(player.uniqueId)) ?: return false
    showMap(player, session)
    return true
  }

  /** The map in the hand, with the instructions in chat and the warning title. */
  private fun showMap(player: Player, session: TotpSetupSession) {
    val accountName = twoFactorAuthConfig.accountName.replace("%USERNAME%", player.username)
    qrMapSender.show(
      player,
      QRCodeGenerator.otpAuthUri(accountName, session.secret.value, twoFactorAuthConfig.issuer),
    )
    multification
      .create()
      .player(player.uniqueId)
      .notice(messages.multification.twoFactorSetupScanMap)
      .placeholder("%REMAINING_SECONDS%", session.remainingSeconds().toString())
      .send()
  }

  /** Checks [code] against the player's setup session and enables 2FA when it matches. */
  fun complete(player: Player, code: String): CompleteResult {
    val user = userService.findUserByUuid(UserUuid(player.uniqueId))!!

    if (userCredentialsService.findCredentials(user)?.isTwoFactorEnabled == true) {
      qrMapSender.hide(player)
      return CompleteResult.ALREADY_ENABLED
    }

    val session =
      sessionService.findSession(UserUuid(player.uniqueId)) ?: return CompleteResult.NO_SESSION

    if (!userCredentialsService.verifySetupCode(user.uuid, session.secret, code)) {
      return CompleteResult.WRONG_CODE
    }

    userService.enableTwoFactorAuth(user, session.secret)
    sessionService.closeSession(UserUuid(player.uniqueId))
    qrMapSender.hide(player)
    return CompleteResult.ENABLED
  }
}
