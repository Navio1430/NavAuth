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

package pl.spcode.navauth.common.migrate.migrator.navauth

import com.google.inject.Inject
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.mapper.toUser
import pl.spcode.navauth.common.infra.persistence.mapper.toUserCredentials
import pl.spcode.navauth.common.migrate.MigrationManager
import pl.spcode.navauth.common.migrate.error.MigrationException
import pl.spcode.navauth.common.migrate.error.SourceDatabaseConnectException
import pl.spcode.navauth.common.migrate.error.SourceTableNotFoundException
import pl.spcode.navauth.common.shared.PluginDirectory

class NavAuthDatabaseMigrator
@Inject
constructor(
  val migrationConfig: MigrationConfig,
  val databaseManager: DatabaseManager,
  pluginDirectory: PluginDirectory,
) : AutoCloseable {

  val logger: Logger = LoggerFactory.getLogger(NavAuthDatabaseMigrator::class.java)

  val sourceDatabaseManager = DatabaseManager(migrationConfig.sourceDatabaseConfig, pluginDirectory)

  private lateinit var sourceDatabase: Database

  private val targetDatabase: Database
    get() = databaseManager.database

  fun init() {
    try {
      sourceDatabaseManager.configureDataSource(MigrationManager.MIGRATION_SOURCE_POOL_NAME)
    } catch (e: Exception) {
      throw SourceDatabaseConnectException(e)
    }

    sourceDatabase = DatabaseManager.connectExposed(sourceDatabaseManager.dataSource)

    verifyTableExists(UsersTable)
    verifyTableExists(CredentialsTable)
  }

  /** Closes the source database's connection pool; the migration calls it when it ends. */
  override fun close() {
    sourceDatabaseManager.closeConnections()
  }

  /**
   * Copies both tables into the target in one target transaction: a failure leaves the target
   * empty, so the copy can simply run again.
   *
   * @throws MigrationException when the target already has accounts or credentials
   */
  fun migrateAll() {
    transaction(targetDatabase) {
      refuseNonEmptyTarget()
      migrateTable("navauth_users", { countRows(UsersTable) }) { offset, limit ->
        copyUsers(offset, limit)
      }
      migrateTable("navauth_credentials", { countRows(CredentialsTable) }) { offset, limit ->
        copyCredentials(offset, limit)
      }
    }
  }

  /**
   * The copy only adds rows. Into a database that players already used it would mix two account
   * sets (a name or uuid in both), so it is refused before anything is written.
   */
  private fun refuseNonEmptyTarget() {
    val hasRows =
      !UsersTable.selectAll().limit(1).empty() || !CredentialsTable.selectAll().limit(1).empty()
    if (hasRows) {
      throw MigrationException(
        "The database in database.yml already has NavAuth accounts. The NAVAUTH migration copies " +
          "only into an empty database: point database.yml at a new, empty database (or empty " +
          "navauth_users and navauth_credentials there) and run it again."
      )
    }
  }

  private fun countRows(table: Table): Long =
    transaction(sourceDatabase) { table.selectAll().count() }

  private fun verifyTableExists(table: Table) {
    try {
      transaction(sourceDatabase) { table.selectAll().limit(1).toList() }
    } catch (e: Exception) {
      throw SourceTableNotFoundException(table.tableName)
    }
  }

  private fun migrateTable(
    label: String,
    sourceCount: () -> Long,
    copyChunk: (offset: Long, limit: Long) -> Long,
  ) {
    logger.info("Migrating $label table...")
    val total = sourceCount()
    logger.info("Found $total records.")

    var offset = 0L
    while (true) {
      val migrated = copyChunk(offset, migrationConfig.chunkSize)
      if (migrated <= 0) break

      offset += migrated
      logger.info("Migrated $offset / $total records of $label table.")
    }

    logger.info("Migration of $label table finished.")
  }

  private fun copyUsers(offset: Long, limit: Long): Long {
    val users =
      transaction(sourceDatabase) {
        UsersTable.selectAll()
          .orderBy(UsersTable.uuid, SortOrder.ASC)
          .limit(limit.toInt())
          .offset(offset)
          .map { it.toUser() }
      }
    if (users.isEmpty()) return 0

    // inside migrateAll's target transaction
    UsersTable.batchInsert(users, shouldReturnGeneratedValues = false) { user ->
      this[UsersTable.uuid] = user.uuid.value
      this[UsersTable.mojangUuid] = user.mojangUuid?.value
      this[UsersTable.username] = user.username.value
      this[UsersTable.usernameLowercase] = user.username.value.lowercase()
      this[UsersTable.credentialsRequired] = user.credentialsRequired
    }

    return users.size.toLong()
  }

  private fun copyCredentials(offset: Long, limit: Long): Long {
    val credentials =
      transaction(sourceDatabase) {
        CredentialsTable.selectAll()
          .orderBy(CredentialsTable.uuid, SortOrder.ASC)
          .limit(limit.toInt())
          .offset(offset)
          .map { it.toUserCredentials() }
      }
    if (credentials.isEmpty()) return 0

    CredentialsTable.batchInsert(credentials, shouldReturnGeneratedValues = false) { row ->
      this[CredentialsTable.uuid] = row.userUuid.value
      this[CredentialsTable.passwordHash] = row.hashedPassword?.passwordHash?.value
      this[CredentialsTable.algo] = row.hashedPassword?.algo
      this[CredentialsTable.twoFactorSecret] = row.totpSecret?.value
    }

    return credentials.size.toLong()
  }
}
