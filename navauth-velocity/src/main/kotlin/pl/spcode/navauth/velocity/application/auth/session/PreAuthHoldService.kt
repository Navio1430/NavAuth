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

import com.google.inject.Inject
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.scheduler.ScheduledTask
import java.util.concurrent.atomic.AtomicReference
import net.kyori.adventure.text.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.api.event.NavAuthEventBus
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.domain.auth.session.AuthSession
import pl.spcode.navauth.common.domain.auth.session.PreAuthHolds
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal
import pl.spcode.navauth.velocity.application.server.VelocityServerConnectService
import pl.spcode.navauth.velocity.extension.PlayerDisconnectExtension.Companion.disconnectIfActive
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.scheduler.NavAuthScheduler

/**
 * Starts auth sessions, unless another plugin holds them through the pre-auth event: a held session
 * stays silent on the limbo and starts when every hold is released and the player is on the limbo.
 */
@Singleton
class PreAuthHoldService
@Inject
constructor(
  private val eventBus: NavAuthEventBus,
  private val scheduler: NavAuthScheduler,
  private val serverConnectService: VelocityServerConnectService,
  private val generalConfig: GeneralConfig,
  private val messagesConfig: MessagesConfig,
) {

  private val logger: Logger = LoggerFactory.getLogger(PreAuthHoldService::class.java)

  /**
   * Posts the pre-auth event for [session] (already registered) and starts the session at once
   * unless a listener held or denied it. Runs on the thread of NavAuth's PostLogin listener.
   */
  fun startOrHold(player: Player, session: AuthSession<VelocityPlayerAdapter>) {
    val timeoutTask = AtomicReference<ScheduledTask?>()
    val holds =
      PreAuthHolds<Component>(
        onStart = {
          timeoutTask.get()?.cancel()
          // the last release may come from any thread, also a network thread
          scheduler.buildTask(Runnable { startHeld(player, session) }).schedule()
        },
        onDenied = { reason ->
          timeoutTask.get()?.cancel()
          logger.info("Pre-auth hold denied the session of {}", player.username)
          player.disconnectIfActive(reason)
        },
      )
    session.preAuthHolds = holds
    // the player may have left before the holds were attached
    if (session.isInvalidated) holds.close()

    (eventBus as NavAuthEventBusInternal).post(
      PreAuthSessionEventInternal(player, session.getSessionType(), holds) {
        messagesConfig.preAuthHoldFailedError.toComponent()
      }
    )

    when (holds.closeCollecting()) {
      PreAuthHolds.Outcome.NOT_HELD -> session.start()
      PreAuthHolds.Outcome.DENIED,
      PreAuthHolds.Outcome.CLOSED -> {}
      PreAuthHolds.Outcome.HELD -> {
        logger.info("Session of {} is held by {}", player.username, holds.activeReasons)
        timeoutTask.set(
          scheduler
            .buildTask(Runnable { onHoldTimeout(player, holds) })
            .delay(generalConfig.maxPreAuthHold)
            .schedule()
        )
      }
    }
  }

  /** The player is connected to [serverName]; a released session waiting for the limbo starts. */
  fun onServerConnected(session: AuthSession<VelocityPlayerAdapter>, serverName: String) {
    if (generalConfig.limboServers.contains(serverName)) {
      session.preAuthHolds?.markArrived()
    }
  }

  private fun onHoldTimeout(player: Player, holds: PreAuthHolds<Component>) {
    if (holds.currentState != PreAuthHolds.State.HELD) return
    logger.warn(
      "Pre-auth hold of {} by {} not released within {}, disconnecting the player",
      player.username,
      holds.activeReasons,
      generalConfig.maxPreAuthHold,
    )
    holds.denyAll(messagesConfig.preAuthHoldTimeoutError.toComponent())
  }

  private fun startHeld(player: Player, session: AuthSession<VelocityPlayerAdapter>) {
    try {
      if (session.isInvalidated || !player.isActive) return
      session.start()
      // a premium session authenticates on start; the held player is on the limbo, send it on
      if (session.isAuthenticated) {
        serverConnectService.sendPlayerToInitialServer(player)
      }
    } catch (e: Throwable) {
      // fail closed
      logger.error("Could not start the session of {} after its holds", player.username, e)
      player.disconnectIfActive(messagesConfig.unexpectedLoginErrorKickMessage.toComponent())
    }
  }
}
