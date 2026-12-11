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

package pl.spcode.navauth.common.infra.database.integrity

import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types

/** The database behind a JDBC connection, as far as NavAuth's plain SQL has to tell them apart. */
enum class SqlFamily {
  H2,
  /** MySQL and MariaDB: NavAuth reaches both through the MySQL driver. */
  MYSQL,
  POSTGRESQL,
  SQLITE;

  companion object {
    fun of(connection: Connection): SqlFamily {
      val product = connection.metaData.databaseProductName.lowercase()
      return when {
        "postgres" in product -> POSTGRESQL
        "sqlite" in product -> SQLITE
        "h2" in product -> H2
        "mysql" in product || "mariadb" in product -> MYSQL
        else -> error("NavAuth does not support the database '$product'")
      }
    }
  }
}

/**
 * Plain JDBC on one connection, for code that runs where Exposed does not (a Flyway migration) or
 * that must see every row as stored, even rows Exposed cannot map.
 *
 * SQL is written with backticks around names: H2 reads them like unquoted names (upper case, as the
 * tables are), MySQL and SQLite quote with them, and PostgreSQL gets double quotes instead (its
 * tables and the camelCase columns are lower/mixed case, created quoted). Never put a backtick into
 * a string literal.
 */
class Jdbc(val connection: Connection) {

  val family: SqlFamily = SqlFamily.of(connection)

  fun sql(text: String): String =
    if (family == SqlFamily.POSTGRESQL) text.replace('`', '"') else text

  fun <T> query(text: String, vararg params: Any?, row: (ResultSet) -> T): List<T> =
    connection.prepareStatement(sql(text)).use { stmt ->
      bind(stmt, params)
      stmt.executeQuery().use { rs -> buildList { while (rs.next()) add(row(rs)) } }
    }

  fun long(text: String, vararg params: Any?): Long =
    query(text, *params) { it.getLong(1) }.single()

  fun update(text: String, vararg params: Any?): Int =
    connection.prepareStatement(sql(text)).use { stmt ->
      bind(stmt, params)
      stmt.executeUpdate()
    }

  /** Looks the table up in the current catalog and schema, in both letter cases (H2: upper). */
  fun tableExists(table: String): Boolean {
    val meta = connection.metaData
    val schema = runCatching { connection.schema }.getOrNull()
    return listOf(table, table.uppercase()).distinct().any { name ->
      meta.getTables(connection.catalog, schema, name, null).use { it.next() }
    }
  }

  /** Runs DDL or other statements without parameters. */
  fun execute(text: String) {
    connection.createStatement().use { it.execute(sql(text)) }
  }

  private fun bind(stmt: java.sql.PreparedStatement, params: Array<out Any?>) {
    params.forEachIndexed { i, param ->
      when (param) {
        null -> stmt.setNull(i + 1, Types.VARCHAR)
        is Boolean -> stmt.setBoolean(i + 1, param)
        is Long -> stmt.setLong(i + 1, param)
        is Int -> stmt.setInt(i + 1, param)
        else -> stmt.setString(i + 1, param.toString())
      }
    }
  }
}
