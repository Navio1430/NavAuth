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

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * The constraints that make the database refuse rows the login logic cannot handle:
 * - unique `navauth_users.username_lowercase` and `navauth_users.mojang_uuid` (several NULLs stay
 *   allowed), replacing the plain indexes of the same names;
 * - foreign key `navauth_credentials.uuid` → `navauth_users.uuid`, `ON DELETE CASCADE`;
 * - CHECK: a password has its algorithm and the reverse; a row holds a password or a 2FA secret.
 *
 * [apply] resolves the rows that would break them first ([AccountIntegrity], nothing is deleted
 * without a copy), then adds what is missing. Every step checks what exists first, so it can run
 * again after a start that stopped half way (MySQL, MariaDB and H2 commit each DDL statement).
 */
object SchemaConstraints {

  const val USERNAME_INDEX = "navauth_users_username_lowercase_idx"
  const val MOJANG_UUID_INDEX = "navauth_users_mojang_uuid_idx"
  const val USER_FOREIGN_KEY = "navauth_credentials_user_fk"
  const val PASSWORD_ALGORITHM_CHECK = "navauth_credentials_password_algo_chk"
  const val NOT_EMPTY_CHECK = "navauth_credentials_not_empty_chk"

  private const val PASSWORD_ALGORITHM =
    "(`passwordHash` IS NULL AND `algo` IS NULL) OR (`passwordHash` IS NOT NULL AND `algo` IS NOT NULL)"
  private const val NOT_EMPTY = "`passwordHash` IS NOT NULL OR `twoFactorSecret` IS NOT NULL"

  private val UNIQUE_INDEXES =
    listOf(USERNAME_INDEX to "username_lowercase", MOJANG_UUID_INDEX to "mojang_uuid")

  private val logger: Logger = LoggerFactory.getLogger(SchemaConstraints::class.java)

  /** Resolves the rows that break a constraint, then adds every missing constraint. */
  fun apply(jdbc: Jdbc) {
    val plan = AccountIntegrity.plan(jdbc)
    if (!plan.isEmpty) {
      logger.warn(
        "Before the database enforces one account per name and per Mojang UUID, NavAuth " +
          "resolves {} row(s); each is logged below. Credentials rows are kept in {}.",
        plan.changes().size,
        AccountIntegrity.BACKUP_TABLE,
      )
    }
    AccountIntegrity.apply(jdbc, plan)
    addUniqueIndexes(jdbc)
    if (jdbc.family == SqlFamily.SQLITE) {
      rebuildSqliteCredentials(jdbc)
    } else {
      addCredentialsConstraints(jdbc)
    }
  }

  /** The constraints this database should enforce but does not. */
  fun missing(jdbc: Jdbc): List<String> = buildList {
    UNIQUE_INDEXES.forEach { (index, _) ->
      if (indexUnique(jdbc, "navauth_users", index) != true) add(index)
    }
    expectedCredentialsConstraints(jdbc).forEach { (name, _) ->
      if (!constraintExists(jdbc, name)) add(name)
    }
  }

  private fun addUniqueIndexes(jdbc: Jdbc) {
    val pending =
      UNIQUE_INDEXES.map { (index, column) ->
          Triple(index, column, indexUnique(jdbc, "navauth_users", index))
        }
        .filter { (_, _, unique) -> unique != true }
    if (pending.isEmpty()) return
    if (jdbc.family == SqlFamily.MYSQL) {
      // one statement: MySQL and MariaDB commit every DDL statement on its own
      val actions = pending.flatMap { (index, column, unique) ->
        listOfNotNull(
          if (unique == false) "DROP INDEX `$index`" else null,
          "ADD UNIQUE INDEX `$index` (`$column`)",
        )
      }
      jdbc.execute("ALTER TABLE `navauth_users` ${actions.joinToString(", ")}")
    } else {
      pending.forEach { (index, column, unique) ->
        if (unique == false) jdbc.execute("DROP INDEX `$index`")
        jdbc.execute("CREATE UNIQUE INDEX `$index` ON `navauth_users` (`$column`)")
      }
    }
    logger.info("The database now refuses a second account with the same name or Mojang UUID")
  }

  /** Foreign key and CHECKs as `ADD CONSTRAINT` clauses, by name; the CHECKs where enforced. */
  private fun expectedCredentialsConstraints(jdbc: Jdbc): List<Pair<String, String>> = buildList {
    add(
      USER_FOREIGN_KEY to
        "CONSTRAINT `$USER_FOREIGN_KEY` FOREIGN KEY (`uuid`) REFERENCES `navauth_users` (`uuid`) " +
          "ON DELETE CASCADE"
    )
    if (enforcesChecks(jdbc)) {
      add(
        PASSWORD_ALGORITHM_CHECK to
          "CONSTRAINT `$PASSWORD_ALGORITHM_CHECK` CHECK ($PASSWORD_ALGORITHM)"
      )
      add(NOT_EMPTY_CHECK to "CONSTRAINT `$NOT_EMPTY_CHECK` CHECK ($NOT_EMPTY)")
    }
  }

