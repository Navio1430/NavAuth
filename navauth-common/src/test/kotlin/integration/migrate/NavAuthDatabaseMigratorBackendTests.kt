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

package integration.migrate

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import integration.database.ProblemRows
import integration.database.SchemaFixtures
import integration.database.TestBackend
import integration.database.TestDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsBackupTable
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl
import pl.spcode.navauth.common.migrate.error.MigrationException
import pl.spcode.navauth.common.migrate.migrator.navauth.NavAuthDatabaseMigrator
import pl.spcode.navauth.common.shared.PluginDirectory
import utils.generateRandomString

private typealias Account = Pair<User, UserCredentials?>

/**
 * Database type migration (`NAVAUTH` origin, `/migration start`) into and out of every supported
 * database. Both sides go through NavAuth's own [DatabaseManager] (Flyway, then Exposed), as on the
 * proxy; the other side is a SQLite file.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class NavAuthDatabaseMigratorBackendTests {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  private lateinit var directory: Path
  private lateinit var backendConfig: DatabaseConfig
  private lateinit var backendManager: DatabaseManager

  @BeforeAll
  fun start() {
    testDatabase = TestDatabase(backend)
    directory = Files.createTempDirectory("navauth-type-migration")
    backendConfig = testDatabase.navAuthConfig(directory)
    backendManager = DatabaseManager(backendConfig, PluginDirectory(directory))
    backendManager.connectAndInit("NavAuth-test-pool")
  }

  @AfterAll
  fun stop() {
    backendManager.closeConnections()
    testDatabase.close()
  }

  /** The copy only goes into an empty database. */
  @BeforeEach
  fun emptyBackend() {
    transaction(backendManager.database) {
      CredentialsTable.deleteAll()
      UsersTable.deleteAll()
      CredentialsBackupTable.deleteAll()
    }
  }

  private fun newSqliteDatabase(): Pair<DatabaseConfig, DatabaseManager> {
    val config = SqliteSourceConfig(directory.resolve("sqlite-${UUID.randomUUID()}.db"))
    val manager = DatabaseManager(config, PluginDirectory(directory))
    manager.connectAndInit("NavAuth-sqlite-pool")
    return config to manager
  }

  private fun store(manager: DatabaseManager, accounts: List<Account>) {
    val users = UserRepositoryImpl(manager.database)
    val credentials = UserCredentialsRepositoryImpl(manager.database)
    accounts.forEach { (user, userCredentials) ->
      users.insert(user)
      userCredentials?.let { credentials.insert(it) }
    }
  }

  private fun migrate(source: DatabaseConfig, target: DatabaseManager) {
    val migrator =
      NavAuthDatabaseMigrator(
        MigrationConfig().apply {
          sourceDatabaseConfig = source
          // smaller than the number of rows, so the copy runs in several chunks
          chunkSize = 2
        },
        target,
        PluginDirectory(directory),
      )
    migrator.init()
    try {
      migrator.migrateAll()
    } finally {
      migrator.sourceDatabaseManager.closeConnections()
    }
  }

  private fun assertCopied(accounts: List<Account>, target: DatabaseManager) {
    val users = UserRepositoryImpl(target.database)
    val credentials = UserCredentialsRepositoryImpl(target.database)
    accounts.forEach { (user, userCredentials) ->
      assertEquals(user, users.findByUserUuid(user.uuid))
      assertEquals(userCredentials, credentials.findByUser(user))
    }
    val uuids = accounts.map { it.first.uuid.value }
    val counts =
      transaction(target.database) {
        UsersTable.selectAll().where { UsersTable.uuid inList uuids }.count() to
          CredentialsTable.selectAll().where { CredentialsTable.uuid inList uuids }.count()
      }
    assertEquals(5L to 4L, counts)
  }

  /**
   * Copied in uuid order, two per chunk: a NULL (Mojang UUID, password, 2FA secret) comes first in
   * a chunk and a value next.
   */
  private fun accounts(): List<Account> {
    fun name() = generateRandomString(12, withNumbers = false)
    val password = HashedPassword(PasswordHash("\$2a\$10\$hash"), HashingAlgorithm.BCRYPT)
    val secret = TOTPSecret("JBSWY3DPEHPK3PXP")
    val prefix = UUID.randomUUID().toString().take(8)
    fun uuid(i: Int) = UserUuid(UUID.fromString("$prefix-0000-0000-0000-00000000000$i"))

    val premiumWithTwoFactor =
      User.premium(uuid(1), Username(name()), MojangId(UUID.randomUUID()), true)
    val cracked = User.nonPremium(uuid(2), Username(name()))
    val anotherCracked = User.nonPremium(uuid(3), Username(name()))
    val premium = User.premium(uuid(4), Username(name()), MojangId(UUID.randomUUID()))
    val crackedWithTwoFactor = User.nonPremium(uuid(5), Username(name()))
    return listOf(
      premiumWithTwoFactor to UserCredentials.create(premiumWithTwoFactor, null, secret),
      cracked to UserCredentials.create(cracked, password, null),
      anotherCracked to UserCredentials.create(anotherCracked, password, null),
      premium to null,
      crackedWithTwoFactor to UserCredentials.create(crackedWithTwoFactor, password, secret),
    )
  }

  @Test
  fun `copies every account from SQLite into this database, and refuses a second run`() {
    val accounts = accounts()
    val (sqliteConfig, sqlite) = newSqliteDatabase()
    try {
      store(sqlite, accounts)
    } finally {
      sqlite.closeConnections()
    }

    migrate(sqliteConfig, backendManager)
    assertFailsWith<MigrationException> { migrate(sqliteConfig, backendManager) }

    assertCopied(accounts, backendManager)
  }

  /** Runs [block] on a SQLite file outside NavAuth: no migration, rows written as they are. */
  private fun <T> rawSqlite(file: Path, block: (SchemaFixtures) -> T): T =
    HikariDataSource(
        HikariConfig().apply {
          jdbcUrl = "jdbc:sqlite:$file"
          driverClassName = DatabaseDriverType.SQLITE.driverClassName
          maximumPoolSize = 1
        }
      )
      .use { block(SchemaFixtures(it, DatabaseDriverType.SQLITE)) }

  @Test
  fun `copies a 0_3_0 database with problem rows, resolved as the upgrade resolves them`() {
    val file = directory.resolve("sqlite-${UUID.randomUUID()}.db")
    val (usersBefore, credentialsBefore) =
      rawSqlite(file) { source ->
        source.createOrmLiteSchema()
        ProblemRows.seed(source)
        source.users() to source.credentials()
      }

    migrate(SqliteSourceConfig(file), backendManager)

    ProblemRows.assertResolved(
      SchemaFixtures(backendManager.dataSource, backend.driverType),
      usersBefore,
      credentialsBefore,
    )
    // the source is only read
    rawSqlite(file) { source ->
      assertEquals(usersBefore, source.users())
      assertEquals(credentialsBefore, source.credentials())
    }
  }

  @Test
  fun `copies the backup table of an upgraded source, oldest rows first`() {
    val file = directory.resolve("sqlite-${UUID.randomUUID()}.db")
    val (backupsBefore, orphan) =
      HikariDataSource(
          HikariConfig().apply {
            jdbcUrl = "jdbc:sqlite:$file"
            driverClassName = DatabaseDriverType.SQLITE.driverClassName
            maximumPoolSize = 2
          }
        )
        .use { dataSource ->
          val source = SchemaFixtures(dataSource, DatabaseDriverType.SQLITE)
          source.createOrmLiteSchema()
          ProblemRows.seed(source)
          // the upgrade resolves the problem rows and keeps 6 credentials rows in the backup table
          SchemaMigrations.migrate(dataSource, DatabaseDriverType.SQLITE)
          // an orphan written by hand afterwards (this connection does not enforce foreign keys):
          // the copy moves it to the backup table after the source's rows
          source.insertCredentials(ProblemRows.uuid(9, 9), ProblemRows.hash(99), "BCRYPT", null)
          source.backupRows() to source.credentials().getValue(ProblemRows.uuid(9, 9))
        }
    assertEquals(ProblemRows.BACKUP_ROWS, backupsBefore.size.toLong())

    migrate(SqliteSourceConfig(file), backendManager)

    assertEquals(
      backupsBefore + SchemaFixtures.BackupRow(orphan, "orphan"),
      SchemaFixtures(backendManager.dataSource, backend.driverType).backupRows(),
    )
  }

  @Test
  fun `copies every account from this database into SQLite`() {
    val accounts = accounts()
    store(backendManager, accounts)
    val (_, sqlite) = newSqliteDatabase()
    try {
      migrate(backendConfig, sqlite)

      assertCopied(accounts, sqlite)
    } finally {
      sqlite.closeConnections()
    }
  }
}

class H2NavAuthDatabaseMigratorTests : NavAuthDatabaseMigratorBackendTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteNavAuthDatabaseMigratorTests : NavAuthDatabaseMigratorBackendTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlNavAuthDatabaseMigratorTests : NavAuthDatabaseMigratorBackendTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbNavAuthDatabaseMigratorTests : NavAuthDatabaseMigratorBackendTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlNavAuthDatabaseMigratorTests : NavAuthDatabaseMigratorBackendTests() {
  override val backend = TestBackend.POSTGRESQL
}
