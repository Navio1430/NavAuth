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

package pl.spcode.navauth.common.application.auth.handshake

import com.google.common.base.Ticker
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.inject.Singleton
import java.time.Duration
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.application.auth.username.UsernameResResult
import pl.spcode.navauth.common.domain.auth.UniqueSessionId
import pl.spcode.navauth.common.domain.auth.handshake.AuthHandshakeSession
import pl.spcode.navauth.common.domain.user.User

/**
 * Handshake sessions live from PreLogin until PostLogin and expire [SESSION_TTL] after they were
 * created; a connection whose session expired is denied at `LoginEvent`.
 *
 * @param ticker time source of the expiry; the system ticker unless a test replaces it
 */
@Singleton
class AuthHandshakeSessionService(ticker: Ticker = Ticker.systemTicker()) {

  companion object {
    val SESSION_TTL: Duration = Duration.ofSeconds(15)
  }

  private val logger: Logger = LoggerFactory.getLogger(AuthHandshakeSessionService::class.java)

  private val sessionsCache: Cache<UniqueSessionId, AuthHandshakeSession> =
    CacheBuilder.newBuilder().ticker(ticker).expireAfterWrite(SESSION_TTL).build()

  /**
   * @param sessionId id which must be unique for each connection of using the same user data at the
   *   same time (e.g., socket port)
   * @param existingUser user who already exists in the database
   * @param connUsername username who made the initial connection
   * @param state current state of the handshake session
   */
  fun createSession(
    sessionId: UniqueSessionId,
    existingUser: User?,
    connUsername: String,
    usernameResResult: UsernameResResult,
    existingUserFromCache: Boolean = false,
  ): AuthHandshakeSession {
    require(usernameResResult is UsernameResResult.Success) {
      "username resolution must succeed to create handshake auth session"
    }

    val session =
      AuthHandshakeSession(
        existingUser,
        connUsername,
        usernameResResult.requestedEncryption,
        usernameResResult.postResolutionState,
        existingUserFromCache,
      )
    sessionsCache.put(sessionId, session)
    logger.debug(
      "created auth handshake session (id='{}') for user {}: {}",
      sessionId,
      connUsername,
      session,
    )
    return session
  }

  fun findSession(sessionId: UniqueSessionId): AuthHandshakeSession? {
    return sessionsCache.getIfPresent(sessionId)
  }

  fun closeSession(sessionId: UniqueSessionId) {
    logger.debug("invalidated auth handshake session with id {}", sessionId.id)
    sessionsCache.invalidate(sessionId)
  }
}
