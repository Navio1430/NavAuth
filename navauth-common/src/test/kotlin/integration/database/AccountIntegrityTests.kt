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

import integration.database.ProblemRows.hash
import integration.database.ProblemRows.secret
import integration.database.ProblemRows.uuid
import integration.database.SchemaFixtures.CredentialsRow
import io.mockk.mockk
import io.mockk.verify
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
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
import pl.spcode.navauth.common.infra.database.integrity.SchemaConstraints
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

    assertEquals(IntegrityCounts(0, 0, 0, 0, 0), service.counts())
    val plan = service.plan()
    assertTrue(plan.isEmpty)
    assertTrue(plan.withoutLogin.isEmpty())
    // a premium account with 2FA alone is fine: Mojang verifies the player first
    assertTrue(plan.twoFactorOnly.isEmpty())
    service.fix()
    verify(exactly = 0) { readCache.changedAll() }
  }

  @Test
  fun `the counts and the plan find every problem row and change nothing`() {
    ProblemRows.seed(fixtures)
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    // cracked without a verifiable password: 5-1, 5-2, 5-5, 6-3, 6-4
    assertEquals(IntegrityCounts(3, 3, 1, 5, 5), service.counts())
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
    // a 2FA code alone logs in to these: 5-1 once its password without algorithm is cleared
    assertEquals(
      listOf(uuid(5, 1) to "NoAlgoTwoFactor", uuid(6, 3) to "TwoFactorOnly"),
      plan.twoFactorOnly.map { it.uuid to it.username },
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
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    service.fix()

    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
    // reported until an admin sets passwords: 5 without login, 2 with 2FA only
    assertEquals(IntegrityCounts(0, 0, 0, 0, 7), service.counts())
    verify(exactly = 1) { readCache.changedAll() }
  }

  @Test
  fun `a second fix changes nothing`() {
    ProblemRows.seed(fixtures)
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
    assertEquals(2, plan.twoFactorOnly.size)
    verify(exactly = 1) { readCache.changedAll() }
  }

  @Test
  fun `a row that changed after the plan was made is skipped`() {
    ProblemRows.seed(fixtures)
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

  @Test
  fun `on SQLite a fix waits for another connection's write instead of failing`() {
    assumeTrue(backend == TestBackend.SQLITE, "SQLite has one writer")
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()
    // another connection writes and commits a moment later
    val writer = manager.dataSource.connection
    writer.autoCommit = false
    writer.createStatement().use {
      it.executeUpdate("UPDATE navauth_users SET username = username WHERE uuid = '${uuid(6, 1)}'")
    }
    val commit = thread {
      Thread.sleep(500)
      writer.commit()
      writer.autoCommit = true
      writer.close()
    }

    service.fix()
    commit.join()

    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
  }

  @Test
  fun `account rows without uuid never keep what an account with a uuid shares`() {
    assumeTrue(backend == TestBackend.SQLITE, "only SQLite lets a primary key column hold NULL")
    val mojang = "c0000000-0000-0000-0000-000000000001"
    with(fixtures) {
      insertUser(null, null, "Steve", true) // rowid 1
      insertUser(uuid(8, 1), null, "Steve", true)
      insertUser(null, mojang, "Ghost", false) // rowid 3
      insertUser(uuid(8, 2), mojang, "Real", false)
      insertUser(null, null, "Twice", true) // rowid 5
      insertUser(null, null, "Twice", true) // rowid 6
    }

    assertEquals(2, service.counts().duplicateNames)
    assertEquals(1, service.counts().duplicateMojangUuids)
    val plan = service.plan()
    assertEquals(
      listOf(
        Triple(3L, "~rowid3", "c0000000-0000-0000-0000-000000000001"),
        Triple(1L, "~rowid1", null),
        Triple(6L, "~rowid6", null),
      ),
      plan.renames.map { Triple(it.rowId, it.to, it.mojangUuid) },
    )
    assertTrue(plan.renames.all { it.uuid == null })
    assertTrue("account without uuid (rowid 3) 'Ghost'" in plan.changes().first())

    service.fix()

    // Steve (8-1) has no credentials: reported, rows without uuid are not counted
    assertEquals(IntegrityCounts(0, 0, 0, 0, 1), service.counts())
    val rows = fixtures.connection { conn ->
      conn.createStatement().use { stmt ->
        stmt
          .executeQuery(
            "SELECT rowid, uuid, username, mojang_uuid FROM navauth_users ORDER BY rowid"
          )
          .use { rs ->
            buildList {
              while (rs.next()) {
                add(listOf(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)))
              }
            }
          }
      }
    }
    assertEquals(
      listOf(
        listOf(1L, null, "~rowid1", null),
        listOf(2L, uuid(8, 1), "Steve", null),
        listOf(3L, null, "~rowid3", null),
        listOf(4L, uuid(8, 2), "Real", mojang),
        listOf(5L, null, "Twice", null),
        listOf(6L, null, "~rowid6", null),
      ),
      rows,
    )
    // the constraints can be added now
    SchemaMigrations.migrate(manager.dataSource, backend.driverType)
    assertEquals(emptyList(), withJdbc { SchemaConstraints.missing(it) })
  }

  private companion object {
    /** The release that added the account check: no constraints yet. */
    const val SCHEMA_WITHOUT_CONSTRAINTS = "3"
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
