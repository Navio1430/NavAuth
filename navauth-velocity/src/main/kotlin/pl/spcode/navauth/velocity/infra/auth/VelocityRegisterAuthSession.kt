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

package pl.spcode.navauth.velocity.infra.auth

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.scheduler.ScheduledTask
import java.time.Duration
import pl.spcode.navauth.api.event.NavAuthEventBus
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.infra.auth.RegisterAuthSession
import pl.spcode.navauth.velocity.application.server.VelocityServerConnectService
import pl.spcode.navauth.velocity.extension.PlayerDisconnectExtension.Companion.disconnectIfActive
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.multification.VelocityMultification
import pl.spcode.navauth.velocity.scheduler.NavAuthScheduler

class VelocityRegisterAuthSession(
  val player: Player,
  private val scheduler: NavAuthScheduler,
  val serverConnectService: VelocityServerConnectService,
  val multification: VelocityMultification,
  val messagesConfig: MessagesConfig,
  val generalConfig: GeneralConfig,
  eventBus: NavAuthEventBus,
) : RegisterAuthSession<VelocityPlayerAdapter>(VelocityPlayerAdapter(player), eventBus) {

  private val tasksLock = Any()
  private var notifyMessageTask: ScheduledTask? = null
  private var disconnectPlayerTask: ScheduledTask? = null

  /**
   * Starts the time limit and the repeating prompt. Does nothing once started, closed or
   * authenticated.
   */
  override fun start() {
    synchronized(tasksLock) {
      if (isInvalidated || isAuthenticated || disconnectPlayerTask != null) return

      disconnectPlayerTask =
        scheduler
          .buildTask(
            Runnable {
              player.disconnectIfActive(messagesConfig.registerTimeExceededError.toComponent())
            }
          )
          .delay(generalConfig.maxRegistrationDuration)
          .schedule()

      notifyMessageTask =
        scheduler
          .buildTask(
            Runnable {
              multification
                .create()
                .notice(messagesConfig.multification.registerInstruction)
                .player(player.uniqueId)
                .send()
            }
          )
          .delay(Duration.ofSeconds(1))
          .repeat(generalConfig.intervalBetweenRegisterMultification)
          .schedule()
    }
  }

  override fun onAuthenticated() {
    cancelTasks()
    multification
      .create()
      .notice(messagesConfig.multification.registerSuccess)
      .player(player.uniqueId)
      .send()
    serverConnectService.sendPlayerToInitialServer(player)
  }

  override fun onInvalidate() {
    cancelTasks()
  }

  fun cancelTasks() {
    synchronized(tasksLock) {
      notifyMessageTask?.cancel()
      disconnectPlayerTask?.cancel()
    }
  }
}
