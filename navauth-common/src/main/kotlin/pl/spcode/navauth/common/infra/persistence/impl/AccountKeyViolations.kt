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

package pl.spcode.navauth.common.infra.persistence.impl

import java.sql.SQLException
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable

/**
 * Runs [write], which inserts or updates [user], and turns a violated key of `navauth_users` into
 * the error the check before the write throws, so a race between two connections answers like the
 * check: [UsernameAlreadyTakenException] when another account holds the name in any letter case
 * (or, for an insert, the uuid), [MojangAccountAlreadyLinkedException] when another account holds
 * the Mojang UUID.
 *
 * A violation is recognised by its SQLState or vendor code ([isDuplicateKey]), never by its
 * message: messages differ between databases, versions and server languages, and the relocated H2
 * in the plugin jar has none. Which key collided is then looked up. Exposed has rolled the failed
 * transaction back by then (an enclosing one too, which shares its connection), so the lookup sees
 * the committed rows, also on PostgreSQL (an error aborts the transaction there) and on MySQL
 * (repeatable read). The databases wait for a concurrent writer of the same key to end before they
 * report the violation, so its row is committed. Other errors, and a violation whose holder the
 * lookup does not find, pass unchanged.
 */
internal fun <T> mapAccountKeyViolations(
  database: Database,
  user: User,
  inserting: Boolean,
  write: () -> T,
): T =
  try {
    write()
  } catch (e: ExposedSQLException) {
    if (!isDuplicateKey(e)) throw e
    throw heldKey(database, user, inserting, e) ?: e
  }

/** H2 and PostgreSQL report SQLState 23505; MySQL and MariaDB use these vendor codes. */
private val MYSQL_DUPLICATE_KEY = setOf(1062, 1586)

/** Extended result codes; sqlite-jdbc reports the primary code 19 for every constraint. */
private val SQLITE_DUPLICATE_KEY =
  setOf(SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE, SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY)

/** Whether [e] or a driver exception it wraps reports a duplicate unique or primary key. */
internal fun isDuplicateKey(e: Throwable): Boolean =
  generateSequence(e) { it.cause }
    .take(MAX_CAUSES)
    .filterIsInstance<SQLException>()
    .any { cause ->
      cause.sqlState == "23505" ||
        (cause.errorCode in MYSQL_DUPLICATE_KEY && cause.sqlState?.startsWith("23") == true) ||
        (cause is SQLiteException && cause.resultCode in SQLITE_DUPLICATE_KEY)
    }

private const val MAX_CAUSES = 10

/**
 * The domain error for the key another account holds, looked up after the failed write; null when
 * no other account holds one (the row was removed meanwhile, or the lookup failed: [e] gets that
 * failure as suppressed).
 */
private fun heldKey(
  database: Database,
  user: User,
  inserting: Boolean,
  e: ExposedSQLException,
): Exception? {
  val uuid = user.uuid.value
  val held =
    try {
      transaction(database) {
        fun othersHold(condition: Op<Boolean>): Boolean =
          !UsersTable.select(UsersTable.uuid).where(condition).limit(1).empty()
        when {
          othersHold(
            (UsersTable.usernameLowercase eq user.username.value.lowercase()) and
              (UsersTable.uuid neq uuid)
          ) -> HeldKey.NAME
          inserting && othersHold(UsersTable.uuid eq uuid) -> HeldKey.NAME
          user.mojangUuid != null &&
            othersHold(
              (UsersTable.mojangUuid eq user.mojangUuid.value) and (UsersTable.uuid neq uuid)
            ) -> HeldKey.MOJANG_UUID
          else -> null
        }
      }
    } catch (lookupFailure: Exception) {
      e.addSuppressed(lookupFailure)
      null
    }
  return when (held) {
    HeldKey.NAME ->
      UsernameAlreadyTakenException("another account holds this name").apply { initCause(e) }
    HeldKey.MOJANG_UUID ->
      MojangAccountAlreadyLinkedException("another account holds this Mojang UUID").apply {
        initCause(e)
      }
    null -> null
  }
}

private enum class HeldKey {
  NAME,
  MOJANG_UUID,
}
