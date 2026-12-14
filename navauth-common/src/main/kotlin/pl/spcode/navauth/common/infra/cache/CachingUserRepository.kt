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
import pl.spcode.navauth.common.domain.common.CachedRead
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl

/**
 * [UserRepository] with the [DatabaseReadCache] in front: the `...Cached` reads may answer from
 * memory, the other reads always ask the database (and refresh the cache). Every write reports the
 * account to the cache after its transaction commits, also when the cache is off, so that other
 * proxies drop their copy.
 */
class CachingUserRepository
@Inject
constructor(
  private val delegate: UserRepositoryImpl,
  private val database: Database,
  private val cache: DatabaseReadCache,
) : UserRepository {

  override fun update(user: User) = write(user) { delegate.update(user) }

  override fun insert(user: User) = write(user) { delegate.insert(user) }

  private fun write(user: User, block: () -> Unit) {
    transaction(database) {
      block()
      // the keys it has now; the old ones are dropped with the cached row on every proxy
      AfterCommit.register(this, cache, user.uuid, DatabaseReadCache.keysOf(user))
    }
  }

  override fun findByExactUsername(username: String): User? = delegate.findByExactUsername(username)

  override fun findByMojangUuid(uuid: MojangId): User? = delegate.findByMojangUuid(uuid)

  override fun findByUsernameIgnoreCase(username: String): User? =
    read(DatabaseReadCache.nameKey(username)) { delegate.findByUsernameIgnoreCase(username) }

  override fun findByUserUuid(uuid: UserUuid): User? =
    read(DatabaseReadCache.uuidKey(uuid)) { delegate.findByUserUuid(uuid) }

  override fun findByUsernameIgnoreCaseCached(username: String): CachedRead<User?> =
    cachedRead(DatabaseReadCache.nameKey(username)) { delegate.findByUsernameIgnoreCase(username) }

  override fun findByUserUuidCached(uuid: UserUuid): CachedRead<User?> =
    cachedRead(DatabaseReadCache.uuidKey(uuid)) { delegate.findByUserUuid(uuid) }

  override fun forgetCached(user: User) {
    cache.invalidateUser(user.uuid, DatabaseReadCache.keysOf(user))
  }

  private fun cachedRead(key: String, query: () -> User?): CachedRead<User?> {
    if (!inTransaction()) {
      cache.user(key)?.let {
        return CachedRead(it.value, true)
      }
    }
    return CachedRead(read(key, query), false)
  }

  /** Asks the database; outside a transaction the answer refreshes the cache. */
  private fun read(key: String, query: () -> User?): User? {
    // inside a transaction the row may be uncommitted: never cached
    if (!cache.enabled || inTransaction()) return query()
    val ticket = cache.ticket()
    return query().also { cache.putUser(ticket, key, it) }
  }

  private fun inTransaction(): Boolean = TransactionManager.currentOrNull()?.db == database
}