  private fun addCredentialsConstraints(jdbc: Jdbc) {
    if (!enforcesChecks(jdbc)) {
      logger.warn(
        "This MySQL/MariaDB version ({}) ignores CHECK constraints: NavAuth adds only the foreign " +
          "key to navauth_credentials. MySQL 8.0.16 and MariaDB 10.2.1 enforce them.",
        jdbc.connection.metaData.databaseProductVersion,
      )
    }
    val pending =
      expectedCredentialsConstraints(jdbc).filterNot { (name, _) -> constraintExists(jdbc, name) }
    if (pending.isEmpty()) return
    if (jdbc.family == SqlFamily.MYSQL) {
      // one statement and one table copy for all of them
      jdbc.execute(
        "ALTER TABLE `navauth_credentials` ${pending.joinToString(", ") { "ADD ${it.second}" }}"
      )
    } else {
      pending.forEach { (_, clause) ->
        jdbc.execute("ALTER TABLE `navauth_credentials` ADD $clause")
      }
    }
    logger.info(
      "The database now refuses credentials without an account or without a usable password or 2FA"
    )
  }

  /**
   * SQLite cannot add a foreign key or a CHECK to a table: the credentials table is created again
   * with them, filled from the old one, which is then dropped. Same columns, same order. SQLite
   * enforces the foreign key only on connections that turn it on (NavAuth turns it on for every
   * connection).
   */
  private fun rebuildSqliteCredentials(jdbc: Jdbc) {
    if (constraintExists(jdbc, USER_FOREIGN_KEY)) return
    jdbc.execute("DROP TABLE IF EXISTS `navauth_credentials_rebuild`")
    jdbc.execute(
      "CREATE TABLE `navauth_credentials_rebuild` (`uuid` VARCHAR NOT NULL , `passwordHash` VARCHAR , " +
        "`algo` VARCHAR , `twoFactorSecret` VARCHAR , PRIMARY KEY (`uuid`) , " +
        "CONSTRAINT `$USER_FOREIGN_KEY` FOREIGN KEY (`uuid`) REFERENCES `navauth_users` (`uuid`) " +
        "ON DELETE CASCADE , CONSTRAINT `$PASSWORD_ALGORITHM_CHECK` CHECK ($PASSWORD_ALGORITHM) , " +
        "CONSTRAINT `$NOT_EMPTY_CHECK` CHECK ($NOT_EMPTY) )"
    )
    jdbc.execute(
      "INSERT INTO `navauth_credentials_rebuild` (`uuid`, `passwordHash`, `algo`, `twoFactorSecret`) " +
        "SELECT `uuid`, `passwordHash`, `algo`, `twoFactorSecret` FROM `navauth_credentials`"
    )
    jdbc.execute("DROP TABLE `navauth_credentials`")
    jdbc.execute("ALTER TABLE `navauth_credentials_rebuild` RENAME TO `navauth_credentials`")
    logger.info(
      "The database now refuses credentials without an account or without a usable password or 2FA"
    )
  }

  /** null: no index of that name on [table]; otherwise whether it is unique. */
  fun indexUnique(jdbc: Jdbc, table: String, index: String): Boolean? {
    val connection = jdbc.connection
    val meta = connection.metaData
    val schema = runCatching { connection.schema }.getOrNull()
    // unquoted names are stored upper case by some databases (H2)
    for (name in listOf(table, table.uppercase()).distinct()) {
      meta.getIndexInfo(connection.catalog, schema, name, false, true).use { rs ->
        while (rs.next()) {
          if (rs.getString("INDEX_NAME")?.equals(index, ignoreCase = true) == true) {
            return !rs.getBoolean("NON_UNIQUE")
          }
        }
      }
    }
    return null
  }

  private fun constraintExists(jdbc: Jdbc, name: String): Boolean =
    when (jdbc.family) {
      SqlFamily.SQLITE ->
        jdbc.long(
          "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'navauth_credentials' " +
            "AND sql LIKE ?",
          "%$name%",
        ) > 0
      else -> {
        val schema =
          when (jdbc.family) {
            SqlFamily.MYSQL -> "DATABASE()"
            SqlFamily.POSTGRESQL -> "current_schema()"
            else -> "CURRENT_SCHEMA"
          }
        jdbc.long(
          "SELECT COUNT(*) FROM information_schema.table_constraints " +
            "WHERE UPPER(constraint_name) = UPPER(?) AND table_schema = $schema " +
            "AND UPPER(table_name) = 'NAVAUTH_CREDENTIALS'",
          name,
        ) > 0
      }
    }

  /** MySQL before 8.0.16 and MariaDB before 10.2.1 accept a CHECK and ignore it. */
  private fun enforcesChecks(jdbc: Jdbc): Boolean {
    if (jdbc.family != SqlFamily.MYSQL) return true
    val version = jdbc.connection.metaData.databaseProductVersion
    val numbers =
      Regex("(\\d+)\\.(\\d+)\\.(\\d+)")
        .findAll(version)
        .map { m -> m.groupValues.drop(1).map { it.toInt() } }
        .toList()
    if (numbers.isEmpty()) return true
    // MariaDB may report "5.5.5-10.11.6-MariaDB": its own version comes after the 5.5.5
    val (current, minimum) =
      if ("mariadb" in version.lowercase()) {
        (numbers.lastOrNull { it[0] >= 10 } ?: numbers.last()) to listOf(10, 2, 1)
      } else {
        numbers.first() to listOf(8, 0, 16)
      }
    return compareVersions(current, minimum) >= 0
  }

  private fun compareVersions(a: List<Int>, b: List<Int>): Int =
    a.zip(b).map { (x, y) -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0
}
