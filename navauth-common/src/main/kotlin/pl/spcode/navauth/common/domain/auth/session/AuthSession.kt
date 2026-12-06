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

package pl.spcode.navauth.common.domain.auth.session

import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.api.event.NavAuthEventBus
import pl.spcode.navauth.common.domain.event.UserAuthenticatedEventInternal
import pl.spcode.navauth.common.domain.player.PlayerAdapter
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal

abstract class AuthSession<T : PlayerAdapter>(val playerAdapter: T, val eventBus: NavAuthEventBus) {

  abstract fun getSessionType(): AuthSessionType

  /** Invoked when session is invalidated by an auth service */
  open fun onInvalidate() {}

  /** Invoked after session is authenticated */
  protected open fun onAuthenticated() {}

  /**
   * Starts the session: login and registration start their time limit and prompts, auto-login
   * authenticates. Called once: right away when no plugin holds the session, otherwise when its
   * pre-auth holds ([preAuthHolds]) were released. Does nothing by default.
   */
  open fun start() {}

  /** Holds of other plugins on this session; null until NavAuth posted the pre-auth event. */
  @Volatile var preAuthHolds: PreAuthHolds<*>? = null

  /**
   * True while the pre-auth event is posted and while another plugin holds this session: NavAuth
   * stays silent and refuses /login, /2fa and /register.
   */
  val isHeld: Boolean
    get() = preAuthHolds?.isHeld == true

  var state: AuthSessionState = AuthSessionState.WAITING_FOR_ALLOCATION

  @Volatile
  var isAuthenticated: Boolean = false
    private set

  /** True once the auth service has closed this session. */
  @Volatile
  var isInvalidated: Boolean = false
    private set

  /** Marks the session as closed; called by the auth service before [onInvalidate]. */
  fun markInvalidated() {
    isInvalidated = true
    preAuthHolds?.close()
  }

  fun authenticate() {
    if (!playerAdapter.isOnline()) return
    isAuthenticated = true
    state = AuthSessionState.AUTHENTICATED
    eventBus as NavAuthEventBusInternal
    eventBus.post(UserAuthenticatedEventInternal(playerAdapter, getSessionType()))
    onAuthenticated()
  }
}
