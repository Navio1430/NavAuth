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

import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher

/**
 * Two transactions on two connections that both read an account and then write it, as a password
 * change and a login rehash do: both commit, on every database. On SQLite a transaction that read
 * first could not take the write lock while the other one held it and failed with SQLITE_BUSY.
 */
abstract class ConcurrentWriteTests : AbstractRepositoryIntegrationTest() {

  private val hasher = BCryptCredentialsHasher()

  private fun storeUser(): User {
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Writer"))
    users.insert(user)
    credentials.save(UserCredentials.create(user, hasher.hash("password0"), null))
    return user
  }

  private fun storedPassword(user: User): HashedPassword =
    assertNotNull(credentials.findByUser(user)?.hashedPassword)

  @Test
  fun `two transactions that read and then write one account both commit`() {
    val user = storeUser()
    val first = hasher.hash("password1")
    val second = hasher.hash("password2")
    val firstRead = CountDownLatch(1)
    val secondStarting = CountDownLatch(1)

    // the first transaction reads, waits until the second one is writing, then writes
    val writer1 = CompletableFuture.runAsync {
      transaction(database) {
        val stored = assertNotNull(credentials.findByUser(user))
        firstRead.countDown()
        secondStarting.await(10, TimeUnit.SECONDS)
        Thread.sleep(300)
        credentials.save(stored.withNewPassword(first))
      }
    }
    val writer2 = CompletableFuture.runAsync {
      firstRead.await(10, TimeUnit.SECONDS)
      secondStarting.countDown()
      transaction(database) {
        val stored = assertNotNull(credentials.findByUser(user))
        credentials.save(stored.withNewPassword(second))
      }
    }

    writer1.get(30, TimeUnit.SECONDS)
    writer2.get(30, TimeUnit.SECONDS)
    val stored = storedPassword(user)
    assertTrue(stored == first || stored == second, "neither write is stored")
  }
}

class H2ConcurrentWriteTests : ConcurrentWriteTests() {
  override val backend = TestBackend.H2_MEM
}

class SqliteConcurrentWriteTests : ConcurrentWriteTests() {
  override val backend = TestBackend.SQLITE
}

@Testcontainers(disabledWithoutDocker = true)
class MySqlConcurrentWriteTests : ConcurrentWriteTests() {
  override val backend = TestBackend.MYSQL
}

@Testcontainers(disabledWithoutDocker = true)
class MariaDbConcurrentWriteTests : ConcurrentWriteTests() {
  override val backend = TestBackend.MARIADB
}

@Testcontainers(disabledWithoutDocker = true)
class PostgreSqlConcurrentWriteTests : ConcurrentWriteTests() {
  override val backend = TestBackend.POSTGRESQL
}
