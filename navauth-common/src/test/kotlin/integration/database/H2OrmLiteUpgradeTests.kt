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

package integration.database

import com.zaxxer.hikari.HikariDataSource
import java.nio.file.Files
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl

/**
 * OrmLite created its H2 tables and columns with upper-case names (`NAVAUTH_USERS.PASSWORDHASH`).
 * An H2 file from before 0.4.0 must stay readable through the production JDBC URL, and a file
 * created by V001 must look the same, so that an older NavAuth still finds its tables.
 */
class H2OrmLiteUpgradeTests {

  private fun h2File(name: String): String =
    Files.createTempDirectory("navauth-h2-$name").resolve(name).toAbsolutePath().toString()

  private fun productionDataSource(file: String) =
    HikariDataSource().apply {
      driverClassName = DatabaseDriverType.H2_FILE.driverClassName
      jdbcUrl = DatabaseDriverType.H2_FILE.jdbcUrlFormat.format(file)
      username = "root"
      password = "password"
    }

  @Test
  fun `a fresh H2 database has the tables OrmLite created, so an older NavAuth can use it after a rollback`() {
    val file = h2File("fresh")
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Fresh"))
    productionDataSource(file).use { dataSource ->
      SchemaMigrations.migrate(dataSource, DatabaseDriverType.H2_FILE)
      val database = DatabaseManager.connectExposed(dataSource)
      UserRepositoryImpl(database).insert(user)
      UserCredentialsRepositoryImpl(database)
        .insert(
          UserCredentials.create(
            user,
            HashedPassword(PasswordHash("\$2a\$10\$freshhash"), HashingAlgorithm.BCRYPT),
            null,
          )
        )
      dataSource.connection.use { conn ->
        val tables =
          conn.metaData.getTables(null, "PUBLIC", "%", arrayOf("TABLE")).use { rs ->
            buildSet { while (rs.next()) add(rs.getString("TABLE_NAME")) }
          }
        assertEquals(
          setOf(
            "NAVAUTH_USERS",
            "NAVAUTH_CREDENTIALS",
            "NAVAUTH_CREDENTIALS_ORPHANS",
            SchemaMigrations.HISTORY_TABLE,
          ),
          tables,
        )
      }
    }

    // NavAuth 0.3.0 after a rollback: OrmLite's plain URL, its create-if-missing statements and
    // its queries (backticks, which H2 reads like unquoted names)
    DriverManager.getConnection("jdbc:h2:$file", "root", "password").use { conn ->
      conn.createStatement().use { stmt ->
        stmt.execute(
          "CREATE TABLE IF NOT EXISTS `navauth_users` (`uuid` VARCHAR(48) , `mojang_uuid` " +
            "VARCHAR(48) , `username` VARCHAR(255) NOT NULL , `username_lowercase` VARCHAR(255) " +
            "NOT NULL , `credentials_required` BOOLEAN NOT NULL , PRIMARY KEY (`uuid`) )"
        )
        stmt.execute(
          "CREATE TABLE IF NOT EXISTS `navauth_credentials` (`uuid` VARCHAR(48) , " +
            "`passwordHash` VARCHAR(255) , `algo` VARCHAR(100) , `twoFactorSecret` VARCHAR(255) , " +
            "PRIMARY KEY (`uuid`) )"
        )
        // the session log, which V001 does not create
        stmt.execute(
          "CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR(48) NOT NULL , " +
            "`joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT )"
        )
        stmt.execute(
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_left_at_idx` ON " +
            "`navauth_users_sessions` ( `left_at` )"
        )
        stmt.execute(
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_uuid_idx` ON " +
            "`navauth_users_sessions` ( `uuid` )"
        )
        stmt
          .executeQuery("SELECT `uuid` FROM `navauth_users` WHERE `username_lowercase` = 'fresh'")
          .use {
            assertTrue(it.next())
            assertEquals(user.uuid.value.toString(), it.getString(1))
          }
        stmt
          .executeQuery(
            "SELECT `algo` FROM `navauth_credentials` WHERE `uuid` = '${user.uuid.value}'"
          )
          .use {
            assertTrue(it.next())
            assertEquals("BCRYPT", it.getString(1))
          }
      }
    }

    // and the upgrade again: still one set of tables (0.3.0's session log added), the account is
    // found
    productionDataSource(file).use { dataSource ->
      SchemaMigrations.migrate(dataSource, DatabaseDriverType.H2_FILE)
      assertNotNull(
        UserRepositoryImpl(DatabaseManager.connectExposed(dataSource)).findByUserUuid(user.uuid)
      )
      dataSource.connection.use { conn ->
        val tables =
          conn.metaData.getTables(null, "PUBLIC", "%", arrayOf("TABLE")).use { rs ->
            buildSet { while (rs.next()) add(rs.getString("TABLE_NAME")) }
          }
        assertEquals(
          setOf(
            "NAVAUTH_USERS",
            "NAVAUTH_CREDENTIALS",
            "NAVAUTH_CREDENTIALS_ORPHANS",
            "NAVAUTH_USERS_SESSIONS",
            SchemaMigrations.HISTORY_TABLE,
          ),
          tables,
        )
      }
    }
  }

