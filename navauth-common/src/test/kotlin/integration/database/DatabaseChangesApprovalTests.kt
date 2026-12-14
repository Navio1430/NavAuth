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
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.flywaydb.core.api.migration.Context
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
import pl.spcode.navauth.common.infra.database.integrity.SchemaConstraints
import pl.spcode.navauth.common.infra.database.migration.V004SchemaConstraints
import pl.spcode.navauth.common.shared.PluginDirectory

/**
 * Version 4 changes existing rows only after the admin approved them in
 * `pending-database-changes.yml`: the startup path ([DatabaseManager.migrate]) on a schema of the
 * release before it (version 3), seeded with every kind of row the constraints refuse.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class DatabaseChangesApprovalTests {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  private lateinit var directory: Path
  private lateinit var manager: DatabaseManager
  private lateinit var fixtures: SchemaFixtures

  private val file: Path
    get() = directory.resolve(PendingDatabaseChanges.FILE_NAME)

  @BeforeAll
  fun start() {
    testDatabase = TestDatabase(backend)
    directory = Files.createTempDirectory("navauth-approval")
    manager = DatabaseManager(testDatabase.navAuthConfig(directory), PluginDirectory(directory))
    manager.configureDataSource("NavAuth-approval-test")
    fixtures = SchemaFixtures(manager.dataSource, backend.driverType)
  }

  @AfterAll
  fun stop() {
    manager.closeConnections()
    testDatabase.close()
  }

  @BeforeEach
  fun schemaBeforeConstraints() {
    fixtures.emptySchema()
    SchemaMigrations.migrate(manager.dataSource, backend.driverType, target = "3")
  }

  @AfterEach
  fun cleanDirectory() {
    directory.listDirectoryEntries("*database-changes*").forEach { Files.delete(it) }
  }

  private fun schemaVersion() =
    SchemaMigrations.schemaVersion(manager.dataSource, backend.driverType)?.toInt()

  private fun approve() {
    file.writeText(file.readText().replace("approve: false", "approve: true"))
  }

  private fun planId() = Regex("planId: \"([0-9a-f]+)\"").find(file.readText())!!.groupValues[1]

  @Test
  fun `the file stays valid YAML whatever a stored name holds`() {
    // names written by hand or by an old release are not limited to Minecraft's characters
    val odd = "it's \"q\" \\ \n\u0007 \u2028 é ~ - [x]: #"
    fixtures.insertUser(uuid(8, 1), null, odd, true)
    fixtures.insertUser(uuid(8, 2), null, odd.uppercase(), true)

    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }

    val data =
      org.yaml.snakeyaml
        .Yaml(org.yaml.snakeyaml.constructor.SafeConstructor(org.yaml.snakeyaml.LoaderOptions()))
        .load<Map<String, Any?>>(file.readText())
    assertEquals(false, data["approve"])
    val changes = data["changes"] as List<*>
    assertTrue(
      changes.any { (it as String).contains("'${odd.uppercase()}' -> '~") },
      changes.toString(),
    )
  }

  @Test
  fun `a database without problem rows migrates without asking`() {
    fixtures.insertUser(uuid(6, 1), null, "Valid", true)
    fixtures.insertCredentials(uuid(6, 1), hash(61), "BCRYPT", null)

    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertFalse(Files.exists(file))
  }

  @Test
  fun `problem rows stop the startup before anything changes and are listed without secrets`() {
    ProblemRows.seed(fixtures)
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    val error = assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }

    assertTrue(error.message!!.contains(PendingDatabaseChanges.FILE_NAME))
    assertEquals(3, schemaVersion())
    assertEquals(users, fixtures.users())
    assertEquals(credentials, fixtures.credentials())
    assertEquals(0, fixtures.backupRows().size)
    val text = file.readText()
    assertTrue(text.contains("approve: false"))
    assertTrue(text.contains("'~200000000000000'"), text)
    assertTrue(text.contains("accountsToCheck"))
    (1..70).forEach { n ->
      assertFalse(text.contains(hash(n)), "hash $n in the file")
      assertFalse(text.contains(secret(n)), "secret $n in the file")
    }
    assertFalse(text.contains(ProblemRows.REAL_HASH))

    // a second start without approval stops again and keeps the same plan
    val id = planId()
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    assertEquals(id, planId())
    assertEquals(3, schemaVersion())
  }

  @Test
  fun `approved changes are applied once and the file is kept as a record`() {
    ProblemRows.seed(fixtures)
    val users = fixtures.users()
    val credentials = fixtures.credentials()
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }

    approve()
    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), fixtures.connection { SchemaConstraints.missing(integrityJdbc(it)) })
    ProblemRows.assertResolved(fixtures, users, credentials)
    assertFalse(Files.exists(file))
    val applied = directory.listDirectoryEntries("database-changes-applied-*.yml")
    assertEquals(1, applied.size, applied.map { it.name }.toString())
    assertTrue(applied.single().readText().contains("approve: true"))

    // later starts ask nothing
    manager.migrate()
    assertFalse(Files.exists(file))
  }

  @Test
  fun `a database that changed after the approval is listed again and nothing changes`() {
    ProblemRows.seed(fixtures)
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    val id = planId()
    approve()
    fixtures.insertUser(uuid(7, 1), null, "twin", true)
    val users = fixtures.users()

    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }

    assertEquals(3, schemaVersion())
    assertEquals(users, fixtures.users())
    assertTrue(file.readText().contains("approve: false"))
    assertTrue(planId() != id)
  }

  @Test
  fun `an approval without the plan id or with a broken file applies nothing`() {
    ProblemRows.seed(fixtures)
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }

    file.writeText("approve: true\n")
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    assertEquals(3, schemaVersion())

    file.writeText("approve: [true\n")
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    assertEquals(3, schemaVersion())
    assertTrue(file.readText().contains("approve: false"))
  }

  @Test
  fun `a file left after another proxy applied version 4 is deleted`() {
    ProblemRows.seed(fixtures)
    assertThrows<DatabaseChangesNotApprovedException> { manager.migrate() }
    // another proxy with the same database applied it
    SchemaMigrations.migrate(manager.dataSource, backend.driverType)

    manager.migrate()

    assertFalse(Files.exists(file))
  }

  @Test
  fun `a file left after the rows were fixed by other means is deleted`() {
    fixtures.insertUser(uuid(6, 1), null, "Valid", true)
    fixtures.insertCredentials(uuid(6, 1), hash(61), "BCRYPT", null)
    file.writeText("planId: 0011223344556677\napprove: false\n")

    manager.migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertFalse(Files.exists(file))
  }

  @Test
  fun `version 4 refuses a plan other than the approved one and changes nothing`() {
    ProblemRows.seed(fixtures)
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    fixtures.connection { connection ->
      val context = mockk<Context>()
      every { context.connection } returns connection
      assertThrows<DatabaseChangesNotApprovedException> {
        V004SchemaConstraints("0011223344556677").migrate(context)
      }
    }

    assertEquals(users, fixtures.users())
    assertEquals(credentials, fixtures.credentials())
  }

  private fun integrityJdbc(connection: java.sql.Connection) =
    pl.spcode.navauth.common.infra.database.integrity.Jdbc(connection)
}

class H2DatabaseChangesApprovalTests : DatabaseChangesApprovalTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteDatabaseChangesApprovalTests : DatabaseChangesApprovalTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlDatabaseChangesApprovalTests : DatabaseChangesApprovalTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbDatabaseChangesApprovalTests : DatabaseChangesApprovalTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlDatabaseChangesApprovalTests : DatabaseChangesApprovalTests() {
  override val backend = TestBackend.POSTGRESQL
}
