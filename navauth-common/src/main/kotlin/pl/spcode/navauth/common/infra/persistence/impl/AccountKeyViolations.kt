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
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.infra.database.integrity.SchemaConstraints

/**
 * Runs [write] and turns a violated unique key of `navauth_users` into the error the check before
 * the write throws, so a race between two connections answers like the check: a name in any letter
 * case ([UsernameAlreadyTakenException]) or a Mojang UUID ([MojangAccountAlreadyLinkedException])
 * that another account holds. Other errors pass unchanged.
 */
internal fun <T> mapAccountKeyViolations(write: () -> T): T =
  try {
    write()
  } catch (e: ExposedSQLException) {
    throw accountKeyViolation(e) ?: e
  }

internal fun accountKeyViolation(e: ExposedSQLException): Exception? {
  // the drivers' messages only: the exception of Exposed also holds the statement
  val messages =
    generateSequence(e.cause) { it.cause }
      .filterIsInstance<SQLException>()
      .mapNotNull { it.message?.lowercase() }
      .toList()
  // the index name (H2, MySQL, MariaDB, PostgreSQL) or the column (SQLite)
  fun violated(index: String, column: String) = messages.any {
    index in it || ("unique constraint failed" in it && "navauth_users.$column" in it)
  }
  return when {
    violated(SchemaConstraints.USERNAME_INDEX, "username_lowercase") ->
      UsernameAlreadyTakenException("another account holds this name").apply { initCause(e) }
    violated(SchemaConstraints.MOJANG_UUID_INDEX, "mojang_uuid") ->
      MojangAccountAlreadyLinkedException("another account holds this Mojang UUID").apply {
        initCause(e)
      }
    else -> null
  }
}
