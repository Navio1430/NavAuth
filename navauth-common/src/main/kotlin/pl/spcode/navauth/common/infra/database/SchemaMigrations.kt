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

package pl.spcode.navauth.common.infra.database

import javax.sql.DataSource
import org.flywaydb.core.Flyway
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.PendingDatabaseChanges
import pl.spcode.navauth.common.infra.database.migration.V004SchemaConstraints

/**
 * Brings a NavAuth schema to the newest version with Flyway. Both the plugin ([DatabaseManager])
 * and the tests run migrations through here, so the tests exercise the production setup.
 *
 * Baseline rules (Flyway history table missing):
 * - `navauth_users` exists: an install created before Flyway (OrmLite). Its tables match V001, so
 *   it is baselined at version 1 and V001 is skipped.
 * - otherwise: a fresh install. The schema may be empty or shared with other plugins' tables, so it
 *   is baselined at version 0 and V001 creates the NavAuth tables.
 *
 * Versions: SQL scripts in `migration/<dialect>/`, plus Java migrations registered in [flyway]
 * (V004). A new version must be higher than every released one: Flyway refuses to start on a
 * database that has a higher version applied and a lower one missing.
 */
object SchemaMigrations {

  const val HISTORY_TABLE = "navauth_flyway_schema_history"

  /** Present in every NavAuth schema since the first release; marks a pre-Flyway install. */
  private const val LEGACY_MARKER_TABLE = "navauth_users"

  /**
   * Migrations that may run again after a start that stopped in the middle of them: MySQL, MariaDB
   * and H2 commit every DDL statement, so Flyway records such a migration as failed and refuses to
   * start until its row is removed. These check what exists before each step.
   */
  private val RESUMABLE_VERSIONS = listOf("3", "4")

  /**
   * Tables NavAuth cannot start without. Checked before migrating an existing install and after.
   */
  private val REQUIRED_TABLES = listOf("navauth_users", "navauth_credentials")

  private val logger: Logger = LoggerFactory.getLogger(SchemaMigrations::class.java)

  /**
   * @param target the version to stop at; null (the plugin) migrates to the newest. Tests use it to
   *   build the schema of an older release.
   * @param approval the admin's approval of the rows version 4 changes; the plugin always passes
   *   it. Null (tests): version 4 changes them without asking.
   * @throws DatabaseChangesNotApprovedException when version 4 is pending and would change rows the
   *   admin has not approved; the schema is then at version 3 at most and no row has changed
   */
  fun migrate(
    dataSource: DataSource,
    driverType: DatabaseDriverType,
    target: String? = null,
    approval: PendingDatabaseChanges? = null,
  ) {
    val location = "classpath:migration/${driverType.migrationDir}"
    val legacyInstall = tableExists(dataSource, LEGACY_MARKER_TABLE)
    val baseline = if (legacyInstall) "1" else "0"
    logger.info("Running database migrations from {}", location)
    // every NavAuth schema has both tables: with one of them, migrating the other one's data would
    // only stop half way
    if (legacyInstall) checkRequiredTables(dataSource)
    resumeFailedMigrations(dataSource)

    // version 4 changes existing rows: the admin approves them first, once, before it runs
    var approvedPlan: String? = null
    if (approval != null && target == null) {
      val current = flyway(dataSource, driverType, baseline).info().current()?.version
      if (current == null || current < V004SchemaConstraints.VERSION) {
        flyway(dataSource, driverType, baseline, "3").migrate()
        val plan = readOnly(dataSource) { AccountIntegrity.plan(it) }
        approval.requireApproval(plan)
        approvedPlan = PendingDatabaseChanges.planId(plan)
      } else {
        approval.discardStale()
      }
    }

    val result = flyway(dataSource, driverType, baseline, target, approvedPlan).migrate()
    if (approvedPlan != null) approval?.applied()
    logger.info(
      "Database schema is at version {} ({} migration(s) applied)",
      result.targetSchemaVersion ?: result.initialSchemaVersion,
      result.migrationsExecuted,
    )

    checkRequiredTables(dataSource)
  }

  private fun checkRequiredTables(dataSource: DataSource) {
    val missing = REQUIRED_TABLES.filterNot { tableExists(dataSource, it) }
    check(missing.isEmpty()) {
      "NavAuth tables $missing are missing. " +
        "The schema history table '$HISTORY_TABLE' does not match the tables in this database. " +
        "Restore the database from a backup or contact NavAuth developers."
    }
  }

  /**
   * Removes the history rows of [RESUMABLE_VERSIONS] that Flyway recorded as failed, so they run
   * again. Other failed rows stay: Flyway then refuses to start, as it should.
   */
  private fun resumeFailedMigrations(dataSource: DataSource) {
    if (!tableExists(dataSource, HISTORY_TABLE)) return
    dataSource.connection.use { conn ->
      // Flyway creates the history table with quoted lower-case names on every database
      val q = conn.metaData.identifierQuoteString.trim()
      RESUMABLE_VERSIONS.forEach { version ->
        val removed =
          conn
            .prepareStatement(
              "DELETE FROM $q$HISTORY_TABLE$q WHERE ${q}version$q = ? AND ${q}success$q = ?"
            )
            .use { stmt ->
              stmt.setString(1, version)
              stmt.setBoolean(2, false)
              stmt.executeUpdate()
            }
        if (removed > 0) {
          logger.warn(
            "A previous start stopped in the middle of database migration {}; it runs again now",
            version,
          )
        }
      }
      if (!conn.autoCommit) conn.commit()
    }
  }

  /** The version recorded in the schema history table, or null before the first migration. */
  fun schemaVersion(dataSource: DataSource, driverType: DatabaseDriverType): String? =
    flyway(dataSource, driverType, "0").info().current()?.version?.version

  /** Runs [block] in a transaction that is rolled back: it reads only. */
  private fun <T> readOnly(dataSource: DataSource, block: (Jdbc) -> T): T =
    dataSource.connection.use { connection ->
      connection.autoCommit = false
      try {
        block(Jdbc(connection))
      } finally {
        connection.rollback()
        connection.autoCommit = true
      }
    }

  /**
   * @param approvedPlan the [PendingDatabaseChanges.planId] the admin approved: version 4 stops
   *   when the rows it would change differ from it
   */
  private fun flyway(
    dataSource: DataSource,
    driverType: DatabaseDriverType,
    baselineVersion: String,
    target: String? = null,
    approvedPlan: String? = null,
  ) =
    // Flyway's default (context) class loader on Velocity misses its plugins and our scripts
    Flyway.configure(SchemaMigrations::class.java.classLoader)
      .dataSource(dataSource)
      .locations("classpath:migration/${driverType.migrationDir}")
      .table(HISTORY_TABLE)
      .sqlMigrationSeparator("_")
      .baselineOnMigrate(true)
      .baselineVersion(baselineVersion)
      .javaMigrations(V004SchemaConstraints(approvedPlan))
      .apply { if (target != null) target(target) }
      .load()

  /**
   * Looks the table up in the connection's current catalog and schema. Unquoted identifiers are
   * stored upper case by some databases, so both spellings are checked.
   */
  fun tableExists(dataSource: DataSource, table: String): Boolean =
    dataSource.connection.use { conn ->
      val meta = conn.metaData
      val schema = runCatching { conn.schema }.getOrNull()
      listOf(table, table.uppercase()).distinct().any { name ->
        meta.getTables(conn.catalog, schema, name, null).use { it.next() }
      }
    }
}
