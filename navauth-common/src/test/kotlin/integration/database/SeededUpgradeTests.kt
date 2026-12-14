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

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.database.integrity.DatabaseChangesNotApprovedException
import pl.spcode.navauth.common.infra.database.integrity.PendingDatabaseChanges
import pl.spcode.navauth.common.shared.PluginDirectory
import seed.DatabaseSeeder
import seed.SeedData

/**
 * A database of an older release, filled with many seeded accounts in every stored format, goes
 * through NavAuth's startup path ([DatabaseManager.migrate]): every account, hash and 2FA secret is
 * kept byte for byte and every password still verifies.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class SeededUpgradeTests {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  private lateinit var directory: Path
  private lateinit var manager: DatabaseManager
  private lateinit var fixtures: SchemaFixtures

  private val accounts = SeedData.generate(COUNT)

  companion object {
    const val COUNT = 400
  }

  @BeforeAll
  fun start() {
    testDatabase = TestDatabase(backend)
    directory = Files.createTempDirectory("navauth-seeded")
    manager = DatabaseManager(testDatabase.navAuthConfig(directory), PluginDirectory(directory))
    manager.configureDataSource("NavAuth-seeded-test")
    fixtures = SchemaFixtures(manager.dataSource, backend.driverType)
  }

  @AfterAll
  fun stop() {
    manager.closeConnections()
    testDatabase.close()
  }

  @BeforeEach
  fun empty() {
    fixtures.emptySchema()
  }

  @AfterEach
  fun cleanDirectory() {
    directory.listDirectoryEntries("*database-changes*").forEach { Files.delete(it) }
  }

  private fun schemaVersion() =
    SchemaMigrations.schemaVersion(manager.dataSource, backend.driverType)?.toInt()

  @Test
  fun `a 0_3_0 database keeps every seeded account`() {
    fixtures.createOrmLiteSchema()
    DatabaseSeeder.seed(fixtures, accounts)

    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertFalse(directory.resolve(PendingDatabaseChanges.FILE_NAME).exists())
    assertEquals(0L, fixtures.countRows("navauth_credentials_orphans"))
    assertEquals(COUNT.toLong(), fixtures.countRows("navauth_users"))
    DatabaseSeeder.assertIntact(fixtures, accounts)
  }

  @Test
  fun `a 0_4_0 database keeps every seeded account`() {
    SchemaMigrations.migrate(manager.dataSource, backend.driverType, target = "1")
    DatabaseSeeder.seed(fixtures, accounts)

    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertFalse(directory.resolve(PendingDatabaseChanges.FILE_NAME).exists())
    assertEquals(0L, fixtures.countRows("navauth_credentials_orphans"))
    DatabaseSeeder.assertIntact(fixtures, accounts)
  }

  @Test
  fun `problem rows next to seeded accounts change only after approval, the others stay`() {
    SchemaMigrations.migrate(manager.dataSource, backend.driverType, target = "1")
    DatabaseSeeder.seed(fixtures, accounts)
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    assertEquals(usersBefore, fixtures.users())
    assertEquals(credentialsBefore, fixtures.credentials())
    val file = directory.resolve(PendingDatabaseChanges.FILE_NAME)
    // the seeded accounts are valid: the file lists the problem rows and none of them
    val plan = file.readText()
    listOf("'TWIN'", "'Beta'", "'NoAlgo'", "'EmptyCracked'").forEach {
      assertTrue(plan.contains(it), it)
    }
    accounts.forEach { assertFalse(plan.contains(it.uuid.toString()), it.username) }

    file.writeText(file.readText().replace("approve: false", "approve: true"))
    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    DatabaseSeeder.assertIntact(fixtures, accounts)
    val seeded = accounts.map { it.uuid.toString() }.toSet()
    ProblemRows.assertResolved(
      fixtures,
      usersBefore - seeded,
      credentialsBefore - seeded,
      other = seeded,
    )
  }

  @Test
  fun `the same seed gives the same accounts, all valid for Minecraft and NavAuth`() {
    assertEquals(accounts, SeedData.generate(COUNT))
    val name = Regex("^[A-Za-z0-9_]{3,16}$")
    accounts.forEach { assertTrue(name.matches(it.username), it.username) }
    assertEquals(COUNT, accounts.map { it.username.lowercase() }.toSet().size)
    assertEquals(COUNT, accounts.map { it.uuid }.toSet().size)
    accounts
      .filterNot { it.premium }
      .forEach { assertEquals(SeedData.offlineUuid(it.username), it.uuid) }
    // every stored format is there
    assertEquals(
      setOf("BCRYPT", "ARGON2", "SHA512", "LIBRELOGIN_SHA512"),
      accounts.mapNotNull { it.algo?.name }.toSet(),
    )
    assertTrue(accounts.any { it.twoFactorSecret != null })
    assertTrue(accounts.any { it.premium && it.password != null })
    assertTrue(accounts.any { it.premium && it.password == null })
  }
}

class H2SeededUpgradeTests : SeededUpgradeTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteSeededUpgradeTests : SeededUpgradeTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlSeededUpgradeTests : SeededUpgradeTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbSeededUpgradeTests : SeededUpgradeTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlSeededUpgradeTests : SeededUpgradeTests() {
  override val backend = TestBackend.POSTGRESQL
}
