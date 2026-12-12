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
import java.util.UUID
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.CredentialsAction
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.PlannedCredentialsChange
import pl.spcode.navauth.common.infra.database.integrity.PlannedRename
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsBackupTable
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.mapper.toUser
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
   * empty, so the copy can simply run again. The rows a source keeps in its backup table
   * (`navauth_credentials_orphans`) are copied too, before those the copy itself moves there.
   *
   * The target enforces one account per name and per Mojang UUID and valid credentials; the source
   * may be an older database that does not. Its rows are resolved on the way exactly as the schema
   * upgrade resolves them in place ([AccountIntegrity]): the source is only read.
   *
   * @throws MigrationException when the target already has accounts or credentials
   */
  fun migrateAll() {
    val plan = sourceDatabaseManager.dataSource.connection.use { AccountIntegrity.plan(Jdbc(it)) }
    plan.changes().forEach { logger.info("The copy resolves {}", it) }
    // a source row without uuid (SQLite) cannot be copied anyway: every target needs one
    val renames = plan.renames.mapNotNull { rename -> rename.uuid?.let { it to rename } }.toMap()
    val autoLogin = plan.autoLogin.map { it.uuid }.toSet()
    val credentialChanges = plan.credentials.associateBy { it.uuid }
    val movedAt = System.currentTimeMillis()
    val sourceHasBackups =
      sourceDatabaseManager.dataSource.connection.use {
        Jdbc(it).tableExists(AccountIntegrity.BACKUP_TABLE)
      }

    transaction(targetDatabase) {
      refuseNonEmptyTarget()
      migrateTable("navauth_users", { countRows(UsersTable) }) { offset, limit ->
        copyUsers(offset, limit) { user -> resolved(user, renames, autoLogin) }
      }
      if (sourceHasBackups) {
        migrateTable(AccountIntegrity.BACKUP_TABLE, { countBackupRows() }) { offset, limit ->
          copyBackupRows(offset, limit)
        }
      }
      migrateTable("navauth_credentials", { countRows(CredentialsTable) }) { offset, limit ->
        copyCredentials(offset, limit, credentialChanges, movedAt)
      }
    }
  }

  /** [user] as the upgrade leaves it: on its placeholder name, cracked, or logging in itself. */
  private fun resolved(
    user: User,
    renames: Map<String, PlannedRename>,
    autoLogin: Set<String>,
  ): User {
    val uuid = user.uuid.value.toString()
    val rename = renames[uuid]
    var result =
      when {
        rename == null -> user
        rename.makesCracked -> User.nonPremium(user.uuid, Username(rename.to))
        else -> user.withNewUsername(Username(rename.to))
      }
    if (uuid in autoLogin) result = result.withCredentialsRequired(false)
    return result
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
        "The database in databaseConfig of config.yml already has NavAuth accounts. The NAVAUTH migration copies " +
          "only into an empty database: point databaseConfig at a new, empty database (or empty " +
          "navauth_users and navauth_credentials there) and run it again."
      )
    }
  }

  private fun countRows(table: Table): Long =
    transaction(sourceDatabase) { table.selectAll().count() }

  private fun countBackupRows(): Long =
    sourceDatabaseManager.dataSource.connection.use {
      Jdbc(it).long("SELECT COUNT(*) FROM `${AccountIntegrity.BACKUP_TABLE}`")
    }

  /** Rows of the source's backup table, oldest first, as they are. */
  private fun copyBackupRows(offset: Long, limit: Long): Long {
    val rows =
      sourceDatabaseManager.dataSource.connection.use { conn ->
        Jdbc(conn).query(
          "SELECT `uuid`, `passwordHash`, `algo`, `twoFactorSecret`, `reason`, `moved_at` " +
            "FROM `${AccountIntegrity.BACKUP_TABLE}` ORDER BY `id` LIMIT ? OFFSET ?",
          limit,
          offset,
        ) { rs ->
          Triple(
            RawCredentials(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)),
            rs.getString(5),
            rs.getLong(6),
          )
        }
      }
    if (rows.isEmpty()) return 0

    CredentialsBackupTable.batchInsert(rows, shouldReturnGeneratedValues = false) {
      (row, reason, movedAt) ->
      this[CredentialsBackupTable.uuid] = row.uuid
      this[CredentialsBackupTable.passwordHash] = row.passwordHash
      this[CredentialsBackupTable.algo] = row.algo
      this[CredentialsBackupTable.twoFactorSecret] = row.twoFactorSecret
      this[CredentialsBackupTable.reason] = reason
      this[CredentialsBackupTable.movedAt] = movedAt
    }
    return rows.size.toLong()
  }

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

  private fun copyUsers(offset: Long, limit: Long, resolve: (User) -> User): Long {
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
    UsersTable.batchInsert(users.map(resolve), shouldReturnGeneratedValues = false) { user ->
      this[UsersTable.uuid] = user.uuid.value
      this[UsersTable.mojangUuid] = user.mojangUuid?.value
      this[UsersTable.username] = user.username.value
      this[UsersTable.usernameLowercase] = user.username.value.lowercase()
      this[UsersTable.credentialsRequired] = user.credentialsRequired
    }

    return users.size.toLong()
  }

  /** A credentials row as stored, read with plain SQL: an older source may hold any value. */
  private data class RawCredentials(
    val uuid: String?,
    val passwordHash: String?,
    val algo: String?,
    val twoFactorSecret: String?,
  ) {
    /** Never the hash or the 2FA secret: this may end up in a log or an exception message. */
    override fun toString(): String = "RawCredentials(uuid=$uuid)"
  }

  private fun copyCredentials(
    offset: Long,
    limit: Long,
    changes: Map<String?, PlannedCredentialsChange>,
    movedAt: Long,
  ): Long {
    val rows =
      sourceDatabaseManager.dataSource.connection.use { conn ->
        Jdbc(conn).query(
          "SELECT `uuid`, `passwordHash`, `algo`, `twoFactorSecret` FROM `navauth_credentials` " +
            "ORDER BY `uuid` LIMIT ? OFFSET ?",
          limit,
          offset,
        ) { rs ->
          RawCredentials(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))
        }
      }
    if (rows.isEmpty()) return 0

    val kept = mutableListOf<RawCredentials>()
    val backups = mutableListOf<Pair<RawCredentials, String>>()
    rows.forEach { row ->
      val change = changes[row.uuid]
      if (change != null) backups += row to change.problem.reason
      when (change?.action) {
        null -> kept += row
        CredentialsAction.REMOVE -> Unit
        CredentialsAction.CLEAR_PASSWORD -> kept += row.copy(passwordHash = null)
        CredentialsAction.CLEAR_ALGORITHM -> kept += row.copy(algo = null)
      }
    }

    CredentialsTable.batchInsert(kept, shouldReturnGeneratedValues = false) { row ->
      this[CredentialsTable.uuid] = UUID.fromString(row.uuid)
      this[CredentialsTable.passwordHash] = row.passwordHash
      this[CredentialsTable.algo] = row.algo?.let { HashingAlgorithm.valueOf(it) }
      this[CredentialsTable.twoFactorSecret] = row.twoFactorSecret
    }
    CredentialsBackupTable.batchInsert(backups, shouldReturnGeneratedValues = false) { (row, reason)
      ->
      this[CredentialsBackupTable.uuid] = row.uuid
      this[CredentialsBackupTable.passwordHash] = row.passwordHash
      this[CredentialsBackupTable.algo] = row.algo
      this[CredentialsBackupTable.twoFactorSecret] = row.twoFactorSecret
      this[CredentialsBackupTable.reason] = reason
      this[CredentialsBackupTable.movedAt] = movedAt
    }

    return rows.size.toLong()
  }
}
