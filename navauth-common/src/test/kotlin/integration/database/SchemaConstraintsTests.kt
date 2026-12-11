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

import integration.database.ProblemRows.uuid
import java.nio.file.Files
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.database.integrity.Jdbc
import pl.spcode.navauth.common.infra.database.integrity.SchemaConstraints
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl

/**
 * The schema constraints (version 4): what they refuse, and upgrades to them from every earlier
 * schema seeded with every kind of problem row: 0.3.0 (OrmLite, no Flyway), 0.4.0 (V001) and the
 * account check's release (V003). Also an older NavAuth on the upgraded database, and a start that
 * stopped half way through the migration.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class SchemaConstraintsTests {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  private lateinit var fixtures: SchemaFixtures
  private val dataSource
    get() = testDatabase.dataSource

  private val mysqlFamily
    get() =
      backend.driverType == DatabaseDriverType.MYSQL ||
        backend.driverType == DatabaseDriverType.MARIADB

  @BeforeAll
  fun start() {
    testDatabase = TestDatabase(backend)
    fixtures = SchemaFixtures(dataSource, backend.driverType)
  }

  @AfterAll
  fun stop() {
    testDatabase.close()
  }

  @BeforeEach
  fun emptySchema() {
    fixtures.emptySchema()
  }

  private fun migrate(target: String? = null) =
    SchemaMigrations.migrate(dataSource, backend.driverType, target)

  private fun schemaVersion() =
    SchemaMigrations.schemaVersion(dataSource, backend.driverType)?.toInt()

  private fun missingConstraints() =
    dataSource.connection.use { SchemaConstraints.missing(Jdbc(it)) }

  private fun database(): Database = DatabaseManager.connectExposed(dataSource)

  private fun randomUuid() = UserUuid(UUID.randomUUID())

  private fun password() =
    HashedPassword(
      PasswordHash("\$2a\$10\$not-a-real-hash-but-long-enough"),
      HashingAlgorithm.BCRYPT,
    )

  // ---------------------------------------------------------------------------------------------
  // what the constraints refuse
  // ---------------------------------------------------------------------------------------------

  @Test
  fun `a fresh install has every constraint`() {
    migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), missingConstraints())
  }

  @Test
  fun `a second account for a name in any letter case is refused`() {
    migrate()
    val users = UserRepositoryImpl(database())
    val steve = User.nonPremium(randomUuid(), Username("Steve")).also { users.insert(it) }
    val alex = User.nonPremium(randomUuid(), Username("Alex")).also { users.insert(it) }

    assertFailsWith<UsernameAlreadyTakenException> {
      users.insert(User.nonPremium(randomUuid(), Username("STEVE")))
    }
    assertFailsWith<UsernameAlreadyTakenException> {
      users.update(alex.withNewUsername(Username("steve")))
    }

    assertEquals(steve, users.findByUsernameIgnoreCase("steve"))
    assertEquals(alex, users.findByUserUuid(alex.uuid))
  }

  @Test
  fun `a second account for a Mojang UUID is refused, cracked accounts all have none`() {
    migrate()
    val users = UserRepositoryImpl(database())
    val mojangId = MojangId(UUID.randomUUID())
    val premium = User.premium(randomUuid(), Username("Premium"), mojangId)
    users.insert(premium)
    val cracked = User.nonPremium(randomUuid(), Username("Cracked")).also { users.insert(it) }
    users.insert(User.nonPremium(randomUuid(), Username("AnotherCracked")))

    assertFailsWith<MojangAccountAlreadyLinkedException> {
      users.insert(User.premium(randomUuid(), Username("Other"), mojangId))
    }
    assertFailsWith<MojangAccountAlreadyLinkedException> {
      users.update(User.premium(cracked.uuid, cracked.username, mojangId))
    }

    assertEquals(premium, users.findByMojangUuid(mojangId))
    assertEquals(cracked, users.findByUserUuid(cracked.uuid))
  }

  @Test
  fun `credentials without an account are refused`() {
    migrate()
    val credentials = UserCredentialsRepositoryImpl(database())
    val nobody = User.nonPremium(randomUuid(), Username("Nobody"))

    assertFails { credentials.insert(UserCredentials.create(nobody, password(), null)) }
    assertFails { credentials.save(UserCredentials.create(nobody, password(), null)) }
    assertFails { fixtures.insertCredentials(nobody.uuid.value, null, null, "JBSWY3DPEHPK3PXP") }
    assertNull(credentials.findByUser(nobody))
  }

  @Test
  fun `an account with credentials is never deleted, not even by a REPLACE`() {
    migrate()
    val users = UserRepositoryImpl(database())
    val credentials = UserCredentialsRepositoryImpl(database())
    val user = User.nonPremium(randomUuid(), Username("Staying")).also { users.insert(it) }
    credentials.insert(UserCredentials.create(user, password(), null))

    assertFails {
      fixtures.execute("DELETE FROM \"navauth_users\" WHERE \"uuid\" = ?", user.uuid.value)
    }
    val replace =
      when (backend.driverType) {
        DatabaseDriverType.MYSQL,
        DatabaseDriverType.MARIADB -> "REPLACE INTO"
        DatabaseDriverType.SQLITE -> "INSERT OR REPLACE INTO"
        else -> null
      }
    if (replace != null) {
      fun replaceRow(uuid: UUID, username: String) =
        fixtures.execute(
          "$replace \"navauth_users\" (\"uuid\", \"mojang_uuid\", \"username\", " +
            "\"username_lowercase\", \"credentials_required\") VALUES (?, NULL, ?, ?, ?)",
          uuid,
          username,
          username.lowercase(),
          true,
        )
      // another account under the same name: the REPLACE would delete Staying's row
      assertFails { replaceRow(UUID.randomUUID(), "STAYING") }
      // the same uuid: SQLite checks the key at the end of the statement, when the row is back;
      // MySQL and MariaDB refuse at once
      if (mysqlFamily) {
        assertFails { replaceRow(user.uuid.value, "Staying") }
      } else {
        replaceRow(user.uuid.value, "Staying")
      }
    }

    assertEquals(user, users.findByUserUuid(user.uuid))
    assertEquals(1, fixtures.countRows("navauth_users"))
    assertNotNull(credentials.findByUser(user))
  }

  @Test
  fun `credentials need a password with its algorithm or a 2FA secret`() {
    migrate()
    val user = randomUuid().value
    fixtures.insertUser(user, null, "Checked", true)

    assertFails { fixtures.insertCredentials(user, "\$2a\$10\$hash", null, null) }
    assertFails { fixtures.insertCredentials(user, "\$2a\$10\$hash", null, "JBSWY3DPEHPK3PXP") }
    assertFails { fixtures.insertCredentials(user, null, "BCRYPT", "JBSWY3DPEHPK3PXP") }
    assertFails { fixtures.insertCredentials(user, null, null, null) }
    assertEquals(0, fixtures.countRows("navauth_credentials"))

    fixtures.insertCredentials(user, null, null, "JBSWY3DPEHPK3PXP")
    assertEquals(1, fixtures.countRows("navauth_credentials"))
  }

  @Test
  fun `a refused row's error never shows its hash or 2FA secret`() {
    migrate()
    val user = randomUuid().value
    fixtures.insertUser(user, null, "Private", true)
    val hash = "\$2a\$10\$PRIVATEHASHVALUEPRIVATEHASHVALUE"
    val secret = "PRIVATESECRETVALUE234567"
    val credentials = UserCredentialsRepositoryImpl(database())

    val errors =
      listOf(
        assertFails { fixtures.insertCredentials(user, hash, null, secret) },
        assertFails {
          credentials.insert(
            UserCredentials.create(
              randomUuid(),
              HashedPassword(PasswordHash(hash), HashingAlgorithm.BCRYPT),
              TOTPSecret(secret),
            )
          )
        },
      )

    errors.forEach { error ->
      val text = generateSequence(error) { it.cause }.joinToString("\n") { it.toString() }
      assertFalse("PRIVATEHASHVALUE" in text, text)
      assertFalse(secret in text, text)
    }
  }

  // ---------------------------------------------------------------------------------------------
  // upgrades
  // ---------------------------------------------------------------------------------------------

  /** Seeds the problem rows into the schema [prepare] built, migrates, and checks the result. */
  private fun upgradeWithProblemRows(prepare: () -> Unit) {
    prepare()
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), missingConstraints())
    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)

    // NavAuth reads every account, by uuid, name and Mojang UUID, and the real password verifies
    val users = UserRepositoryImpl(database())
    usersBefore.keys.forEach { assertNotNull(users.findByUserUuid(UserUuid(UUID.fromString(it)))) }
    assertEquals(uuid(1, 1), users.findByUsernameIgnoreCase("TWIN")?.uuid?.value?.toString())
    assertEquals(
      uuid(2, 1),
      users
        .findByMojangUuid(MojangId(UUID.fromString(ProblemRows.MOJANG_1)))
        ?.uuid
        ?.value
        .toString(),
    )
    val valid = assertNotNull(users.findByUserUuid(UserUuid(UUID.fromString(uuid(6, 1)))))
    val stored = assertNotNull(UserCredentialsRepositoryImpl(database()).findByUser(valid))
    assertTrue(
      BCryptCredentialsHasher()
        .verify(ProblemRows.REAL_PASSWORD, stored.hashedPassword!!.passwordHash)
    )
    assertEquals(ProblemRows.secret(4), stored.totpSecret?.value)

    // and the constraints hold from now on
    assertFailsWith<UsernameAlreadyTakenException> {
      users.insert(User.nonPremium(randomUuid(), Username("tWiN")))
    }
  }

  @Test
  fun `an upgrade from 0_3_0 (OrmLite) resolves every problem row and keeps every account`() {
    upgradeWithProblemRows { fixtures.createOrmLiteSchema() }
  }

  @Test
  fun `an upgrade from 0_4_0 (V001) resolves every problem row and keeps every account`() {
    upgradeWithProblemRows { migrate("1") }
  }

  @Test
  fun `an upgrade from the account check's release (V003) resolves every problem row`() {
    upgradeWithProblemRows { migrate("3") }
  }

  @Test
  fun `an upgrade of a database without problem rows changes no row`() {
    migrate("1")
    val user = randomUuid().value
    fixtures.insertUser(user, null, "Clean", true)
    fixtures.insertCredentials(user, ProblemRows.REAL_HASH, "BCRYPT", null)
    val users = fixtures.users()
    val credentials = fixtures.credentials()

    migrate()

    assertEquals(users, fixtures.users())
    assertEquals(credentials, fixtures.credentials())
    assertEquals(0, fixtures.countRows("navauth_credentials_orphans"))
  }

  @Test
  fun `without the constraints, lookups take the lowest uuid of duplicate rows`() {
    // a schema an older NavAuth wrote to, before the upgrade resolved it
    migrate("3")
    ProblemRows.seed(fixtures)
    val users = UserRepositoryImpl(database())

    assertEquals(uuid(1, 1), users.findByUsernameIgnoreCase("TWIN")?.uuid?.value?.toString())
    assertEquals(
      uuid(2, 1),
      users
        .findByMojangUuid(MojangId(UUID.fromString(ProblemRows.MOJANG_1)))
        ?.uuid
        ?.value
        .toString(),
    )
    assertEquals(
      uuid(3, 1),
      users
        .findByMojangUuid(MojangId(UUID.fromString(ProblemRows.MOJANG_P)))
        ?.uuid
        ?.value
        .toString(),
    )
  }

  @Test
  fun `an older NavAuth still starts on the upgraded database and writes accounts`() {
    migrate()
    // 0.4.0 shipped V001 only; Flyway ignores the versions it does not know
    val scripts = Files.createTempDirectory("navauth-0.4.0-migrations")
    val v001 = "migration/${backend.driverType.migrationDir}/V001_initial.sql"
    scripts
      .resolve("V001_initial.sql")
      .toFile()
      .writeText(requireNotNull(javaClass.classLoader.getResource(v001)).readText())
    Flyway.configure(javaClass.classLoader)
      .dataSource(dataSource)
      .locations("filesystem:$scripts")
      .table(SchemaMigrations.HISTORY_TABLE)
      .sqlMigrationSeparator("_")
      .baselineOnMigrate(true)
      .baselineVersion("1")
      .load()
      .migrate()

    val users = UserRepositoryImpl(database())
    val user = User.nonPremium(randomUuid(), Username("AfterRollback")).also { users.insert(it) }
    UserCredentialsRepositoryImpl(database()).insert(UserCredentials.create(user, password(), null))
    assertEquals(user, users.findByUserUuid(user.uuid))
  }

  @Test
  fun `a start that stopped half way through the migration finishes it on the next start`() {
    assumeTrue(
      mysqlFamily || backend.driverType == DatabaseDriverType.H2_MEM,
      "MySQL, MariaDB and H2 commit each DDL statement",
    )
    migrate("3")
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()
    // a constraint name already taken in the schema: the migration stops at the foreign key, after
    // the cleanup and the unique indexes were committed
    fixtures.executeAll(
      listOf(
        "CREATE TABLE `navauth_blocker` (`uuid` VARCHAR(48), CONSTRAINT " +
          "`navauth_credentials_user_fk` FOREIGN KEY (`uuid`) REFERENCES `navauth_users` (`uuid`))" +
          if (mysqlFamily) " ENGINE=InnoDB" else ""
      )
    )

    assertFails { migrate() }
    assertEquals(listOf(SchemaConstraints.USER_FOREIGN_KEY), missingConstraints().take(1))
    fixtures.executeAll(listOf("DROP TABLE `navauth_blocker`"))

    migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), missingConstraints())
    // the second run found nothing left to resolve: every backup row exists once
    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
  }

  private fun messages(e: Throwable): String =
    generateSequence(e) { it.cause }.take(10).mapNotNull { it.message }.joinToString("\n")

  @Test
  fun `the SQLite rebuild keeps the views, triggers and indexes that name the credentials table`() {
    assumeTrue(backend.driverType == DatabaseDriverType.SQLITE, "only SQLite rebuilds the table")
    migrate("3")
    fixtures.insertUser(uuid(9, 1), null, "Viewed", true)
    fixtures.insertCredentials(uuid(9, 1), ProblemRows.hash(91), "BCRYPT", null)
    fixtures.executeAll(
      listOf(
        "CREATE VIEW credentials_view AS SELECT uuid, algo FROM navauth_credentials",
        "CREATE VIEW credentials_count AS SELECT COUNT(*) AS n FROM credentials_view",
        "CREATE TABLE credentials_log (uuid VARCHAR, source VARCHAR)",
        "CREATE TRIGGER credentials_logged AFTER INSERT ON navauth_credentials " +
          "BEGIN INSERT INTO credentials_log VALUES (NEW.uuid, 'credentials'); END",
        "CREATE TRIGGER users_logged AFTER UPDATE ON navauth_users BEGIN INSERT INTO " +
          "credentials_log SELECT uuid, 'users' FROM navauth_credentials WHERE uuid = NEW.uuid; END",
        "CREATE INDEX credentials_by_algo ON navauth_credentials (algo)",
      )
    )
    val credentialsBefore = fixtures.credentials()

    migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), missingConstraints())
    assertEquals(credentialsBefore, fixtures.credentials())
    fun count(sql: String) = fixtures.connection { conn ->
      conn.createStatement().use {
        it.executeQuery(sql).use { rs ->
          rs.next()
          rs.getLong(1)
        }
      }
    }
    assertEquals(
      3,
      count(
        "SELECT COUNT(*) FROM sqlite_master WHERE name IN " +
          "('credentials_logged', 'users_logged', 'credentials_by_algo')"
      ),
    )
    assertEquals(1, count("SELECT n FROM credentials_count"))
    assertEquals(0, count("SELECT COUNT(*) FROM credentials_log"))
    // both triggers still fire, on the new table
    fixtures.insertUser(uuid(9, 2), null, "Logged", true)
    fixtures.insertCredentials(uuid(9, 2), ProblemRows.hash(92), "BCRYPT", null)
    fixtures.execute("UPDATE navauth_users SET credentials_required = 1 WHERE uuid = ?", uuid(9, 1))
    assertEquals(2, count("SELECT COUNT(*) FROM credentials_log"))
  }

  @Test
  fun `on SQLite a foreign key of another table to the credentials table stops before any change`() {
    assumeTrue(backend.driverType == DatabaseDriverType.SQLITE, "only SQLite rebuilds the table")
    migrate("3")
    ProblemRows.seed(fixtures)
    fixtures.executeAll(
      listOf(
        "CREATE TABLE credentials_notes (uuid VARCHAR REFERENCES navauth_credentials (uuid) " +
          "ON DELETE CASCADE, note VARCHAR)",
        "INSERT INTO credentials_notes VALUES ('${uuid(1, 1)}', 'kept')",
      )
    )
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    val error = assertFails { migrate() }

    assertTrue("credentials_notes" in messages(error), messages(error))
    assertEquals(3, schemaVersion())
    assertEquals(usersBefore, fixtures.users())
    assertEquals(credentialsBefore, fixtures.credentials())
    assertEquals(1, fixtures.countRows("credentials_notes"))
    // the admin removes the foreign key: the next start upgrades
    fixtures.executeAll(listOf("DROP TABLE credentials_notes"))
    migrate()
    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
  }

  @Test
  fun `a MySQL table that cannot index a whole name stops the upgrade before any change`() {
    assumeTrue(mysqlFamily, "the 767-byte key limit of InnoDB's COMPACT row format")
    migrate("3")
    // what MySQL 5.6 and MariaDB 10.1 created by default; their prefix index on the name is gone
    fixtures.executeAll(
      listOf(
        "DROP INDEX `navauth_users_username_lowercase_idx` ON `navauth_users`",
        "DROP INDEX `navauth_users_username_idx` ON `navauth_users`",
        "ALTER TABLE `navauth_users` CONVERT TO CHARACTER SET utf8mb4, ROW_FORMAT=COMPACT",
      )
    )
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()

    val error = assertFails { migrate() }

    assertTrue("ROW_FORMAT=DYNAMIC" in messages(error), messages(error))
    assertEquals(usersBefore, fixtures.users())
    assertEquals(credentialsBefore, fixtures.credentials())
    assertEquals(0, fixtures.countRows("navauth_credentials_orphans"))
    // the admin converts the table: the next start upgrades
    fixtures.executeAll(listOf("ALTER TABLE `navauth_users` ROW_FORMAT=DYNAMIC"))
    migrate()
    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    assertEquals(emptyList(), missingConstraints())
    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
  }

  @Test
  fun `a failed migration rolls back completely and runs again on the next start`() {
    assumeTrue(
      backend.driverType == DatabaseDriverType.POSTGRESQL ||
        backend.driverType == DatabaseDriverType.SQLITE,
      "PostgreSQL and SQLite run DDL in a transaction",
    )
    migrate("3")
    ProblemRows.seed(fixtures)
    val usersBefore = fixtures.users()
    val credentialsBefore = fixtures.credentials()
    // a trigger refuses the cleanup's first rename
    val trigger =
      if (backend.driverType == DatabaseDriverType.POSTGRESQL) {
        listOf(
          "CREATE FUNCTION navauth_block() RETURNS trigger LANGUAGE plpgsql AS " +
            "\$\$ BEGIN RAISE EXCEPTION 'blocked'; END \$\$",
          "CREATE TRIGGER navauth_block BEFORE UPDATE ON navauth_users FOR EACH ROW " +
            "EXECUTE FUNCTION navauth_block()",
        )
      } else {
        listOf(
          "CREATE TRIGGER navauth_block BEFORE UPDATE ON navauth_users " +
            "BEGIN SELECT RAISE(ABORT, 'blocked'); END"
        )
      }
    fixtures.executeAll(trigger)

    assertFails { migrate() }
    assertEquals(3, schemaVersion())
    assertEquals(usersBefore, fixtures.users())
    assertEquals(credentialsBefore, fixtures.credentials())
    assertEquals(0, fixtures.countRows("navauth_credentials_orphans"))
    fixtures.executeAll(
      if (backend.driverType == DatabaseDriverType.POSTGRESQL) {
        listOf("DROP TRIGGER navauth_block ON navauth_users", "DROP FUNCTION navauth_block()")
      } else {
        listOf("DROP TRIGGER navauth_block")
      }
    )

    migrate()

    assertEquals(SchemaFixtures.LATEST_VERSION, schemaVersion())
    ProblemRows.assertResolved(fixtures, usersBefore, credentialsBefore)
  }
}

class H2SchemaConstraintsTests : SchemaConstraintsTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteSchemaConstraintsTests : SchemaConstraintsTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlSchemaConstraintsTests : SchemaConstraintsTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbSchemaConstraintsTests : SchemaConstraintsTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlSchemaConstraintsTests : SchemaConstraintsTests() {
  override val backend = TestBackend.POSTGRESQL
}
