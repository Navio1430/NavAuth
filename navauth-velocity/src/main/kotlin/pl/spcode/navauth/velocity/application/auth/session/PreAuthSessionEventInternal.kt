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

package pl.spcode.navauth.velocity.application.auth.session

import com.velocitypowered.api.proxy.Player
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import net.kyori.adventure.text.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.api.event.velocity.AuthHold
import pl.spcode.navauth.api.event.velocity.AuthHoldResult
import pl.spcode.navauth.api.event.velocity.PreAuthSessionEvent
import pl.spcode.navauth.common.domain.auth.session.PreAuthHolds
import pl.spcode.navauth.common.infra.ListenerScopedEvent

/**
 * The [PreAuthSessionEvent] NavAuth posts; its holds are [PreAuthHolds] holds. A check that fails
 * (and a listener that throws after taking holds) denies with [failedReason].
 */
class PreAuthSessionEventInternal(
  player: Player,
  sessionType: AuthSessionType,
  private val holds: PreAuthHolds<Component>,
  private val failedReason: () -> Component,
) : PreAuthSessionEvent(player, sessionType), ListenerScopedEvent {

  private val logger: Logger = LoggerFactory.getLogger(PreAuthSessionEventInternal::class.java)

  /** Holds taken by the listener that runs now; only touched on the posting thread. */
  private val listenerHolds = ArrayList<PreAuthHolds<Component>.Hold>()

  override fun hold(reason: String): AuthHold {
    val hold = holds.hold(reason)
    listenerHolds.add(hold)
    return AuthHoldInternal(hold)
  }

  override fun holdUntil(reason: String, check: CompletionStage<AuthHoldResult>): AuthHold {
    val hold = holds.hold(reason)
    listenerHolds.add(hold)
    check.whenComplete { result, error ->
      when {
        error != null -> {
          val cause = if (error is CompletionException) error.cause ?: error else error
          logger.error(
            "Pre-auth check of {} by '{}' failed, disconnecting the player",
            player.username,
            reason,
            cause,
          )
          hold.deny(failedReason())
        }
        result == null -> {
          logger.error(
            "Pre-auth check of {} by '{}' completed without a result, disconnecting the player",
            player.username,
            reason,
          )
          hold.deny(failedReason())
        }
        else -> result.denyReason.ifPresentOrElse({ hold.deny(it) }, { hold.release() })
      }
    }
    return AuthHoldInternal(hold)
  }

  override fun listenerStarted() {
    listenerHolds.clear()
  }

  override fun listenerFailed() {
    if (listenerHolds.any { it.isActive }) {
      logger.error(
        "A pre-auth listener threw after holding {}, disconnecting the player",
        player.username,
      )
    }
    listenerHolds.forEach { it.deny(failedReason()) }
    listenerHolds.clear()
  }

  private class AuthHoldInternal(private val hold: PreAuthHolds<Component>.Hold) : AuthHold {
    override fun getReason(): String = hold.reason

    override fun isActive(): Boolean = hold.isActive

    override fun release() = hold.release()

    override fun deny(reason: Component) = hold.deny(reason)
  }
}
