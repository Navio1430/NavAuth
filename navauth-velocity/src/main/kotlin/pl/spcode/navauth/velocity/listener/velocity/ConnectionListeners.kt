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

package pl.spcode.navauth.velocity.listener.velocity

import com.google.inject.Inject
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.event.player.ServerPreConnectEvent
import com.velocitypowered.api.proxy.Player
import net.kyori.adventure.text.Component
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.application.auth.session.AuthSessionService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionQueueService
import pl.spcode.navauth.common.component.TextColors
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.domain.auth.session.AuthSession
import pl.spcode.navauth.common.domain.auth.session.AuthSessionState
import pl.spcode.navauth.velocity.application.auth.session.PreAuthHoldService
import pl.spcode.navauth.velocity.application.server.VelocityServerSelectionService
import pl.spcode.navauth.velocity.extension.PlayerDisconnectExtension.Companion.disconnectIfActive
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter

class ConnectionListeners
@Inject
constructor(
  val authSessionService: AuthSessionService<VelocityPlayerAdapter>,
  val encryptionQueueService: EncryptionQueueService,
  val serverSelectionService: VelocityServerSelectionService,
  val preAuthHoldService: PreAuthHoldService,
  val generalConfig: GeneralConfig,
  val messagesConfig: MessagesConfig,
) {

  val logger: Logger = LoggerFactory.getLogger(ConnectionListeners::class.java)

  @Subscribe
  fun onDisconnect(event: DisconnectEvent) {
    authSessionService.closeSession(VelocityUniqueSessionId(event.player))
    encryptionQueueService.dequeueTask(event.player.uniqueId)
  }

  /** A held session whose holds were released before the player reached the limbo starts now. */
  @Subscribe
  fun onServerPostConnect(event: ServerPostConnectEvent) {
    val player = event.player
    disconnectOnUnexpectedError(player, {}) {
      val authSession =
        authSessionService.findSession(VelocityUniqueSessionId(player))
          ?: return@disconnectOnUnexpectedError
      val server = player.currentServer.orElse(null) ?: return@disconnectOnUnexpectedError
      preAuthHoldService.onServerConnected(authSession, server.serverInfo.name)
    }
  }

  /** Priority is Short.MIN_VALUE to always have the final say */
  @Subscribe(priority = Short.MIN_VALUE)
  fun onServerPreConnect(event: ServerPreConnectEvent) {
    // deny-only: a connection an earlier listener denied stays denied
    if (!event.result.isAllowed) {
      return
    }
    val player = event.player
    disconnectOnUnexpectedError(
      player,
      { event.result = ServerPreConnectEvent.ServerResult.denied() },
    ) {
      val uniqueSessionId = VelocityUniqueSessionId(player)
      val authSession = authSessionService.findSession(uniqueSessionId)

      if (authSession == null && !player.isActive) {
        // already disconnected during login (e.g. a pre-auth hold denied): Velocity still connects
        logger.debug("OnServerConnect: {} already disconnected, connection denied", player.username)
        event.result = ServerPreConnectEvent.ServerResult.denied()
        return@disconnectOnUnexpectedError
      }

      if (authSession == null) {
        logger.warn(
          "OnServerConnect: player ${player.username} tried to connect without an auth session, disconnecting the player..."
        )
        player.disconnectIfActive(
          Component.text(
            "NavAuth: user tried to connect into a server without an auth session",
            TextColors.RED,
          )
        )
        event.result = ServerPreConnectEvent.ServerResult.denied()
        return@disconnectOnUnexpectedError
      }

      if (!authSession.isAuthenticated) {
        if (authSession.state != AuthSessionState.WAITING_FOR_HANDLER) {
          logger.warn(
            "OnServerConnect: user {}:{} has bad auth state: {}",
            player.username,
            player.uniqueId,
            authSession.toString(),
          )
          player.disconnectIfActive(
            Component.text("NavAuth: bad auth state on server connect", TextColors.RED)
          )
          event.result = ServerPreConnectEvent.ServerResult.denied()
          return@disconnectOnUnexpectedError
        }

        // Velocity connects to the result's server, which an earlier listener may have changed
        val targetServer = event.result.server.orElse(event.originalServer)
        if (!generalConfig.limboServers.contains(targetServer.serverInfo.name)) {
          event.result = ServerPreConnectEvent.ServerResult.denied()
          if (player.currentServer.isPresent) {
            // already on the limbo: a command or plugin tried to move the player; stay there
            logger.info(
              "Refused to move {} (not logged in) to {}, the player stays on the limbo",
              player.username,
              targetServer.serverInfo.name,
            )
          } else {
            // the first connection did not reach the limbo: Velocity tries another server instead
            logger.warn(
              "{} (not logged in) could not reach a limbo server, Velocity tried {}, disconnecting the player",
              player.username,
              targetServer.serverInfo.name,
            )
            player.disconnectIfActive(messagesConfig.limboUnreachableError.toComponent())
          }
          return@disconnectOnUnexpectedError
        }
      }
    }
  }

  /** Priority is Short.MIN_VALUE to always have the final say */
  @Subscribe(priority = Short.MIN_VALUE)
  fun onPlayerChooseInitialServer(event: PlayerChooseInitialServerEvent) {
    val player = event.player
    disconnectOnUnexpectedError(player, { event.setInitialServer(null) }) {
      val uniqueSessionId = VelocityUniqueSessionId(event.player)
      val authSession = authSessionService.findSession(uniqueSessionId)

      if (authSession == null && !player.isActive) {
        // already disconnected during login (e.g. a pre-auth hold denied): Velocity still asks
        logger.debug(
          "PlayerChooseInitialServer: {} already disconnected, no initial server",
          player.username,
        )
        event.setInitialServer(null)
        return@disconnectOnUnexpectedError
      }

      if (authSession == null) {
        logger.warn(
          "PlayerChooseInitialServer: server tried to pick initial server for ${player.username} user without an auth session, disconnecting the player..."
        )
        player.disconnectIfActive(
          Component.text(
            "NavAuth: server tried to choose an initial server for you without an auth session",
            TextColors.RED,
          )
        )
        event.setInitialServer(null)
        return@disconnectOnUnexpectedError
      } else {
        logger.debug(
          "PlayerChooseInitialServerEvent: found auth session for user {}: {}",
          player.username,
          authSession,
        )
      }

      if (authSession.isAuthenticated) {
        setInitialServerAuthenticated(event)
      } else {
        setInitialLimboUnauthenticated(event, authSession)
      }
    }
  }

  /**
   * If server found then sets it as the initial server, if there's no initial server defined, then
   * nothing happens.
   */
  private fun setInitialServerAuthenticated(event: PlayerChooseInitialServerEvent) {
    val player = event.player
    val initialServer = serverSelectionService.getInitialServer(player)
    if (initialServer == null) {
      logger.debug(
        "PlayerChooseInitialServer: initial server not found for an authenticated user '${player.username}'"
      )
      return
    }

    logger.debug(
      "PlayerChooseInitialServer: set user '{}' initial server to '{}'",
      player.username,
      initialServer.serverInfo.name,
    )
    event.setInitialServer(initialServer)
  }

  fun setInitialLimboUnauthenticated(
    event: PlayerChooseInitialServerEvent,
    authSession: AuthSession<VelocityPlayerAdapter>,
  ) {
    val player = event.player
    if (authSession.state != AuthSessionState.WAITING_FOR_ALLOCATION) {
      logger.warn(
        "PlayerChooseInitialServerEvent: server tried to choose initial limbo for unauthenticated user {}:{} with a bad auth state: {}",
        player.username,
        player.uniqueId,
        authSession.toString(),
      )
      player.disconnectIfActive(
        Component.text(
          "NavAuth: can't choose an initial limbo with a bad auth state",
          TextColors.RED,
        )
      )
      event.setInitialServer(null)
      return
    }

    val limbo = serverSelectionService.getLimboServer(player)
    if (limbo == null) {
      logger.debug(
        "PlayerChooseInitialServerEvent: no initial limbo was found for unauthenticated user '{}'",
        player.username,
      )
      player.disconnectIfActive(
        Component.text("NavAuth: initial limbo server not found.", TextColors.RED)
      )
      event.setInitialServer(null)
      return
    }

    event.setInitialServer(limbo)
    logger.debug(
      "set user '{}' initial server to limbo server named {}",
      player.username,
      limbo.serverInfo.name,
    )

    authSession.state = AuthSessionState.WAITING_FOR_HANDLER
  }

  /**
   * Fails closed: on an exception [denyEvent] refuses what the event would allow and the player is
   * disconnected.
   */
  private fun disconnectOnUnexpectedError(
    player: Player,
    denyEvent: () -> Unit,
    block: () -> Unit,
  ) {
    try {
      block()
    } catch (e: Throwable) {
      denyEvent()
      player.disconnectIfActive(Component.text("NavAuth: internal error", TextColors.RED))
      logger.error("unexpected internal error occurred", e)
    }
  }
}
