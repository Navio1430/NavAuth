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

package pl.spcode.navauth.common.infra.database

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import eu.okaeri.configs.annotation.Header

// the header is written only when this is the root of a file (database.yml), not as a section
@Header(
  "NavAuth database connection.",
  "https://navio1430.github.io/NavAuth/docs/general/database.html",
)
open class DatabaseConfig : OkaeriConfig() {

  @Comment(
    "Database driver type. Available drivers:",
    " - H2_FILE (File-based database, USE FOR SMALL ENVIRONMENTS OR TESTING)",
    " - SQLITE (File-based database, USE FOR SMALL ENVIRONMENTS OR TESTING)",
    " - MYSQL",
    " - MARIADB (We use the same driver as for MYSQL. Both should be protocol compatible)",
    " - POSTGRESQL",
  )
  var driverType: DatabaseDriverType = DatabaseDriverType.H2_FILE
    protected set

  @Comment("Connection pool size")
  var poolSize: Int = 5
    protected set

  @Comment(
    "Connection timeout in milliseconds.",
    "This is the maximum time to wait for a connection from the pool.",
  )
  var connectionTimeout: Long = 30000
    protected set

  @Comment("Database username that should be used.")
  var username: String = "root"
    protected set

  @Comment("Password to authenticate with the provided username.")
  var password: String = "password"
    protected set

  @Comment("Hostname (ip/domain) of the database.", "Not applicable for H2_FILE or SQLITE.")
  var hostname: String = "localhost"
    protected set

  @Comment(
    "Port number of the database server. Common ports:",
    " - H2_FILE: Not applicable",
    " - SQLITE: Not applicable",
    " - MYSQL: 3306",
    " - MARIADB: 3306",
    " - POSTGRESQL: 5432",
  )
  var port: Int = 0
    protected set

  @Comment(
    "Should SSL be enabled? Applicable types:",
    " - MYSQL",
    " - MARIADB",
    " - POSTGRESQL",
    "MYSQL and MARIADB with ssl: false allow the driver to fetch the server's public key",
    "(allowPublicKeyRetrieval=true), which MySQL 8 needs to log in without TLS. Use ssl: true",
    "when the connection to the database crosses an untrusted network.",
  )
  var ssl: Boolean = false

  @Comment(
    "Database name.",
    " - H2_FILE:",
    " - SQLITE: If you're using SQLite or H2, this property",
    "   specifies the database filename e.g., database.db",
  )
  var database: String = "default"
    protected set
}
