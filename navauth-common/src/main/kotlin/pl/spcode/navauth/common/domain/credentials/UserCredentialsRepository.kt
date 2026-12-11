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
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.HashedPassword

interface UserCredentialsRepository {

  fun save(userCredentials: UserCredentials)

  /**
   * Stores new credentials; fails when credentials with the same uuid exist, which stay unchanged.
   */
  fun insert(userCredentials: UserCredentials)

  fun findByUser(user: User): UserCredentials?

  fun deleteByUser(user: User)

  /**
   * Replaces the password of [userUuid] with [newPassword] only while the stored password is still
   * [expected] (same hash and algorithm), in one statement; the 2FA secret stays.
   *
   * @return whether a row was changed (false: the password was changed or removed meanwhile)
   */
  fun replacePasswordIfUnchanged(
    userUuid: UserUuid,
    expected: HashedPassword,
    newPassword: HashedPassword,
  ): Boolean

  /** The number of stored passwords per hashing algorithm; algorithms without one are left out. */
  fun countPasswordsByAlgorithm(): Map<HashingAlgorithm, Long>
}
