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

import java.sql.Connection
import java.sql.Types
import javax.sql.DataSource
import pl.spcode.navauth.common.infra.database.DatabaseDriverType

/**
 * Plain SQL on a test schema: the tables as stored, including rows NavAuth's repositories never
 * write (duplicates, orphans, broken credentials), and the schema of older releases.
 */
class SchemaFixtures(val dataSource: DataSource, val driverType: DatabaseDriverType) {

  companion object {
    /** The newest migration's version: every install and upgrade ends there. */
    const val LATEST_VERSION = 4
  }

  data class UserRow(
    val uuid: String,
    val mojangUuid: String?,
    val username: String,
    val usernameLowercase: String,
    val credentialsRequired: Boolean,
  )

  data class CredentialsRow(
    val uuid: String?,
    val passwordHash: String?,
    val algo: String?,
    val twoFactorSecret: String?,
  )

  data class BackupRow(val credentials: CredentialsRow, val reason: String)

  fun <T> connection(block: (Connection) -> T): T = dataSource.connection.use(block)

  /**
   * Drops every view and table of the schema (children first: a later pass drops what an FK held).
   */
  fun emptySchema() {
    repeat(3) {
      connection { conn ->
        val q = conn.metaData.identifierQuoteString.trim()
        val schema = runCatching { conn.schema }.getOrNull()
        val objects =
          conn.metaData.getTables(conn.catalog, schema, "%", arrayOf("VIEW", "TABLE")).use { rs ->
            buildList {
              while (rs.next()) add(rs.getString("TABLE_NAME") to rs.getString("TABLE_TYPE"))
            }
          }
        objects
          .filterNot { (name, _) -> name.startsWith("sqlite_") }
          .sortedBy { (_, type) -> if (type == "VIEW") 0 else 1 }
          .forEach { (name, type) ->
            val kind = if (type == "VIEW") "VIEW" else "TABLE"
            runCatching { conn.createStatement().use { it.execute("DROP $kind $q$name$q") } }
          }
      }
    }
  }

  /** Runs [sql] with every `"` replaced by the database's identifier quote. */
  fun execute(sql: String, vararg params: Any?) = connection { conn ->
    val q = conn.metaData.identifierQuoteString.trim()
    conn.prepareStatement(sql.replace("\"", q)).use { stmt ->
      params.forEachIndexed { i, param ->
        when (param) {
          null -> stmt.setNull(i + 1, Types.VARCHAR)
          is Boolean -> stmt.setBoolean(i + 1, param)
          is Long -> stmt.setLong(i + 1, param)
          else -> stmt.setString(i + 1, param.toString())
        }
      }
      stmt.execute()
    }
  }

  fun executeAll(statements: List<String>) = statements.forEach { statement ->
    connection { conn -> conn.createStatement().use { it.execute(statement) } }
  }

  fun countRows(table: String): Long = connection { conn ->
    val q = conn.metaData.identifierQuoteString.trim()
    conn.createStatement().use { stmt ->
      stmt.executeQuery("SELECT COUNT(*) FROM $q$table$q").use { rs ->
        rs.next()
        rs.getLong(1)
      }
    }
  }

