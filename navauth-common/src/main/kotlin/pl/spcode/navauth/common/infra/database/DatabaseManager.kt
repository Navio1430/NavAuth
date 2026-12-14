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

import com.google.inject.Inject
import com.google.inject.Singleton
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource
import org.jetbrains.exposed.v1.core.DatabaseConfig as ExposedDatabaseConfig
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.jdbc.Database
import pl.spcode.navauth.common.infra.database.integrity.PendingDatabaseChanges
import pl.spcode.navauth.common.shared.PluginDirectory

@Singleton
class DatabaseManager
@Inject
constructor(val config: DatabaseConfig, val pluginDirectory: PluginDirectory) {

  val dataSource: HikariDataSource = HikariDataSource()

  lateinit var database: Database
    private set

  /**
   * Sets up the connection pool for [config]; no connection is opened yet (the pool opens them on
   * first use, e.g. in [migrate]).
   */
  fun configureDataSource(poolName: String = "NavAuth-pool") {
    dataSource.poolName = poolName

    if (
      config.driverType == DatabaseDriverType.MYSQL ||
        config.driverType == DatabaseDriverType.MARIADB
    ) {
      // Settings of the MySQL driver (Connector/J) only: no other driver knows these names, and
      // PostgreSQL's driver caches prepared statements on its own. MARIADB uses the same driver,
      // and a MariaDB server may also be configured as MYSQL, so both driver types get them.
      // Prepared statement cache, as HikariCP recommends for this driver:
      dataSource.addDataSourceProperty("cachePrepStmts", "true")
      dataSource.addDataSourceProperty("prepStmtCacheSize", "250")
      dataSource.addDataSourceProperty("prepStmtCacheSqlLimit", "2048")
      dataSource.addDataSourceProperty("useServerPrepStmts", "true")
      // the driver's default, set so it never reads SQL keywords from information_schema, whose
      // layout differs on MariaDB 11.4+
      dataSource.addDataSourceProperty("useInformationSchema", "false")
    }
    connectionProperties(config.driverType).forEach { (key, value) ->
      dataSource.addDataSourceProperty(key, value)
    }

    dataSource.maximumPoolSize = config.poolSize
    dataSource.connectionTimeout = config.connectionTimeout
    dataSource.username = config.username
    dataSource.password = config.password

    dataSource.driverClassName = config.driverType.driverClassName

    dataSource.jdbcUrl = jdbcUrl()
  }

  /** The JDBC URL of [config]; H2 and SQLite files are resolved in the plugin directory. */
  internal fun jdbcUrl(): String {
    val driverType = config.driverType
    val driverJdbcFormat = config.driverType.jdbcUrlFormat
    return when (driverType) {
      DatabaseDriverType.H2_MEM,
      DatabaseDriverType.H2_FILE,
      DatabaseDriverType.SQLITE -> {
        val dbFilename = pluginDirectory.path.resolve(config.database).toAbsolutePath().toString()

        val supportedExtensions =
          listOf(".sqlite", ".sqlite3", ".db", ".db3", ".s3db", ".sl3", ".h2.db", ".mv.db")

        val finalFilename =
          if (supportedExtensions.any { dbFilename.endsWith(it, ignoreCase = true) }) {
            dbFilename
          } else {
            if (driverType == DatabaseDriverType.H2_FILE) {
              dbFilename
            } else {
              "$dbFilename.db"
            }
          }

        driverJdbcFormat.format(finalFilename)
      }
      DatabaseDriverType.MYSQL,
      DatabaseDriverType.MARIADB -> {
        config.driverType.jdbcUrlFormat.format(
          config.hostname,
          config.port,
          config.database,
          DatabaseDriverType.mysqlUrlParams(config.ssl),
        )
      }
      DatabaseDriverType.POSTGRESQL -> {
        config.driverType.jdbcUrlFormat.format(
          config.hostname,
          config.port,
          config.database,
          DatabaseDriverType.sslParamForPostgreSQL(config.ssl),
        )
      }
    }
  }

  /**
   * Runs Flyway migrations for the active driver. Flyway owns the schema. Flyway holds two
   * connections at once on some databases (H2, PostgreSQL), so with a smaller configured pool it
   * runs on its own short-lived pool of two; the plugin's pool keeps the configured size.
   */
  fun migrate() {
    if (dataSource.maximumPoolSize >= MIGRATION_CONNECTIONS) {
      SchemaMigrations.migrate(dataSource, config.driverType, approval = approval())
      return
    }
    // start the plugin's pool first: its idle connection keeps an in-memory database alive after
    // the migration pool is closed
    dataSource.connection.close()
    val migrationConfig = HikariConfig()
    dataSource.copyStateTo(migrationConfig)
    migrationConfig.poolName = "${dataSource.poolName}-migration"
    migrationConfig.maximumPoolSize = MIGRATION_CONNECTIONS
    HikariDataSource(migrationConfig).use {
      SchemaMigrations.migrate(it, config.driverType, approval = approval())
    }
  }

  private fun approval() = PendingDatabaseChanges(pluginDirectory.path)

  /** Configures the pool, runs the migrations and connects Exposed: the plugin's startup path. */
  fun connectAndInit(poolName: String = "NavAuth-pool") {
    configureDataSource(poolName)
    migrate()
    database = connectExposed(dataSource)
  }

  fun closeConnections() {
    dataSource.close()
  }

  companion object {
    /** Connections Flyway may hold at the same time while migrating. */
    private const val MIGRATION_CONNECTIONS = 2

    /**
     * Exposed settings of every database NavAuth opens: the plugin's own, migration sources and
     * tests.
     * - `preserveIdentifierCasing`: the OrmLite-created columns are camelCase (`passwordHash`) and
     *   must be quoted as written.
     * - `defaultMaxAttempts = 1`: Exposed retries a failed `transaction {}` block 3 times by
     *   default. A failure must surface once, and a block must never run twice.
     * - `sqlLogger`: Exposed's default logger prints every statement with its bound values at
     *   DEBUG, password hashes and TOTP secrets included. NavAuth never logs SQL.
     */
    fun exposedDatabaseConfig(): ExposedDatabaseConfig = ExposedDatabaseConfig {
      preserveIdentifierCasing = true
      defaultMaxAttempts = 1
      sqlLogger = SilentSqlLogger
    }

    /** Logs nothing, so no bound value of a statement ever reaches a log. */
    private object SilentSqlLogger : SqlLogger {
      override fun log(context: StatementContext, transaction: Transaction) = Unit
    }

    /**
     * Driver settings every NavAuth connection to [driverType] needs, the tests' included:
     * - SQLite enforces foreign keys only on connections that turn them on (`PRAGMA foreign_keys`),
     *   so every connection does.
     * - SQLite transactions start with `BEGIN IMMEDIATE`: they take the write lock at once and wait
     *   (busy timeout) while another connection holds it. A default transaction that read first
     *   cannot wait for the lock and fails with `SQLITE_BUSY` (two writes to one account at once).
     * - PostgreSQL's driver puts the server's error detail into exception messages; for a CHECK
     *   violation that is the whole row, password hash and 2FA secret included. NavAuth leaves it
     *   out, so no exception it logs can carry one.
     */
    fun connectionProperties(driverType: DatabaseDriverType): Map<String, String> =
      when (driverType) {
        DatabaseDriverType.SQLITE ->
          mapOf("foreign_keys" to "true", "transaction_mode" to "IMMEDIATE")
        DatabaseDriverType.POSTGRESQL -> mapOf("logServerErrorDetail" to "false")
        else -> emptyMap()
      }

    /** Connects Exposed to [dataSource] with [exposedDatabaseConfig]. */
    fun connectExposed(dataSource: DataSource): Database =
      Database.connect(dataSource, databaseConfig = exposedDatabaseConfig())
  }
}
