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

package pl.spcode.navauth.common.migrate

import com.google.inject.Inject
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache

class MigrationManager
@Inject
constructor(
  private val migrationConfig: MigrationConfig,
  val migratorFactory: MigratorFactory,
  private val readCache: DatabaseReadCache? = null,
) {

  @Volatile
  var isMigrating: Boolean = false
    private set

  private val logger: Logger = LoggerFactory.getLogger(MigrationManager::class.java)

  companion object {
    const val MIGRATION_SOURCE_POOL_NAME = "NavAuth-migration-pool"
  }

  fun startMigration() {
    if (isMigrating) {
      throw IllegalStateException("Migration is already in progress")
    }

    isMigrating = true
    try {
      when (migrationConfig.originPluginType) {
        MigrationOriginPluginType.NAVAUTH -> startDatabaseMigration()
        else -> startPluginMigration()
      }
    } catch (e: Exception) {
      logger.error("Migration failed", e)
      throw e
    } finally {
      isMigrating = false
      // a migrator may write past the read cache: no proxy keeps a copy from before
      runCatching { readCache?.changedAll() }
        .onFailure { logger.warn("Could not clear the database cache after the migration", it) }
    }
  }

  fun startDatabaseMigration() {
    // closes the source connection pool when the migration ends, also after a failure
    migratorFactory.getNavAuthMigrator().use { migrator ->
      migrator.init()

      logger.info("Starting migration of whole database.")
      migrator.migrateAll()
      logger.info("Migration finished.")
    }
  }

  fun startPluginMigration() {
    // closes the source connection pool when the migration ends, also after a failure
    migratorFactory.getMigrator(migrationConfig.originPluginType).use { migrator ->
      migrator.init()
      val total = migrator.getSourceUsersCount()
      logger.info("Starting migration of $total users")

      // the offset counts source rows read (imported or skipped), never rows written
      var offset = 0L
      var migrated = 0L
      var skipped = 0L
      while (true) {
        val chunk = migrator.migrateNext(offset, migrationConfig.chunkSize)
        if (chunk.read <= 0) break

        offset += chunk.read
        migrated += chunk.migrated
        skipped += chunk.skipped
        logger.info("Processed $offset / $total users ($migrated imported, $skipped skipped)")
      }

      logger.info(
        "Migration finished: $offset users read, $migrated imported, $skipped skipped" +
          if (skipped > 0) " (each skipped user is listed above with the reason)" else ""
      )
    }
  }
}
