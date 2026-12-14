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

package pl.spcode.navauth.common.domain.user

import pl.spcode.navauth.common.domain.common.CachedRead

interface UserRepository {
  /**
   * Changes the stored account that has [user]'s uuid to [user]. Never creates an account.
   *
   * @throws IllegalStateException when no account has that uuid
   * @throws pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException when another
   *   account holds the name in any letter case
   * @throws pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException when
   *   another account holds the Mojang UUID
   */
  fun update(user: User)

  /**
   * Stores a new user; fails when a user with the same uuid exists, which stays unchanged.
   *
   * @throws pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException when another
   *   account holds the name in any letter case
   * @throws pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException when
   *   another account holds the Mojang UUID
   */
  fun insert(user: User)

  fun findByExactUsername(username: String): User?

  fun findByUsernameIgnoreCase(username: String): User?

  fun findByMojangUuid(uuid: MojangId): User?

  fun findByUserUuid(uuid: UserUuid): User?

  /**
   * Like [findByUsernameIgnoreCase], but may answer from the proxy's read cache. Only for reads no
   * security decision rests on; the plain finders always ask the database.
   */
  fun findByUsernameIgnoreCaseCached(username: String): CachedRead<User?> =
    CachedRead(findByUsernameIgnoreCase(username), false)

  /** Like [findByUserUuid], but may answer from the proxy's read cache (see above). */
  fun findByUserUuidCached(uuid: UserUuid): CachedRead<User?> =
    CachedRead(findByUserUuid(uuid), false)

  /** Drops this proxy's cached copy of [user], which turned out to be stale. */
  fun forgetCached(user: User) {}
}