  @Test
  fun `OrmLite H2 file with upper-case names is baselined and every row stays readable`() {
    val file = Files.createTempDirectory("navauth-h2-ormlite").resolve("legacy").toAbsolutePath()
    HikariDataSource()
      .apply {
        driverClassName = DatabaseDriverType.H2_FILE.driverClassName
        jdbcUrl = DatabaseDriverType.H2_FILE.jdbcUrlFormat.format(file.toString())
        username = "root"
        password = "password"
      }
      .use { dataSource ->
        val crackedUuid = UUID.randomUUID()
        val premiumUuid = UUID.randomUUID()
        val mojangUuid = UUID.randomUUID()
        dataSource.connection.use { conn ->
          conn.createStatement().use { stmt ->
            // the DDL OrmLite 6.1 generated on H2 (unquoted, so stored upper case)
            stmt.execute(
              "CREATE TABLE NAVAUTH_USERS (UUID VARCHAR(48) NOT NULL, MOJANG_UUID VARCHAR(48), " +
                "USERNAME VARCHAR(255) NOT NULL, USERNAME_LOWERCASE VARCHAR(255) NOT NULL, " +
                "CREDENTIALS_REQUIRED BOOLEAN NOT NULL, PRIMARY KEY (UUID))"
            )
            stmt.execute(
              "CREATE TABLE NAVAUTH_CREDENTIALS (UUID VARCHAR(48) NOT NULL, " +
                "PASSWORDHASH VARCHAR(255), ALGO VARCHAR(100), TWOFACTORSECRET VARCHAR(255), " +
                "PRIMARY KEY (UUID))"
            )
            stmt.execute(
              "CREATE TABLE NAVAUTH_USERS_SESSIONS (UUID VARCHAR(48) NOT NULL, " +
                "JOINED_AT BIGINT NOT NULL, LEFT_AT BIGINT NOT NULL, IP BIGINT)"
            )
            stmt.execute(
              "INSERT INTO NAVAUTH_USERS VALUES " +
                "('$crackedUuid', NULL, 'Cracked', 'cracked', TRUE), " +
                "('$premiumUuid', '$mojangUuid', 'Premium', 'premium', FALSE)"
            )
            stmt.execute(
              "INSERT INTO NAVAUTH_CREDENTIALS VALUES " +
                "('$crackedUuid', '\$2a\$10\$legacyhash', 'BCRYPT', 'JBSWY3DPEHPK3PXP')"
            )
            stmt.execute("INSERT INTO NAVAUTH_USERS_SESSIONS VALUES ('$crackedUuid', 1, 2, NULL)")
          }
        }

        SchemaMigrations.migrate(dataSource, DatabaseDriverType.H2_FILE)

        assertEquals(
          SchemaFixtures.LATEST_VERSION,
          SchemaMigrations.schemaVersion(dataSource, DatabaseDriverType.H2_FILE)?.toInt(),
        )
        val database = DatabaseManager.connectExposed(dataSource)
        val users = UserRepositoryImpl(database)
        val cracked = assertNotNull(users.findByUsernameIgnoreCase("CRACKED"))
        assertEquals(UserUuid(crackedUuid), cracked.uuid)
        assertTrue(cracked.credentialsRequired)
        val premium = assertNotNull(users.findByMojangUuid(MojangId(mojangUuid)))
        assertEquals(UserUuid(premiumUuid), premium.uuid)
        val credentials = assertNotNull(UserCredentialsRepositoryImpl(database).findByUser(cracked))
        assertEquals(HashingAlgorithm.BCRYPT, credentials.hashedPassword!!.algo)
        assertTrue(credentials.isTwoFactorEnabled)
        dataSource.connection.use { conn ->
          conn.createStatement().use { stmt ->
            stmt.executeQuery("SELECT COUNT(*) FROM NAVAUTH_USERS_SESSIONS").use { rs ->
              rs.next()
              assertEquals(1, rs.getInt(1))
            }
          }
        }
      }
  }
}
