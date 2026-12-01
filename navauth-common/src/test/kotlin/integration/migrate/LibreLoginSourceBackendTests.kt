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

import at.favre.lib.crypto.bcrypt.BCrypt
import com.google.inject.Guice
import integration.database.TestBackend
import integration.database.TestDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Timestamp
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import module.TestsConfigModule
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.application.validator.UsernameValidator
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.UsernamesConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.persistence.impl.common.TransactionServiceImpl
import pl.spcode.navauth.common.migrate.migrator.MigrationChunkResult
import pl.spcode.navauth.common.migrate.migrator.librelogin.LibreLoginMigrator
import pl.spcode.navauth.common.module.DataPersistenceModule
import pl.spcode.navauth.common.module.ExecutorsModule
import pl.spcode.navauth.common.shared.PluginDirectory
import utils.generateRandomString

/**
 * LibreLogin migration from a `librepremium_data` table created with LibreLogin 0.24.0's own
 * statements, on every database LibreLogin supports, into NavAuth. Every imported account is then
 * checked with its password through NavAuth's hasher for the stored algorithm, as a login does.
 *
 * Hash fixtures follow LibreLogin's crypto providers: BCrypt-2A (at.favre bcrypt, cost 10, split
 * into `cost$hash` and the salt), Argon-2ID (BouncyCastle, m=16384, t=2, no parallelism set,
 * 32-byte hash, `19,2,16384$<Base64>` and a Base64 salt), and the SHA forms with values computed
 * independently with Python's hashlib (see LibreLoginImportedHashesTests).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class LibreLoginSourceBackendTests {

  // the NavAuth side, set up like DataPersistenceTestExtension (which injects only fields declared
  // in the concrete class)
  private lateinit var users: UserRepository
  private lateinit var credentials: UserCredentialsRepository
  private lateinit var databaseManager: DatabaseManager

  protected abstract val backend: TestBackend

  private var testDatabase: TestDatabase? = null
  private lateinit var directory: Path
  private lateinit var sqliteFile: Path

  @BeforeAll
  fun start() {
    val injector =
      Guice.createInjector(TestsConfigModule(), DataPersistenceModule(), ExecutorsModule())
    databaseManager = injector.getInstance(DatabaseManager::class.java).also { it.connectAndInit() }
    users = injector.getInstance(UserRepository::class.java)
    credentials = injector.getInstance(UserCredentialsRepository::class.java)
    directory = Files.createTempDirectory("librelogin-source")
    sqliteFile = directory.resolve("librelogin.db")
    if (backend != TestBackend.SQLITE) testDatabase = TestDatabase(backend)
  }

  @AfterAll
  fun stop() {
    testDatabase?.close()
    databaseManager.closeConnections()
  }

  private fun sourceConnection(): Connection =
    testDatabase?.dataSource?.connection ?: DriverManager.getConnection("jdbc:sqlite:$sqliteFile")

  private fun sourceConfig(): DatabaseConfig =
    testDatabase?.navAuthConfig(directory) ?: SqliteSourceConfig(sqliteFile)

  private class Row(
    val nickname: String,
    val hashedPassword: String? = null,
    val salt: String? = null,
    val algo: String? = null,
    val secret: String? = null,
    val premiumUuid: String? = null,
    val uuid: UUID = UUID.randomUUID(),
  )

  /** LibreLogin's `validateSchema`; [withLaterColumns] false is a table from before 2FA. */
  private fun createSource(rows: List<Row>, withLaterColumns: Boolean = true) {
    sourceConnection().use { connection ->
      connection.createStatement().use { statement ->
        statement.execute("DROP TABLE IF EXISTS librepremium_data")
        statement.execute(
          "CREATE TABLE IF NOT EXISTS librepremium_data(" +
            "uuid VARCHAR(255) NOT NULL PRIMARY KEY," +
            "premium_uuid VARCHAR(255) UNIQUE," +
            "hashed_password VARCHAR(255)," +
            "salt VARCHAR(255)," +
            "algo VARCHAR(255)," +
            "last_nickname VARCHAR(255) NOT NULL UNIQUE," +
            "joined TIMESTAMP NULL DEFAULT NULL," +
            "last_seen TIMESTAMP NULL DEFAULT NULL," +
            "last_server VARCHAR(255)" +
            ")"
        )
        if (withLaterColumns) {
          listOf(
              "secret VARCHAR(255) NULL DEFAULT NULL",
              "ip VARCHAR(255) NULL DEFAULT NULL",
              "last_authentication TIMESTAMP NULL DEFAULT NULL",
              "email VARCHAR(255) NULL DEFAULT NULL",
            )
            .forEach { statement.execute("ALTER TABLE librepremium_data ADD COLUMN $it") }
        }
      }
      val columns =
        "uuid, premium_uuid, hashed_password, salt, algo, last_nickname, joined, last_seen" +
          if (withLaterColumns) ", secret" else ""
      val placeholders = List(if (withLaterColumns) 9 else 8) { "?" }.joinToString()
      connection
        .prepareStatement("INSERT INTO librepremium_data ($columns) VALUES ($placeholders)")
        .use { insert ->
          val now = Timestamp(System.currentTimeMillis())
          rows.forEach { row ->
            insert.setString(1, row.uuid.toString())
            insert.setString(2, row.premiumUuid)
            insert.setString(3, row.hashedPassword)
            insert.setString(4, row.salt)
            insert.setString(5, row.algo)
            insert.setString(6, row.nickname)
            insert.setTimestamp(7, now)
            insert.setTimestamp(8, now)
            if (withLaterColumns) insert.setString(9, row.secret)
            insert.addBatch()
          }
          insert.executeBatch()
        }
    }
  }

  /** Runs the migration chunk by chunk, as `/migration start` does. */
  private fun migrate(chunkSize: Long = 200): MigrationChunkResult {
    val migrator =
      LibreLoginMigrator(
        users,
        credentials,
        UsernameValidator(UsernamesConfig()),
        TransactionServiceImpl(databaseManager),
        MigrationConfig().apply { sourceDatabaseConfig = sourceConfig() },
        PluginDirectory(directory),
      )
    try {
      migrator.init()
      var offset = 0L
      var migrated = 0L
      var skipped = 0L
      while (true) {
        val chunk = migrator.migrateNext(offset, chunkSize)
        if (chunk.read <= 0) break
        offset += chunk.read
        migrated += chunk.migrated
        skipped += chunk.skipped
      }
      return MigrationChunkResult(read = offset, migrated = migrated, skipped = skipped)
    } finally {
      migrator.sourceDatabaseManager.closeConnections()
    }
  }

  private fun name() = generateRandomString(12, withNumbers = false)

  /** A row the way LibreLogin's BCrypt-2A provider stores it. */
  private fun bcryptRow(password: String, nickname: String = name()): Row {
    val raw = BCrypt.with(BCrypt.Version.VERSION_2A).hashToString(10, password.toCharArray())
    val parts = raw.split("$") // "", "2a", "10", salt + hash
    return Row(nickname, "${parts[2]}$${parts[3].substring(22)}", parts[3].take(22), "BCrypt-2A")
  }

  /** A row the way LibreLogin's Argon-2ID provider stores it. */
  private fun argon2Row(password: String): Row {
    val salt = ByteArray(16) { (it * 7 + 3).toByte() }
    val parameters =
      Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withSalt(salt)
        .withMemoryAsKB(1 shl 14)
        .withIterations(2)
        .build()
    val hash = ByteArray(32)
    Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password.toCharArray(), hash)
    val encoder = Base64.getEncoder()
    return Row(
      name(),
      "${parameters.version},${parameters.iterations},${parameters.memory}$" +
        encoder.encodeToString(hash),
      encoder.encodeToString(salt),
      "Argon-2ID",
    )
  }

  private fun assertLogsIn(row: Row, algorithm: HashingAlgorithm, password: String) {
    val user = assertNotNull(users.findByUserUuid(UserUuid(row.uuid)), row.nickname)
    val hashedPassword = assertNotNull(credentials.findByUser(user)?.hashedPassword, row.nickname)
    assertEquals(algorithm, hashedPassword.algo, row.nickname)
    val hasher = CredentialsHasherFactory(PasswordsConfig()).createHasher(hashedPassword.algo)
    assertTrue(hasher.verify(password, hashedPassword.passwordHash), "${row.nickname} right")
    assertFalse(hasher.verify(password + "x", hashedPassword.passwordHash), "${row.nickname} wrong")
  }

  @Test
  fun `every hash form LibreLogin writes is imported and logs in with its password`() {
    val bcrypt = bcryptRow("Secret123")
    val argon2 = argon2Row("Secret123")
    val sha256 =
      Row(
        name(),
        "bc81bfd344ee5d0d85ad39ea5577dde2bc4da4090d632f02f0bb6e45719ba6b4",
        "f2d8a9c3b1e7d40a6c9e2f1b8d3a7c5",
        "SHA-256",
      )
    val sha256WithoutSalt =
      Row(
        name(),
        "2ed06766795d58a4f22d511a672f20a6b096d3fe5b56af3a744678a9a356fd82",
        null,
        "SHA-256",
      )
    val sha512NonAscii =
      Row(
        name(),
        "dd72aab5a1d227b67e3c0065f28123168d021a91d99ccbb8c96cc6b2a246cededd756ec12e0c03de830d" +
          "1ebecad6dac94a2753e33504ef61ef5b5c8376ab7bbd",
        "0a1b2c3d4e5f60718293a4b5c6d7e8f9",
        "SHA-512",
      )
    val logit =
      Row(
        name(),
        "e617eed2d9d99acb3e03afd23e6ee79a62bf31f22d5d9f16bb3a9f562335c39e",
        "Xy7\$Qp-salt",
        "LOGIT-SHA-256",
      )
    val logitWithoutSalt =
      Row(
        name(),
        "2ed06766795d58a4f22d511a672f20a6b096d3fe5b56af3a744678a9a356fd82",
        null,
        "LOGIT-SHA-256",
      )
    val crackedWithTwoFactorOnly = Row(name(), secret = "JBSWY3DPEHPK3PXP")
    val premiumWithPasswordAndTwoFactor =
      bcryptRow("Secret123").let {
        Row(
          it.nickname,
          it.hashedPassword,
          it.salt,
          it.algo,
          "JBSWY3DPEHPK3PXP",
          UUID.randomUUID().toString(),
        )
      }
    val rows =
      listOf(
        bcrypt,
        argon2,
        sha256,
        sha256WithoutSalt,
        sha512NonAscii,
        logit,
        logitWithoutSalt,
        crackedWithTwoFactorOnly,
        premiumWithPasswordAndTwoFactor,
      )
    createSource(rows)

    assertEquals(MigrationChunkResult(read = 9, migrated = 9, skipped = 0), migrate())

    assertLogsIn(bcrypt, HashingAlgorithm.BCRYPT, "Secret123")
    assertLogsIn(argon2, HashingAlgorithm.ARGON2, "Secret123")
    assertLogsIn(sha256, HashingAlgorithm.LIBRELOGIN_SHA256, "Secret123")
    assertLogsIn(sha256WithoutSalt, HashingAlgorithm.LIBRELOGIN_SHA256, "Secret123")
    assertLogsIn(sha512NonAscii, HashingAlgorithm.LIBRELOGIN_SHA512, "Zażółć1")
    assertLogsIn(logit, HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256, "Secret123")
    assertLogsIn(logitWithoutSalt, HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256, "Secret123")

    val twoFactorOnly = assertNotNull(users.findByUserUuid(UserUuid(crackedWithTwoFactorOnly.uuid)))
    val twoFactorCredentials = assertNotNull(credentials.findByUser(twoFactorOnly))
    assertNull(twoFactorCredentials.hashedPassword)
    assertTrue(twoFactorCredentials.isTwoFactorEnabled)

    // a premium player keeps only the 2FA secret, never LibreLogin's password
    val premium =
      assertNotNull(users.findByUserUuid(UserUuid(premiumWithPasswordAndTwoFactor.uuid)))
    assertTrue(premium.isPremium)
    val premiumCredentials = assertNotNull(credentials.findByUser(premium))
    assertNull(premiumCredentials.hashedPassword)
    assertTrue(premiumCredentials.isTwoFactorEnabled)
  }

  @Test
  fun `rows that cannot be imported are skipped and the others are imported`() {
    val good = bcryptRow("Secret123")
    val unknownAlgorithmWithTwoFactor =
      Row(name(), "abcdef", "salt", "MD5", secret = "JBSWY3DPEHPK3PXP")
    val logitSha512 = Row(name(), "ab".repeat(64), "salt", "LOGIT-SHA-512")
    val bcryptWithoutSalt =
      bcryptRow("Secret123").let { Row(it.nickname, it.hashedPassword, null, it.algo) }
    val shaNotHex = Row(name(), "not-a-hex-hash", "salt", "SHA-256")
    val emptyPremiumUuid =
      bcryptRow("Secret123").let {
        Row(it.nickname, it.hashedPassword, it.salt, it.algo, premiumUuid = "")
      }
    val shortSecret = Row(name(), secret = "JBSWY3DP")
    createSource(
      listOf(
        good,
        unknownAlgorithmWithTwoFactor,
        logitSha512,
        bcryptWithoutSalt,
        shaNotHex,
        emptyPremiumUuid,
        shortSecret,
      )
    )

    assertEquals(MigrationChunkResult(read = 7, migrated = 1, skipped = 6), migrate())

    assertLogsIn(good, HashingAlgorithm.BCRYPT, "Secret123")
    listOf(unknownAlgorithmWithTwoFactor, logitSha512, bcryptWithoutSalt, shaNotHex, shortSecret)
      .forEach { assertNull(users.findByUserUuid(UserUuid(it.uuid)), it.nickname) }
    assertNull(users.findByUserUuid(UserUuid(emptyPremiumUuid.uuid)))
  }

  @Test
  fun `a table from a LibreLogin version without 2FA (no secret column) is imported`() {
    val bcrypt = bcryptRow("Secret123")
    createSource(listOf(bcrypt), withLaterColumns = false)

    assertEquals(MigrationChunkResult(read = 1, migrated = 1, skipped = 0), migrate())

    assertLogsIn(bcrypt, HashingAlgorithm.BCRYPT, "Secret123")
  }

  @Test
  fun `names that differ only in letter case keep the row with the lowest uuid`() {
    // MySQL and MariaDB compare names case-insensitively, so LibreLogin cannot store both there
    assumeTrue(backend == TestBackend.SQLITE || backend == TestBackend.POSTGRESQL)
    val nickname = name()
    val (lowUuid, highUuid) = List(2) { UUID.randomUUID() }.sortedBy { it.toString() }
    val first =
      bcryptRow("Secret123", nickname.lowercase()).let {
        Row(it.nickname, it.hashedPassword, it.salt, it.algo, uuid = lowUuid)
      }
    val second =
      bcryptRow("Other1234", nickname.uppercase()).let {
        Row(it.nickname, it.hashedPassword, it.salt, it.algo, uuid = highUuid)
      }
    createSource(listOf(second, first))

    assertEquals(MigrationChunkResult(read = 2, migrated = 1, skipped = 1), migrate())

    assertLogsIn(first, HashingAlgorithm.BCRYPT, "Secret123")
    assertNull(users.findByUserUuid(UserUuid(second.uuid)))
    assertEquals(
      first.uuid,
      assertNotNull(users.findByUsernameIgnoreCase(Username(nickname).value)).uuid.value,
    )
  }

  @Test
  fun `a large table goes in chunks with a damaged row in the middle, and a second run imports nothing`() {
    val password = "Secret123"
    val rows =
      List(450) {
        if (it == 225) Row(name(), "not-a-hex-hash", "salt", "SHA-256")
        else
          Row(
            name(),
            "2ed06766795d58a4f22d511a672f20a6b096d3fe5b56af3a744678a9a356fd82",
            null,
            "SHA-256",
          )
      }
    createSource(rows)

    assertEquals(MigrationChunkResult(read = 450, migrated = 449, skipped = 1), migrate())
    assertLogsIn(rows.first(), HashingAlgorithm.LIBRELOGIN_SHA256, password)
    assertLogsIn(rows.last(), HashingAlgorithm.LIBRELOGIN_SHA256, password)

    assertEquals(MigrationChunkResult(read = 450, migrated = 0, skipped = 450), migrate())
  }
}

class SqliteLibreLoginSourceTests : LibreLoginSourceBackendTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlLibreLoginSourceTests : LibreLoginSourceBackendTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbLibreLoginSourceTests : LibreLoginSourceBackendTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlLibreLoginSourceTests : LibreLoginSourceBackendTests() {
  override val backend = TestBackend.POSTGRESQL
}
