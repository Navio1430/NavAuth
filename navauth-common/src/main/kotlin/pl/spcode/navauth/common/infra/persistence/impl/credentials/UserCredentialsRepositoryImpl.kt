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

package pl.spcode.navauth.common.infra.persistence.impl.credentials

import com.google.inject.Inject
import java.util.UUID
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.vendors.MysqlDialect
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.mapper.toUserCredentials

class UserCredentialsRepositoryImpl @Inject constructor(private val database: Database) :
  UserCredentialsRepository {

  /**
   * Update, then insert when no row matched; never an upsert (see `UserRepositoryImpl.update`).
   *
   * On MySQL/MariaDB a plain `SELECT` decides first: under REPEATABLE READ an `UPDATE` that matches
   * no row locks the gap in the index, and two transactions that each insert after such an update
   * deadlock (see [deleteByUser]). Elsewhere the `UPDATE` comes first. (It was written for SQLite,
   * where a transaction that read first could not wait for the write lock; NavAuth's SQLite
   * transactions now take that lock at `BEGIN`, see `DatabaseManager.connectionProperties`.)
   */
  override fun save(userCredentials: UserCredentials) {
    transaction(database) {
      val matched =
        if (!selectBeforeWrite || exists(userCredentials.userUuid.value)) {
          CredentialsTable.update({ CredentialsTable.uuid eq userCredentials.userUuid.value }) {
            stmt ->
            stmt[CredentialsTable.passwordHash] =
              userCredentials.hashedPassword?.passwordHash?.value
            stmt[CredentialsTable.algo] = userCredentials.hashedPassword?.algo
            stmt[CredentialsTable.twoFactorSecret] = userCredentials.totpSecret?.value
          }
        } else 0
      // a concurrent insert of the same uuid fails on the primary key here: nothing is merged
      if (matched == 0) insert(userCredentials)
    }
  }

  /** MySQL and MariaDB (Exposed's MariaDB dialect extends the MySQL one): see [save]. */
  private val selectBeforeWrite by lazy { database.dialect is MysqlDialect }

  private fun exists(uuid: UUID): Boolean =
    !CredentialsTable.select(CredentialsTable.uuid)
      .where { CredentialsTable.uuid eq uuid }
      .limit(1)
      .empty()

  override fun insert(userCredentials: UserCredentials) {
    transaction(database) {
      CredentialsTable.insert { stmt ->
        stmt[CredentialsTable.uuid] = userCredentials.userUuid.value
        stmt[CredentialsTable.passwordHash] = userCredentials.hashedPassword?.passwordHash?.value
        stmt[CredentialsTable.algo] = userCredentials.hashedPassword?.algo
        stmt[CredentialsTable.twoFactorSecret] = userCredentials.totpSecret?.value
      }
    }
  }

  override fun findByUserUuid(userUuid: UserUuid): UserCredentials? =
    transaction(database) {
      CredentialsTable.selectAll()
        .where { CredentialsTable.uuid eq userUuid.value }
        .map { it.toUserCredentials() }
        .singleOrNull()
    }

  override fun deleteByUser(user: User) {
    transaction(database) {
      // Only delete a row that exists. On MySQL/MariaDB (REPEATABLE READ) a DELETE that finds no
      // row locks the gap in the index, and two registrations that both delete and then insert
      // deadlock on their inserts. A plain SELECT takes no lock.
      if (exists(user.uuid.value)) {
        CredentialsTable.deleteWhere { CredentialsTable.uuid eq user.uuid.value }
      }
    }
  }

  override fun replacePasswordIfUnchanged(
    userUuid: UserUuid,
    expected: HashedPassword,
    newPassword: HashedPassword,
  ): Boolean =
    transaction(database) {
      // one conditional UPDATE: a password changed or removed meanwhile matches no row
      CredentialsTable.update({
        (CredentialsTable.uuid eq userUuid.value) and
          (CredentialsTable.passwordHash eq expected.passwordHash.value) and
          (CredentialsTable.algo eq expected.algo)
      }) { stmt ->
        stmt[passwordHash] = newPassword.passwordHash.value
        stmt[algo] = newPassword.algo
      } > 0
    }

  override fun countPasswordsByAlgorithm(): Map<HashingAlgorithm, Long> =
    transaction(database) {
      val count = CredentialsTable.uuid.count()
      CredentialsTable.select(CredentialsTable.algo, count)
        .where { CredentialsTable.passwordHash.isNotNull() and CredentialsTable.algo.isNotNull() }
        .groupBy(CredentialsTable.algo)
        .mapNotNull { row -> row[CredentialsTable.algo]?.let { it to row[count] } }
        .toMap()
    }
}