  /**
   * The statements 0.3.0 (OrmLite) ran for its player session log; V001 leaves this table out.
   * After a rollback, 0.3.0 runs them on a database that 0.4.0 created.
   */
  fun ormLiteSessionLogStatements(): List<String> =
    when (driverType.migrationDir) {
      "postgresql" ->
        listOf(
          "CREATE TABLE IF NOT EXISTS \"navauth_users_sessions\" (\"uuid\" VARCHAR(48) NOT NULL , " +
            "\"joined_at\" BIGINT NOT NULL , \"left_at\" BIGINT NOT NULL , \"ip\" BIGINT )",
          "CREATE INDEX IF NOT EXISTS \"navauth_users_sessions_left_at_idx\" ON " +
            "\"navauth_users_sessions\" ( \"left_at\" )",
          "CREATE INDEX IF NOT EXISTS \"navauth_users_sessions_uuid_idx\" ON " +
            "\"navauth_users_sessions\" ( \"uuid\" )",
        )
      "mysql",
      "mariadb" ->
        listOf(
          "CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR(48) NOT NULL , " +
            "`joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT ) ENGINE=InnoDB",
          "CREATE INDEX `navauth_users_sessions_left_at_idx` ON `navauth_users_sessions` ( `left_at` )",
          "CREATE INDEX `navauth_users_sessions_uuid_idx` ON `navauth_users_sessions` ( `uuid` )",
        )
      "sqlite" ->
        listOf(
          "CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR NOT NULL , " +
            "`joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT )",
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_left_at_idx` ON " +
            "`navauth_users_sessions` ( `left_at` )",
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_uuid_idx` ON " +
            "`navauth_users_sessions` ( `uuid` )",
        )
      else ->
        listOf(
          "CREATE TABLE IF NOT EXISTS `navauth_users_sessions` (`uuid` VARCHAR(48) NOT NULL , " +
            "`joined_at` BIGINT NOT NULL , `left_at` BIGINT NOT NULL , `ip` BIGINT )",
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_left_at_idx` ON " +
            "`navauth_users_sessions` ( `left_at` )",
          "CREATE INDEX IF NOT EXISTS `navauth_users_sessions_uuid_idx` ON " +
            "`navauth_users_sessions` ( `uuid` )",
        )
    }

  /**
   * The schema NavAuth 0.3.0 (OrmLite) created: V001 holds exactly its statements for the account
   * tables, and the session log is added with 0.3.0's own statements.
   */
  fun createOrmLiteSchema() {
    val ddl =
      requireNotNull(
          javaClass.classLoader.getResource("migration/${driverType.migrationDir}/V001_initial.sql")
        )
        .readText()
    ddl
      .lines()
      .filterNot { it.trimStart().startsWith("--") }
      .joinToString("\n")
      .split(";")
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .let { executeAll(it + ormLiteSessionLogStatements()) }
  }

  fun insertUser(
    uuid: Any?,
    mojangUuid: Any?,
    username: String,
    credentialsRequired: Boolean,
    usernameLowercase: String = username.lowercase(),
  ) =
    execute(
      "INSERT INTO \"navauth_users\" (\"uuid\", \"mojang_uuid\", \"username\", " +
        "\"username_lowercase\", \"credentials_required\") VALUES (?, ?, ?, ?, ?)",
      uuid,
      mojangUuid,
      username,
      usernameLowercase,
      credentialsRequired,
    )

  fun insertCredentials(
    uuid: Any?,
    passwordHash: String?,
    algo: String?,
    twoFactorSecret: String?,
  ) =
    execute(
      "INSERT INTO \"navauth_credentials\" (\"uuid\", \"passwordHash\", \"algo\", " +
        "\"twoFactorSecret\") VALUES (?, ?, ?, ?)",
      uuid,
      passwordHash,
      algo,
      twoFactorSecret,
    )

  /** Every account row by uuid, as stored. */
  fun users(): Map<String, UserRow> = connection { conn ->
    val q = conn.metaData.identifierQuoteString.trim()
    conn.createStatement().use { stmt ->
      stmt
        .executeQuery(
          "SELECT ${q}uuid$q, ${q}mojang_uuid$q, ${q}username$q, ${q}username_lowercase$q, " +
            "${q}credentials_required$q FROM ${q}navauth_users$q"
        )
        .use { rs ->
          buildMap {
            while (rs.next()) {
              val row =
                UserRow(
                  rs.getString(1),
                  rs.getString(2),
                  rs.getString(3),
                  rs.getString(4),
                  rs.getBoolean(5),
                )
              put(row.uuid, row)
            }
          }
        }
    }
  }

  /** Every credentials row by uuid, as stored. */
  fun credentials(): Map<String?, CredentialsRow> =
    readCredentials("navauth_credentials", "").associate { (row, _) -> row.uuid to row }

  /** The backup table's rows in insertion order. */
  fun backupRows(): List<BackupRow> =
    readCredentials("navauth_credentials_orphans", ", \"reason\"", orderBy = "\"id\"").map {
      (row, reason) ->
      BackupRow(row, reason!!)
    }

  private fun readCredentials(
    table: String,
    extra: String,
    orderBy: String? = null,
  ): List<Pair<CredentialsRow, String?>> = connection { conn ->
    val q = conn.metaData.identifierQuoteString.trim()
    val sql =
      ("SELECT \"uuid\", \"passwordHash\", \"algo\", \"twoFactorSecret\"$extra FROM \"$table\"" +
          (orderBy?.let { " ORDER BY $it" } ?: ""))
        .replace("\"", q)
    conn.createStatement().use { stmt ->
      stmt.executeQuery(sql).use { rs ->
        buildList {
          while (rs.next()) {
            val row =
              CredentialsRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))
            add(row to if (extra.isEmpty()) null else rs.getString(5))
          }
        }
      }
    }
  }
}
