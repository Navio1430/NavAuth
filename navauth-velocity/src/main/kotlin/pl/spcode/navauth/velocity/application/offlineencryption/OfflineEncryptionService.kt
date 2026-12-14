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

package pl.spcode.navauth.velocity.application.offlineencryption

import com.eternalcode.multification.notice.Notice
import com.google.inject.Inject
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.Player
import io.netty.channel.Channel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.application.auth.handshake.AuthHandshakeSessionService
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.velocity.extension.PlayerDisconnectExtension.Companion.disconnectIfActive
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion
import pl.spcode.navauth.velocity.infra.offlineencryption.ExchangeResult
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionExchange
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionRuntime
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineKeyExchange
import pl.spcode.navauth.velocity.multification.BlankNotices

/**
 * Offline encryption: cracked connections of clients that can do it are encrypted without Mojang
 * before the login completes, and every player is told on join whether their connection is
 * encrypted. The encryption never says who a player is: nothing in NavAuth's login reads it.
 */
@Singleton
class OfflineEncryptionService
@Inject
constructor(
  private val runtime: OfflineEncryptionRuntime,
  private val handshakes: AuthHandshakeSessionService,
  private val messagesConfig: MessagesConfig,
) {

  private val logger: Logger = LoggerFactory.getLogger(OfflineEncryptionService::class.java)

  /** Reasons already logged for an exchange that did not start, so each is logged once. */
  private val loggedNotSentReasons = ConcurrentHashMap.newKeySet<String>()

  /**
   * Encrypts [player]'s connection when the policy asks for it, during Velocity's
   * PermissionsSetupEvent (the login waits for the returned future; Velocity writes nothing to the
   * client meanwhile). Returns `null` when there is nothing to wait for. The future always
   * completes normally: encrypted, unencrypted as before, or the player disconnected.
   */
  fun encryptBeforeLoginCompletes(player: Player): CompletableFuture<Void?>? {
    val internals = runtime.internals ?: return null
    val keys = runtime.keys ?: return null
    val connection = internals.connectionOf(player) ?: return null
    val channel = internals.channelOf(connection)
    val protocol = player.protocolVersion.protocol
    val handshake = handshakes.findSession(VelocityUniqueSessionId(player))
    val clientVersion =
      try {
        runtime.clientVersionProbe.clientVersion(channel, protocol)
      } catch (e: Throwable) {
        ClientVersion.Unknown("version check failed: $e")
      }
    val decision =
      OfflineEncryptionPolicy.decide(
        player.isOnlineMode,
        handshake?.requestedEncryptionType,
        protocol,
        clientVersion,
        runtime.keyExchange != null,
      )
    if (decision is OfflineEncryptionPolicy.Decision.Skip) {
      logger.debug(
        "No offline encryption for {} (protocol {}): {}",
        player.username,
        protocol,
        decision.reason,
      )
      return null
    }

    val exchange =
      when ((decision as OfflineEncryptionPolicy.Decision.Ask).exchange) {
        OfflineEncryptionPolicy.Exchange.RSA ->
          OfflineEncryptionExchange(
            internals,
            connection,
            channel,
            keys.current(),
            runtime.random,
            runtime.timeout,
          )
        OfflineEncryptionPolicy.Exchange.KEY_EXCHANGE ->
          OfflineKeyExchange(
            internals,
            runtime.keyExchange ?: return null,
            connection,
            channel,
            // the name of the Login Start packet (PreLogin), which the client's keys are made with
            handshake?.connUsername ?: return null,
            protocol,
            runtime.random,
            runtime.timeout,
          )
      }
    channel.eventLoop().execute(exchange::start)
    return exchange.result.thenCompose { end(player, channel, protocol, it) }
  }

  private fun end(
    player: Player,
    channel: Channel,
    protocol: Int,
    result: ExchangeResult,
  ): CompletableFuture<Void?> =
    try {
      when (result) {
        ExchangeResult.Encrypted -> {
          logger.debug("Offline encryption: the connection of {} is encrypted", player.username)
          DONE
        }
        ExchangeResult.Closed -> DONE
        is ExchangeResult.NotSent -> {
          if (loggedNotSentReasons.add(result.reason)) {
            logger.warn(
              "No offline encryption for {}: {}; such players join unencrypted (logged once)",
              player.username,
              result.reason,
              result.cause,
            )
          }
          DONE
        }
        is ExchangeResult.Failed -> {
          logger.info(
            "Offline encryption failed for {} (protocol {}): {}",
            player.username,
            protocol,
            result.reason,
          )
          if (result.cause != null) {
            logger.warn(
              "Offline encryption of {} failed with an error",
              player.username,
              result.cause,
            )
          }
          disconnect(player, channel)
        }
      }
    } catch (e: Throwable) {
      logger.error("Unexpected error after the offline encryption of {}", player.username, e)
      if (result !is ExchangeResult.NotSent) channel.close()
      DONE
    }

  /** The client has switched (or is switching) its cipher: this connection cannot go on. */
  private fun disconnect(player: Player, channel: Channel): CompletableFuture<Void?> {
    player.disconnectIfActive(messagesConfig.offlineEncryptionFailedKickMessage.toComponent())
    if (!player.isActive) channel.close()
    val closed = CompletableFuture<Void?>()
    channel.closeFuture().addListener { closed.complete(null) }
    return closed
  }

  /**
   * Whether [player]'s connection is encrypted: Velocity's cipher is on it (premium players, and
   * cracked players NavAuth encrypted). Information only; never use it to decide who a player is.
   */
  fun isConnectionEncrypted(player: Player): Boolean {
    val internals = runtime.internals ?: return player.isOnlineMode
    return try {
      val connection = internals.connectionOf(player) ?: return player.isOnlineMode
      internals.channelOf(connection).pipeline().get(internals.cipherDecoderName) != null
    } catch (e: Throwable) {
      player.isOnlineMode
    }
  }

  /**
   * The notice [player] gets when they join (their first server), or `null`: offline encryption is
   * off, or the admin left the notice empty.
   */
  fun joinNotice(player: Player): Notice? {
    if (!runtime.enabled) return null
    val notices = messagesConfig.multification
    val notice =
      if (isConnectionEncrypted(player)) notices.connectionEncryptedInfo
      else notices.connectionNotEncryptedInfo
    return notice.takeUnless(BlankNotices::isBlank)
  }

  private companion object {
    val DONE: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
  }
}
