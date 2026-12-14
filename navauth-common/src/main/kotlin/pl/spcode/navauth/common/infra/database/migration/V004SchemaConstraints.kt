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

package pl.spcode.navauth.common.infra.database.migration

import org.flywaydb.core.api.MigrationVersion
import org.flywaydb.core.api.migration.Context
import org.flywaydb.core.api.migration.JavaMigration
import pl.spcode.navauth.common.infra.database.integrity.DatabaseChangesNotApprovedException
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.PendingDatabaseChanges
import pl.spcode.navauth.common.infra.database.integrity.SchemaConstraints

/**
 * Version 4, every dialect: resolves the rows that break the constraints, then adds them
 * ([SchemaConstraints]). Code rather than SQL because the cleanup reads the data and SQLite needs a
 * table rebuild. `SchemaMigrations` registers it with Flyway (no class scanning, which relocation
 * in the shaded jar would break).
 *
 * Released: never change what it does. Flyway compares [getChecksum] and [getDescription] with the
 * schema history and refuses to start when they differ.
 */
class V004SchemaConstraints(
  /**
   * The plan the admin approved ([PendingDatabaseChanges]); null applies any plan (tests, or a
   * database built by them).
   */
  private val approvedPlan: String? = null
) : JavaMigration {

  override fun getVersion(): MigrationVersion = VERSION

  override fun getDescription(): String = "schema constraints"

  override fun getChecksum(): Int = 4_000_002

  /** PostgreSQL and SQLite run it as one transaction; the others commit every DDL statement. */
  override fun canExecuteInTransaction(): Boolean = true

  override fun migrate(context: Context) {
    SchemaConstraints.apply(Jdbc(context.connection)) { plan ->
      if (approvedPlan != null && PendingDatabaseChanges.planId(plan) != approvedPlan) {
        // another proxy changed accounts between the approval check and this migration
        throw DatabaseChangesNotApprovedException(
          "The NavAuth database changed while its approved changes were being applied; nothing " +
            "was changed. Start the proxy again to review the changes needed now."
        )
      }
    }
  }

  companion object {
    val VERSION: MigrationVersion = MigrationVersion.fromVersion("4")
  }
}
