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

package pl.spcode.navauth.common.application.database

import com.google.inject.Inject
import com.google.inject.Singleton
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.IntegrityCounts
import pl.spcode.navauth.common.infra.database.integrity.IntegrityPlan
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.SqlFamily

/**
 * The account check behind the startup warning and `/navauth db check|fix`. Blocking: call it off
 * Velocity's network threads.
 */
@Singleton
class DatabaseIntegrityService
@Inject
constructor(
  private val databaseManager: DatabaseManager,
  private val readCache: DatabaseReadCache,
) {

  private val logger: Logger = LoggerFactory.getLogger(DatabaseIntegrityService::class.java)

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

  /**
   * Logs a warning when the database holds rows the account check would fix, and one when cracked
   * accounts have no password NavAuth can verify. Never throws.
   */
  fun warnOnStartup() {
    try {
      val counts = counts()
      if (counts.crackedWithoutPassword > 0) {
        logger.warn(
          "The NavAuth database has {} cracked account(s) without a password NavAuth can verify: " +
            "they log in with a 2FA code alone, or nobody can log in to them. Run /navauth db " +
            "check to see them and set a password with /forcesetpassword.",
          counts.crackedWithoutPassword,
        )
      }
      if (counts.total == 0L) return
      logger.warn(
        "The NavAuth database has {} account(s) sharing a name with another account, {} sharing " +
          "a Mojang UUID, {} credentials row(s) without an account and {} credentials row(s) " +
          "with a broken password or without password and 2FA. Run /navauth db check to see " +
          "them and /navauth db fix to resolve them.",
        counts.duplicateNames,
        counts.duplicateMojangUuids,
        counts.orphanCredentials,
        counts.invalidCredentials,
      )
    } catch (e: Exception) {
      logger.warn("Could not check the NavAuth accounts in the database", e)
    }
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
