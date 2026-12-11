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

import integration.database.SchemaFixtures.BackupRow
import integration.database.SchemaFixtures.CredentialsRow
import io.mockk.mockk
import io.mockk.verify
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.application.database.DatabaseIntegrityService
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.CredentialsAction
import pl.spcode.navauth.common.infra.database.integrity.CredentialsProblem
import pl.spcode.navauth.common.infra.database.integrity.IntegrityCounts
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.shared.PluginDirectory

/**
 * The account check and fix (`/navauth db check|fix`) on a schema without constraints (the schema
 * of the release that added the check), seeded with every kind of row the constraints refuse.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AccountIntegrityTests {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  private lateinit var manager: DatabaseManager
  private lateinit var fixtures: SchemaFixtures
  private lateinit var readCache: DatabaseReadCache
  private lateinit var service: DatabaseIntegrityService

  @BeforeAll
  fun start() {
    testDatabase = TestDatabase(backend)
    val directory: Path = Files.createTempDirectory("navauth-integrity")
    manager = DatabaseManager(testDatabase.navAuthConfig(directory), PluginDirectory(directory))
    manager.configureDataSource("NavAuth-integrity-test")
    fixtures = SchemaFixtures(manager.dataSource, backend.driverType)
  }

  @AfterAll
  fun stop() {
    manager.closeConnections()
    testDatabase.close()
  }

  @BeforeEach
  fun schemaWithoutConstraints() {
    fixtures.emptySchema()
    SchemaMigrations.migrate(
      manager.dataSource,
      backend.driverType,
      target = SCHEMA_WITHOUT_CONSTRAINTS,
    )
    readCache = mockk(relaxed = true)
    service = DatabaseIntegrityService(manager, readCache)
  }

  private fun uuid(group: Int, n: Int) = "${group}0000000-0000-0000-0000-00000000000$n"

  private fun hash(n: Int) =
    "\$2a\$10\$" + "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0".dropLast(1) + n

  private fun secret(n: Int) = "JBSWY3DPEHPK3PX$n"

  /** Every kind of row the constraints refuse, next to valid accounts. */
  private fun seedProblems() {
    with(fixtures) {
      // one name in three letter cases; the lowest uuid keeps it
      insertUser(uuid(1, 1), null, "Twin", true)
      insertCredentials(uuid(1, 1), hash(11), "BCRYPT", null)
      insertUser(uuid(1, 2), null, "TWIN", true)
      insertCredentials(uuid(1, 2), hash(12), "BCRYPT", null)
      insertUser(uuid(1, 3), "a0000000-0000-0000-0000-000000000003", "twin", false)
      // one Mojang UUID on three accounts
      insertUser(uuid(2, 1), MOJANG_1, "Alpha", false)
      insertUser(uuid(2, 2), MOJANG_1, "Beta", true)
      insertCredentials(uuid(2, 2), hash(22), "BCRYPT", null)
      insertUser(uuid(2, 3), MOJANG_1, "Gamma", false)
      // a Mojang UUID and a name collide: the Mojang UUID is resolved first, then the name stays
      // with the account that is left
      insertUser(uuid(3, 1), MOJANG_P, "Other", false)
      insertUser(uuid(3, 2), MOJANG_P, "Clash", false)
      insertUser(uuid(3, 3), null, "clash", true)
      insertCredentials(uuid(3, 3), hash(33), "ARGON2", null)
      // credentials without an account
      insertCredentials(uuid(4, 1), hash(41), "BCRYPT", secret(1))
      // broken credentials
      insertUser(uuid(5, 1), null, "NoAlgoTwoFactor", true)
      insertCredentials(uuid(5, 1), hash(51), null, secret(2))
      insertUser(uuid(5, 2), null, "NoAlgo", true)
      insertCredentials(uuid(5, 2), hash(52), null, null)
      insertUser(uuid(5, 3), "a0000000-0000-0000-0000-000000000053", "AlgoOnly", true)
      insertCredentials(uuid(5, 3), null, "BCRYPT", secret(3))
      insertUser(uuid(5, 4), "a0000000-0000-0000-0000-000000000054", "EmptyPremium", true)
      insertCredentials(uuid(5, 4), null, null, null)
      insertUser(uuid(5, 5), null, "EmptyCracked", true)
      insertCredentials(uuid(5, 5), null, "ARGON2", null)
      // valid accounts
      insertUser(uuid(6, 1), null, "Valid", true)
      insertCredentials(uuid(6, 1), hash(61), "BCRYPT", secret(4))
      insertUser(uuid(6, 2), "a0000000-0000-0000-0000-000000000062", "ValidPremium", false)
      insertUser(uuid(6, 3), null, "TwoFactorOnly", true)
      insertCredentials(uuid(6, 3), null, null, secret(5))
      // valid row, but nobody can log in to it
      insertUser(uuid(6, 4), null, "Locked", true)
    }
  }

  private fun <T> withJdbc(block: (Jdbc) -> T): T =
    manager.dataSource.connection.use { conn -> block(Jdbc(conn)) }

  @Test
  fun `a database without problems has nothing to fix`() {
    with(fixtures) {
      insertUser(uuid(6, 1), null, "Valid", true)
      insertCredentials(uuid(6, 1), hash(61), "BCRYPT", null)
      insertUser(uuid(6, 2), "a0000000-0000-0000-0000-000000000062", "ValidPremium", false)
      insertUser(uuid(6, 3), "a0000000-0000-0000-0000-000000000063", "PremiumTwoFactor", true)
      insertCredentials(uuid(6, 3), null, null, secret(5))
    }

    assertEquals(IntegrityCounts(0, 0, 0, 0), service.counts())
    val plan = service.plan()
    assertTrue(plan.isEmpty)
    assertTrue(plan.withoutLogin.isEmpty())
    service.fix()
    verify(exactly = 0) { readCache.changedAll() }
  }

  @Test
  fun `the counts and the plan find every problem row and change nothing`() {
    seedProblems()
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    assertEquals(IntegrityCounts(3, 3, 1, 5), service.counts())
    val plan = service.plan()

    assertEquals(
      listOf(
        uuid(2, 2) to "~200000000000000",
        // the 15-digit placeholder is taken: the whole uuid
        uuid(2, 3) to "~20000000000000000000000000000003",
        uuid(3, 2) to "~300000000000000",
        uuid(1, 2) to "~100000000000000",
        uuid(1, 3) to "~10000000000000000000000000000003",
      ),
      plan.renames.map { it.uuid to it.to },
    )
    assertEquals(
      listOf(uuid(2, 2), uuid(2, 3), uuid(3, 2)),
      plan.renames.filter { it.makesCracked }.map { it.uuid },
    )
    assertEquals(
      listOf(
        Triple(uuid(4, 1), CredentialsProblem.ORPHAN, CredentialsAction.REMOVE),
        Triple(
          uuid(5, 1),
          CredentialsProblem.PASSWORD_WITHOUT_ALGORITHM,
          CredentialsAction.CLEAR_PASSWORD,
        ),
        Triple(uuid(5, 2), CredentialsProblem.PASSWORD_WITHOUT_ALGORITHM, CredentialsAction.REMOVE),
        Triple(
          uuid(5, 3),
          CredentialsProblem.ALGORITHM_WITHOUT_PASSWORD,
          CredentialsAction.CLEAR_ALGORITHM,
        ),
        Triple(uuid(5, 4), CredentialsProblem.EMPTY, CredentialsAction.REMOVE),
        Triple(uuid(5, 5), CredentialsProblem.EMPTY, CredentialsAction.REMOVE),
      ),
      plan.credentials.map { Triple(it.uuid, it.problem, it.action) },
    )
    assertEquals(listOf(uuid(5, 4)), plan.autoLogin.map { it.uuid })
    assertEquals(
      listOf(
        uuid(5, 2) to "NoAlgo",
        uuid(5, 5) to "EmptyCracked",
        uuid(6, 4) to "Locked",
        uuid(2, 3) to "~20000000000000000000000000000003",
        uuid(3, 2) to "~300000000000000",
      ),
      plan.withoutLogin.map { it.uuid to it.username },
    )
    // no hash and no secret in what the plan shows
    val text = plan.changes().joinToString("\n")
    (1..9).forEach { assertFalse(secret(it) in text) }
    assertFalse("\$2a\$" in text)

    assertEquals(users, fixtures.users())
    assertEquals(credentials, fixtures.credentials())
    assertEquals(0, fixtures.countRows(AccountIntegrity.BACKUP_TABLE))
  }

  @Test
  fun `fix resolves every problem, keeps every account and copies every credentials row it touches`() {
    seedProblems()
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    service.fix()

    val users = fixtures.users()
    assertEquals(usersBefore.keys, users.keys)
    // the lowest uuid keeps the name, the others hold placeholders and keep their Mojang UUID
    assertEquals("Twin", users.getValue(uuid(1, 1)).username)
    assertEquals("~100000000000000", users.getValue(uuid(1, 2)).username)
    assertEquals("~100000000000000", users.getValue(uuid(1, 2)).usernameLowercase)
    assertEquals("~10000000000000000000000000000003", users.getValue(uuid(1, 3)).username)
    assertEquals("a0000000-0000-0000-0000-000000000003", users.getValue(uuid(1, 3)).mojangUuid)
    // the lowest uuid keeps the Mojang UUID, the others are cracked accounts with placeholders
    assertEquals(MOJANG_1, users.getValue(uuid(2, 1)).mojangUuid)
    assertEquals("Alpha", users.getValue(uuid(2, 1)).username)
    listOf(uuid(2, 2), uuid(2, 3), uuid(3, 2)).forEach {
      assertEquals(null, users.getValue(it).mojangUuid)
      assertTrue(users.getValue(it).credentialsRequired)
      assertTrue(users.getValue(it).username.startsWith("~"))
    }
    assertEquals("clash", users.getValue(uuid(3, 3)).username)
    assertEquals(MOJANG_P, users.getValue(uuid(3, 1)).mojangUuid)
    // a premium account whose credentials went logs in automatically
    assertFalse(users.getValue(uuid(5, 4)).credentialsRequired)
    // nothing else changed
    val changedUsers = setOf(uuid(1, 2), uuid(1, 3), uuid(2, 2), uuid(2, 3), uuid(3, 2), uuid(5, 4))
    usersBefore
      .filterKeys { it !in changedUsers }
      .forEach { (uuid, row) -> assertEquals(row, users[uuid]) }

    val credentials = fixtures.credentials()
    assertEquals(
      setOf(
        uuid(1, 1),
        uuid(1, 2),
        uuid(2, 2),
        uuid(3, 3),
        uuid(5, 1),
        uuid(5, 3),
        uuid(6, 1),
        uuid(6, 3),
      ),
      credentials.keys,
    )
    assertEquals(CredentialsRow(uuid(5, 1), null, null, secret(2)), credentials[uuid(5, 1)])
    assertEquals(CredentialsRow(uuid(5, 3), null, null, secret(3)), credentials[uuid(5, 3)])
    credentialsBefore
      .filterKeys {
        it !in setOf(uuid(4, 1), uuid(5, 1), uuid(5, 2), uuid(5, 3), uuid(5, 4), uuid(5, 5))
      }
      .forEach { (uuid, row) -> assertEquals(row, credentials[uuid]) }
    // every touched row, byte for byte as it was
    assertEquals(
      listOf(
        BackupRow(credentialsBefore.getValue(uuid(4, 1)), "orphan"),
        BackupRow(credentialsBefore.getValue(uuid(5, 1)), "password_without_algorithm"),
        BackupRow(credentialsBefore.getValue(uuid(5, 2)), "password_without_algorithm"),
        BackupRow(credentialsBefore.getValue(uuid(5, 3)), "algorithm_without_password"),
        BackupRow(credentialsBefore.getValue(uuid(5, 4)), "empty"),
        BackupRow(credentialsBefore.getValue(uuid(5, 5)), "empty"),
      ),
      fixtures.backupRows(),
    )

    assertEquals(IntegrityCounts(0, 0, 0, 0), service.counts())
    verify(exactly = 1) { readCache.changedAll() }
  }

  @Test
  fun `a second fix changes nothing`() {
    seedProblems()
    service.fix()
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    val plan = service.fix()

    assertTrue(plan.isEmpty)
    assertEquals(users, fixtures.users())
    assertEquals(credentials, fixtures.credentials())
    assertEquals(6, fixtures.countRows(AccountIntegrity.BACKUP_TABLE))
    assertEquals(5, plan.placeholderAccounts)
    // reported, not changed: nobody can log in to these until an admin sets a password
    assertEquals(5, plan.withoutLogin.size)
    verify(exactly = 1) { readCache.changedAll() }
  }

  @Test
  fun `a row that changed after the plan was made is skipped`() {
    seedProblems()
    val plan = withJdbc { AccountIntegrity.plan(it) }
    // a player renames account 1-2 and sets a password on 5-5 in the meantime
    fixtures.execute(
      "UPDATE \"navauth_users\" SET \"username\" = ?, \"username_lowercase\" = ? WHERE \"uuid\" = ?",
      "Renamed",
      "renamed",
      uuid(1, 2),
    )
    fixtures.execute(
      "UPDATE \"navauth_credentials\" SET \"passwordHash\" = ? WHERE \"uuid\" = ?",
      hash(55),
      uuid(5, 5),
    )

    val applied = withJdbc { AccountIntegrity.apply(it, plan) }

    assertEquals(plan.changes().size - 2, applied)
    assertEquals("Renamed", fixtures.users().getValue(uuid(1, 2)).username)
    assertEquals(
      CredentialsRow(uuid(5, 5), hash(55), "ARGON2", null),
      fixtures.credentials()[uuid(5, 5)],
    )
    assertEquals(
      "~10000000000000000000000000000003",
      fixtures.users().getValue(uuid(1, 3)).username,
    )
  }

  @Test
  fun `names are compared the way the database compares them`() {
    // a name written by hand without lowering its username_lowercase
    fixtures.insertUser(uuid(7, 1), null, "Mixed", true, usernameLowercase = "Mixed")
    fixtures.insertUser(uuid(7, 2), null, "mixed", true)

    val mysqlFamily =
      backend.driverType == DatabaseDriverType.MYSQL ||
        backend.driverType == DatabaseDriverType.MARIADB
    // MySQL and MariaDB compare case-insensitively, like a unique index there would
    assertEquals(if (mysqlFamily) 1 else 0, service.counts().duplicateNames)
    assertEquals(if (mysqlFamily) 1 else 0, service.plan().renames.size)
  }

  @Test
  fun `credentials rows without uuid are moved together`() {
    assumeTrue(backend == TestBackend.SQLITE, "only SQLite lets a primary key column hold NULL")
    fixtures.insertCredentials(null, hash(81), "BCRYPT", null)
    fixtures.insertCredentials(null, null, null, secret(8))

    assertEquals(2, service.counts().orphanCredentials)
    assertEquals(1, service.plan().credentials.size)
    service.fix()

    assertEquals(0, fixtures.countRows("navauth_credentials"))
    assertEquals(2, fixtures.backupRows().size)
  }

  private companion object {
    /** The release that added the account check: no constraints yet. */
    const val SCHEMA_WITHOUT_CONSTRAINTS = "3"
    const val MOJANG_1 = "b0000000-0000-0000-0000-000000000001"
    const val MOJANG_P = "b0000000-0000-0000-0000-000000000002"
  }
}

class H2AccountIntegrityTests : AccountIntegrityTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteAccountIntegrityTests : AccountIntegrityTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlAccountIntegrityTests : AccountIntegrityTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbAccountIntegrityTests : AccountIntegrityTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlAccountIntegrityTests : AccountIntegrityTests() {
  override val backend = TestBackend.POSTGRESQL
}
