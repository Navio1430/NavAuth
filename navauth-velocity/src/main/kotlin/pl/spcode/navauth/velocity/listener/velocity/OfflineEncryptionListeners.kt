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

package pl.spcode.navauth.velocity.listener.velocity

import com.google.inject.Inject
import com.velocitypowered.api.event.EventTask
import com.velocitypowered.api.event.PostOrder
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.permission.PermissionsSetupEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.proxy.Player
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionService
import pl.spcode.navauth.velocity.multification.VelocityMultification

class OfflineEncryptionListeners
@Inject
constructor(
  val offlineEncryptionService: OfflineEncryptionService,
  val multification: VelocityMultification,
) {

  val logger: Logger = LoggerFactory.getLogger(OfflineEncryptionListeners::class.java)

  /**
   * The last login event before Velocity writes to the client (Set Compression, Login Success) and
   * the first whose player object carries the final online-mode flag: a cracked connection is
   * encrypted here, and the login waits for it. Runs first, before permission plugins.
   */
  @Subscribe(order = PostOrder.FIRST)
  fun onPermissionsSetup(event: PermissionsSetupEvent): EventTask? {
    val player = event.subject as? Player ?: return null
    return try {
      offlineEncryptionService.encryptBeforeLoginCompletes(player)?.let {
        EventTask.resumeWhenComplete(it)
      }
    } catch (e: Throwable) {
      // nothing was sent to the client: it joins unencrypted, as without the feature
      logger.warn("Unexpected error before the offline encryption of {}", player.username, e)
      null
    }
  }

  /** One notice per join, on the first server (the limbo, or the initial server). */
  @Subscribe
  fun onServerPostConnect(event: ServerPostConnectEvent) {
    if (event.previousServer != null) return
    val player = event.player
    try {
      val notice = offlineEncryptionService.joinNotice(player) ?: return
      multification.send(player) { notice }
    } catch (e: Throwable) {
      logger.warn("Could not send the connection encryption notice to {}", player.username, e)
    }
  }
}
