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

import org.jetbrains.exposed.v1.core.Key
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementInterceptor
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.domain.user.UserUuid

/**
 * Collects the account changes of a database transaction and reports them to the
 * [DatabaseReadCache] once the outermost transaction commits; a rollback drops them. A transaction
 * that changes more than [MANY] accounts (an import chunk) drops every cached account instead of
 * naming each.
 */
internal class AfterCommit private constructor(private val cache: DatabaseReadCache) :
  StatementInterceptor {

  private val changes = LinkedHashMap<UserUuid, MutableSet<String>>()
  private var done = false

  override fun afterCommit(transaction: Transaction) {
    if (done) return
    done = true
    try {
      if (changes.size > MANY) {
        cache.changedAll()
      } else {
        changes.forEach { (uuid, keys) -> cache.changed(uuid, keys) }
      }
    } catch (e: Exception) {
      // the change is committed; a cache that could not be told expires on its own
      logger.warn("Could not drop cached accounts after a commit", e)
    }
  }

  override fun afterRollback(transaction: Transaction) {
    done = true
  }

  companion object {
    private const val MANY = 256
    private val logger: Logger = LoggerFactory.getLogger(AfterCommit::class.java)
    private val KEY = Key<AfterCommit>()

    /** Reports [keys] of account [uuid] once [transaction]'s outermost transaction commits. */
    fun register(
      transaction: JdbcTransaction,
      cache: DatabaseReadCache,
      uuid: UserUuid,
      keys: Collection<String>,
    ) {
      var root = transaction
      while (true) root = root.outerTransaction?.takeIf { it.db == root.db } ?: break
      val pending =
        root.getUserData(KEY)?.takeIf { !it.done }
          ?: AfterCommit(cache).also {
            root.putUserData(KEY, it)
            root.registerInterceptor(it)
          }
      pending.changes.getOrPut(uuid) { linkedSetOf() }.addAll(keys)
    }
  }
}
