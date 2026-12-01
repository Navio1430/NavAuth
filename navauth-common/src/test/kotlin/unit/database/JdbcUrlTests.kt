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

package unit.database

import integration.database.TestDatabaseConfig
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.shared.PluginDirectory

class JdbcUrlTests :
  FunSpec({
    fun url(driverType: DatabaseDriverType, ssl: Boolean): String =
      DatabaseManager(
          TestDatabaseConfig(driverType, "navauth", "db.example", 3306, ssl = ssl),
          PluginDirectory(Files.createTempDirectory("navauth")),
        )
        .jdbcUrl()

    test("MYSQL and MARIADB without TLS may fetch the server's public key") {
      listOf(DatabaseDriverType.MYSQL, DatabaseDriverType.MARIADB).forEach {
        url(it, ssl = false) shouldBe
          "jdbc:mysql://db.example:3306/navauth?sslMode=DISABLED&allowPublicKeyRetrieval=true"
      }
    }

    test("MYSQL and MARIADB with TLS require it and do not fetch the public key") {
      listOf(DatabaseDriverType.MYSQL, DatabaseDriverType.MARIADB).forEach {
        url(it, ssl = true) shouldBe "jdbc:mysql://db.example:3306/navauth?sslMode=REQUIRED"
      }
    }

    test("POSTGRESQL keeps its sslmode parameter") {
      url(DatabaseDriverType.POSTGRESQL, ssl = false) shouldBe
        "jdbc:postgresql://db.example:3306/navauth?sslmode=disable"
      url(DatabaseDriverType.POSTGRESQL, ssl = true) shouldBe
        "jdbc:postgresql://db.example:3306/navauth?sslmode=require"
    }
  })
