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

import com.google.inject.Inject
import com.google.inject.Singleton
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.IntegrityCounts
import pl.spcode.navauth.common.infra.database.integrity.IntegrityPlan
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.SqlFamily

/**
 * Test helper: the account cleanup ([AccountIntegrity]) on its own transaction, as version 4 runs
 * it inside the migration. Lets the tests count, plan and fix rows on any schema version.
 */
@Singleton
class DatabaseIntegrityService
@Inject
constructor(
  private val databaseManager: DatabaseManager,
  private val readCache: DatabaseReadCache,
) {

  fun counts(): IntegrityCounts = inTransaction(commit = false) { AccountIntegrity.counts(it) }

  /** What a fix would change; changes nothing. */
  fun plan(): IntegrityPlan = inTransaction(commit = false) { AccountIntegrity.plan(it) }

  /**
   * Plans and applies the fix in one transaction, then drops every cached account on every proxy
   * (the fix writes past the repositories).
   *
   * @return the plan that was applied
   */
  @Synchronized
  fun fix(): IntegrityPlan {
    val plan =
      inTransaction(commit = true) { jdbc ->
        if (jdbc.family == SqlFamily.SQLITE) {
          // takes SQLite's write lock before the plan reads: a transaction that read first fails at
          // once (SQLITE_BUSY) when it writes while another connection writes; this one waits
          jdbc.update(
            "UPDATE `navauth_users` SET `credentials_required` = `credentials_required` WHERE 1 = 0"
          )
        }
        AccountIntegrity.plan(jdbc).also { AccountIntegrity.apply(jdbc, it) }
      }
    if (!plan.isEmpty) {
      readCache.changedAll()
    }
    return plan
  }

  private fun <T> inTransaction(commit: Boolean, block: (Jdbc) -> T): T =
    databaseManager.dataSource.connection.use { connection ->
      connection.autoCommit = false
      try {
        val result = block(Jdbc(connection))
        if (commit) connection.commit() else connection.rollback()
        result
      } catch (e: Throwable) {
        connection.rollback()
        throw e
      } finally {
        connection.autoCommit = true
      }
    }
}
