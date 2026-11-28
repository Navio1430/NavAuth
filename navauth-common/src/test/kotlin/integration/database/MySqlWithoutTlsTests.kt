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
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.shared.PluginDirectory

/**
 * `ssl: false` on MySQL 8.4, whose default authentication (`caching_sha2_password`) needs the
 * server's public key on the first login of a user after a server start.
 */
@Testcontainers(disabledWithoutDocker = true)
class MySqlWithoutTlsTests {

  @Test
  fun `NavAuth logs in without TLS when the server has no cached login, as after a restart`() {
    TestDatabase(TestBackend.MYSQL).use { database ->
      val directory = Files.createTempDirectory("navauth-mysql-no-tls")
      val config = database.navAuthConfig(directory)
      assertEquals(false, config.ssl)
      // the container's own startup check logged in already; forget it, as a restart does
      database.runAsRoot("FLUSH PRIVILEGES")

      // without allowPublicKeyRetrieval the driver is refused, so the login below is a real one
      val refused =
        assertThrows<SQLException> {
          DriverManager.getConnection(
              "jdbc:mysql://${config.hostname}:${config.port}/${config.database}?sslMode=DISABLED",
              config.username,
              config.password,
            )
            .close()
        }
      assertContains(refused.message.orEmpty(), "Public Key Retrieval")

      val manager = DatabaseManager(config, PluginDirectory(directory))
      try {
        manager.connectAndInit("NavAuth-test-pool")
        manager.dataSource.connection.use { connection ->
          connection.createStatement().use { statement ->
            statement.executeQuery("SELECT COUNT(*) FROM navauth_users").use { rows ->
              rows.next()
              assertEquals(0, rows.getInt(1))
            }
          }
        }
      } finally {
        manager.closeConnections()
      }
    }
  }
}
