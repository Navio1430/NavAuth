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

package pl.spcode.navauth.common.domain.credentials

import pl.spcode.navauth.common.domain.user.User

interface UserCredentialsRepository {

  fun save(userCredentials: UserCredentials)

  /**
   * Stores new credentials; fails when credentials with the same uuid exist, which stay unchanged.
   */
  fun insert(userCredentials: UserCredentials)

  fun findByUser(user: User): UserCredentials?

  /**
   * Like [findByUser], but may answer from the proxy's read cache. Only for reads no security
   * decision rests on (a password or 2FA check always reads the database).
   */
  fun findByUserCached(user: User): UserCredentials? = findByUser(user)

  fun deleteByUser(user: User)
}
