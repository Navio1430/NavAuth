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

enum class DatabaseDriverType(
  val driverClassName: String,
  val jdbcUrlFormat: String,
  val migrationDir: String,
) {

  // H2 and the OrmLite -> Exposed move (0.3.0 -> 0.4.0): OrmLite (0.3.0) wrote unquoted names,
  // which H2 stores in upper case (NAVAUTH_USERS.PASSWORDHASH). V001 runs the same statements, so
  // H2 files from 0.3.0 and fresh ones have the same upper-case tables, and 0.3.0 still finds them
  // after a rollback. Exposed quotes names as written ("navauth_users", "passwordHash"), and
  // quoted names are case-sensitive in H2: CASE_INSENSITIVE_IDENTIFIERS=TRUE lets them match the
  // upper-case tables and columns. Every NavAuth H2 file needs it; never remove it.

  /** in-memory database, jdbc:h2:mem:database_name */
  H2_MEM("org.h2.Driver", "jdbc:h2:mem:%s;CASE_INSENSITIVE_IDENTIFIERS=TRUE", "h2"),

  /** file-based database, jdbc:h2:database_path */
  H2_FILE("org.h2.Driver", "jdbc:h2:%s;CASE_INSENSITIVE_IDENTIFIERS=TRUE", "h2"),

  /** works for both mysql and mariadb */
  MYSQL("com.mysql.cj.jdbc.Driver", "jdbc:mysql://%s:%s/%s?%s", "mysql"),
  MARIADB(MYSQL.driverClassName, MYSQL.jdbcUrlFormat, "mariadb"),
  SQLITE("org.sqlite.JDBC", "jdbc:sqlite:%s", "sqlite"),
  POSTGRESQL("org.postgresql.Driver", "jdbc:postgresql://%s:%s/%s?sslmode=%s", "postgresql");

  companion object {
    /**
     * URL parameters of the MySQL driver (MYSQL and MARIADB). Without TLS, MySQL 8's default
     * authentication (`caching_sha2_password`) sends the password encrypted with the server's RSA
     * public key, which the driver may only fetch with `allowPublicKeyRetrieval`; otherwise the
     * first connection after a server start fails with "Public Key Retrieval is not allowed".
     */
    fun mysqlUrlParams(ssl: Boolean): String {
      return if (ssl) "sslMode=REQUIRED" else "sslMode=DISABLED&allowPublicKeyRetrieval=true"
    }

    fun sslParamForPostgreSQL(enabled: Boolean): String {
      return if (enabled) "require" else "disable"
    }
  }
}
