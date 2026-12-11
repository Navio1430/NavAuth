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

package pl.spcode.navauth.common.infra.cache

import com.google.inject.Inject
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import pl.spcode.navauth.common.domain.credentials.CredentialsSummary
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl

/**
 * [UserCredentialsRepository] with the [DatabaseReadCache] in front: only [findSummaryByUserCached]
 * may answer from memory, and the cache keeps only that summary (no hash, no 2FA secret);
 * [findByUser], which password and 2FA checks use, always asks the database. Every write reports
 * the account after its transaction commits.
 */
class CachingUserCredentialsRepository
@Inject
constructor(
  private val delegate: UserCredentialsRepositoryImpl,
  private val database: Database,
  private val cache: DatabaseReadCache,
) : UserCredentialsRepository {

  override fun save(userCredentials: UserCredentials) =
    write(userCredentials.userUuid) { delegate.save(userCredentials) }

  override fun insert(userCredentials: UserCredentials) =
    write(userCredentials.userUuid) { delegate.insert(userCredentials) }

  override fun deleteByUser(user: User) = write(user.uuid) { delegate.deleteByUser(user) }

  override fun replacePasswordIfUnchanged(
    userUuid: UserUuid,
    expected: HashedPassword,
    newPassword: HashedPassword,
  ): Boolean {
    var changed = false
    write(userUuid) {
      changed = delegate.replacePasswordIfUnchanged(userUuid, expected, newPassword)
    }
    return changed
  }

  override fun countPasswordsByAlgorithm(): Map<HashingAlgorithm, Long> =
    delegate.countPasswordsByAlgorithm()

  private fun write(uuid: UserUuid, block: () -> Unit) {
    transaction(database) {
      block()
      AfterCommit.register(this, cache, uuid, listOf(DatabaseReadCache.credentialsKey(uuid)))
    }
  }

  override fun findByUser(user: User): UserCredentials? = delegate.findByUser(user)

  override fun findByUserUuid(userUuid: UserUuid): UserCredentials? =
    delegate.findByUserUuid(userUuid)

  override fun findSummaryByUserCached(user: User): CredentialsSummary? {
    if (!cache.enabled || TransactionManager.currentOrNull()?.db == database) {
      return delegate.findByUser(user)?.let(CredentialsSummary::of)
    }
    cache.credentials(user.uuid)?.let {
      return it.value
    }
    val ticket = cache.ticket()
    return delegate.findByUser(user)?.let(CredentialsSummary::of).also {
      cache.putCredentials(ticket, user.uuid, it)
    }
  }
}
