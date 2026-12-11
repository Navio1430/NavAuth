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

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.sql.SQLException
import java.util.UUID
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.database.DatabaseDriverType
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.impl.isDuplicateKey
import pl.spcode.navauth.common.infra.persistence.impl.mapAccountKeyViolations

/**
 * D72: a violated key of `navauth_users` is recognised by SQLState or vendor code, without the
 * message (the relocated H2 in the plugin jar has none), and the key is found by a lookup.
 */
class AccountKeyViolationsTests :
  FunSpec({
    // the drivers' duplicate key errors, without their messages
    val h2 = SQLException(null, "23505", 23505)
    val postgresql = SQLException(null, "23505", 0)
    val mysql = SQLException(null, "23000", 1062)
    val sqlite = SQLiteException(null, SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE)
    val sqlitePrimaryKey = SQLiteException(null, SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY)

    test("duplicate keys are recognised by SQLState or vendor code alone") {
      listOf(h2, postgresql, mysql, sqlite, sqlitePrimaryKey).forEach {
        isDuplicateKey(RuntimeException(it)) shouldBe true
      }
    }

    test("other constraint errors are not duplicate keys") {
      listOf(
          SQLException(null, "23506", 23506), // H2 foreign key
          SQLException(null, "23503", 0), // PostgreSQL foreign key
          SQLException(null, "23000", 1452), // MySQL foreign key
          SQLException(null, "HY000", 1062), // a vendor code without integrity SQLState
          SQLiteException(null, SQLiteErrorCode.SQLITE_CONSTRAINT_FOREIGNKEY),
          SQLiteException(null, SQLiteErrorCode.SQLITE_CONSTRAINT_CHECK),
          SQLiteException(null, SQLiteErrorCode.SQLITE_BUSY),
        )
        .forEach { isDuplicateKey(RuntimeException(it)) shouldBe false }
    }

    test("the key another account holds is looked up, never read from the message") {
      withDatabase { database ->
        val mojangId = MojangId(UUID.randomUUID())
        val holder = User.premium(UserUuid(UUID.randomUUID()), Username("Holder"), mojangId)
        store(database, holder)

        val sameName = User.nonPremium(UserUuid(UUID.randomUUID()), Username("HOLDER"))
        shouldThrow<UsernameAlreadyTakenException> {
          mapAccountKeyViolations(database, sameName, inserting = true) {
            throw exposed(database, h2)
          }
        }
        val sameUuid = User.nonPremium(holder.uuid, Username("Other"))
        shouldThrow<UsernameAlreadyTakenException> {
          mapAccountKeyViolations(database, sameUuid, inserting = true) {
            throw exposed(database, sqlitePrimaryKey)
          }
        }
        val sameMojangUuid =
          User.premium(UserUuid(UUID.randomUUID()), Username("Renamed"), mojangId)
        shouldThrow<MojangAccountAlreadyLinkedException> {
          mapAccountKeyViolations(database, sameMojangUuid, inserting = false) {
            throw exposed(database, mysql)
          }
        }
      }
    }

    test("a violation no other account explains, or another error, passes unchanged") {
      withDatabase { database ->
        val holder = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Holder"))
        store(database, holder)
        val nobodyElse = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Free"))
        val duplicate = exposed(database, postgresql)
        val other = exposed(database, SQLException(null, "23503", 0))

        shouldThrow<ExposedSQLException> {
          mapAccountKeyViolations(database, nobodyElse, inserting = true) { throw duplicate }
        } shouldBeSameInstanceAs duplicate
        // its own row does not count as another account's on an update
        shouldThrow<ExposedSQLException> {
          mapAccountKeyViolations(database, holder, inserting = false) { throw duplicate }
        } shouldBeSameInstanceAs duplicate
        shouldThrow<ExposedSQLException> {
          mapAccountKeyViolations(database, holder.withNewUsername(Username("HOLDER")), false) {
            throw other
          }
        } shouldBeSameInstanceAs other
      }
    }
  })

private fun withDatabase(block: (Database) -> Unit) {
  HikariDataSource(
      HikariConfig().apply {
        // the plugin's URL: H2's V001 creates upper-case names, as OrmLite did
        jdbcUrl =
          DatabaseDriverType.H2_MEM.jdbcUrlFormat.format("navauth_keys_${UUID.randomUUID()}") +
            ";DB_CLOSE_DELAY=-1"
        driverClassName = DatabaseDriverType.H2_MEM.driverClassName
        username = "sa"
        maximumPoolSize = 2
      }
    )
    .use { dataSource ->
      SchemaMigrations.migrate(dataSource, DatabaseDriverType.H2_MEM)
      block(DatabaseManager.connectExposed(dataSource))
    }
}

private fun store(database: Database, user: User) {
  transaction(database) {
    UsersTable.insert {
      it[uuid] = user.uuid.value
      it[mojangUuid] = user.mojangUuid?.value
      it[username] = user.username.value
      it[usernameLowercase] = user.username.value.lowercase()
      it[credentialsRequired] = user.credentialsRequired
    }
  }
}

/** The error Exposed throws for a failed statement, around [cause]. */
private fun exposed(database: Database, cause: SQLException): ExposedSQLException =
  transaction(database) { ExposedSQLException(cause, emptyList(), this) }
