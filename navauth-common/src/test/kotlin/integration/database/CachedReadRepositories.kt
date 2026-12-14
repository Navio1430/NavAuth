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

package integration.database

import pl.spcode.navauth.common.domain.credentials.CredentialsSummary
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.cache.CachingUserCredentialsRepository
import pl.spcode.navauth.common.infra.cache.CachingUserRepository

/**
 * The caching repository whose finders answer from the read cache wherever one may: every
 * repository test then also checks that each write drops what it changed.
 */
class CachedReadUserRepository(private val caching: CachingUserRepository) :
  UserRepository by caching {

  override fun findByUsernameIgnoreCase(username: String): User? =
    caching.findByUsernameIgnoreCaseCached(username).value

  override fun findByUserUuid(uuid: UserUuid): User? = caching.findByUserUuidCached(uuid).value
}

/** The cache keeps only summaries of credentials: each read checks the cached summary as well. */
class CachedReadUserCredentialsRepository(private val caching: CachingUserCredentialsRepository) :
  UserCredentialsRepository by caching {

  override fun findByUser(user: User): UserCredentials? {
    val summary = caching.findSummaryByUserCached(user)
    val credentials = caching.findByUser(user)
    check(summary == credentials?.let(CredentialsSummary::of)) {
      "cached summary $summary differs from the database"
    }
    return credentials
  }
}
