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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable

abstract class UserCredentialsRepositoryTests : AbstractRepositoryIntegrationTest() {

  private fun newUser(name: String): User =
    User.nonPremium(UserUuid(UUID.randomUUID()), Username(name)).also { users.insert(it) }

  @Test
  fun `save credentials and read hashing algorithm`() {
    val user = newUser("CredsUser")

    credentials.save(
      UserCredentials.create(
        user = user,
        password = HashedPassword(PasswordHash("hashed-password"), HashingAlgorithm.ARGON2),
        totpSecret = TOTPSecret("0123456789abcdef"),
      )
    )

    val found = credentials.findByUser(user)
    assertNotNull(found)
    assertEquals(HashingAlgorithm.ARGON2, found.hashedPassword?.algo)
    assertEquals("hashed-password", found.hashedPassword?.passwordHash?.value)
    assertEquals("0123456789abcdef", found.totpSecret?.value)
  }

  @Test
  fun `save credentials without password keeps only TOTP secret`() {
    val user = newUser("TotpOnly")

    credentials.save(
      UserCredentials.create(
        user = user,
        password = null,
        totpSecret = TOTPSecret("fedcba9876543210"),
      )
    )

    val found = credentials.findByUser(user)
    assertNotNull(found)
    assertNull(found.hashedPassword)
    assertEquals("fedcba9876543210", found.totpSecret?.value)
  }

  @Test
  fun `concurrent registrations into an empty table all succeed`() {
    // what registering does in one transaction: store the user, delete a leftover credentials
    // row, insert the new one. On MySQL/MariaDB a DELETE of a missing row used to take a gap lock,
    // and concurrent registrations then deadlocked on their inserts.
    val count = 16
    val pool = Executors.newFixedThreadPool(count)
    val start = CountDownLatch(1)
    try {
      val tasks =
        (1..count).map { i ->
          pool.submit {
            val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Concurrent$i"))
            start.await()
            transaction(database) {
              users.insert(user)
              credentials.deleteByUser(user)
              credentials.insert(
                UserCredentials.create(
                  user,
                  HashedPassword(PasswordHash("hash-$i"), HashingAlgorithm.BCRYPT),
                  null,
                )
              )
            }
          }
        }
      start.countDown()
      tasks.forEach { it.get(60, TimeUnit.SECONDS) }
    } finally {
      pool.shutdownNow()
    }

    assertEquals(count.toLong(), transaction(database) { CredentialsTable.selectAll().count() })
  }

  @Test
  fun `save changes the credentials of the account and no other row`() {
    val user = newUser("Changes")
    val other = newUser("Untouched")
    val otherCredentials =
      UserCredentials.create(
        other,
        HashedPassword(PasswordHash("other-hash"), HashingAlgorithm.BCRYPT),
        null,
      )
    credentials.save(otherCredentials)
    credentials.save(
      UserCredentials.create(
        user,
        HashedPassword(PasswordHash("old-hash"), HashingAlgorithm.BCRYPT),
        TOTPSecret("0123456789abcdef"),
      )
    )

    val changed =
      UserCredentials.create(
        user,
        HashedPassword(PasswordHash("new-hash"), HashingAlgorithm.ARGON2),
        null,
      )
    credentials.save(changed)

    assertEquals(changed, credentials.findByUser(user))
    assertEquals(otherCredentials, credentials.findByUser(other))
    assertEquals(2L, transaction(database) { CredentialsTable.selectAll().count() })
  }

  @Test
  fun `concurrent saves of new credentials into an empty table all succeed`() {
    // save decides with a plain SELECT: an UPDATE that matched no row would lock the gap on
    // MySQL/MariaDB, and the inserts that follow would deadlock
    val count = 16
    val accounts = (1..count).map { newUser("Saver$it") }
    val pool = Executors.newFixedThreadPool(count)
    val start = CountDownLatch(1)
    try {
      val tasks = accounts.mapIndexed { i, user ->
        pool.submit {
          start.await()
          credentials.save(
            UserCredentials.create(
              user,
              HashedPassword(PasswordHash("hash-$i"), HashingAlgorithm.BCRYPT),
              null,
            )
          )
        }
      }
      start.countDown()
      tasks.forEach { it.get(60, TimeUnit.SECONDS) }
    } finally {
      pool.shutdownNow()
    }

    assertEquals(count.toLong(), transaction(database) { CredentialsTable.selectAll().count() })
  }

  @Test
  fun `find credentials for user without credentials returns null`() {
    val user = newUser("NoCreds")
    assertNull(credentials.findByUser(user))
  }

  @Test
  fun `delete credentials by user`() {
    val user = newUser("DeleteCreds")
    credentials.save(
      UserCredentials.create(
        user = user,
        password = HashedPassword(PasswordHash("hash"), HashingAlgorithm.BCRYPT),
        totpSecret = null,
      )
    )

    credentials.deleteByUser(user)

    assertNull(credentials.findByUser(user))
  }

  @Test
  fun `a password is replaced only while the expected one is stored`() {
    val user = newUser("RehashUser")
    val other = newUser("OtherUser")
    val old = HashedPassword(PasswordHash("old-hash"), HashingAlgorithm.BCRYPT)
    val new = HashedPassword(PasswordHash("new-hash"), HashingAlgorithm.ARGON2)
    val secret = TOTPSecret("0123456789abcdef")
    credentials.save(UserCredentials.create(user, old, secret))
    credentials.save(UserCredentials.create(other, old, null))

    // another algorithm or another hash than the stored one: nothing changes
    assertEquals(
      false,
      credentials.replacePasswordIfUnchanged(
        user.uuid,
        HashedPassword(old.passwordHash, HashingAlgorithm.ARGON2),
        new,
      ),
    )
    assertEquals(
      false,
      credentials.replacePasswordIfUnchanged(
        user.uuid,
        HashedPassword(PasswordHash("other-hash"), HashingAlgorithm.BCRYPT),
        new,
      ),
    )
    assertEquals(old, credentials.findByUser(user)?.hashedPassword)

    assertEquals(true, credentials.replacePasswordIfUnchanged(user.uuid, old, new))
    val stored = assertNotNull(credentials.findByUser(user))
    assertEquals(new, stored.hashedPassword)
    assertEquals(secret, stored.totpSecret)
    // the other account with the same hash is untouched
    assertEquals(old, credentials.findByUser(other)?.hashedPassword)

    // the second of two replacements of the same hash changes nothing
    assertEquals(
      false,
      credentials.replacePasswordIfUnchanged(
        user.uuid,
        old,
        HashedPassword(PasswordHash("third-hash"), HashingAlgorithm.BCRYPT),
      ),
    )
    assertEquals(new, credentials.findByUser(user)?.hashedPassword)
  }

  @Test
  fun `a removed password or a missing row is never replaced`() {
    val old = HashedPassword(PasswordHash("old-hash"), HashingAlgorithm.BCRYPT)
    val new = HashedPassword(PasswordHash("new-hash"), HashingAlgorithm.ARGON2)
    val twoFactorOnly = newUser("TwoFactorOnly")
    credentials.save(UserCredentials.create(twoFactorOnly, null, TOTPSecret("0123456789abcdef")))
    val withoutRow = newUser("WithoutRow")

    assertEquals(false, credentials.replacePasswordIfUnchanged(twoFactorOnly.uuid, old, new))
    assertEquals(false, credentials.replacePasswordIfUnchanged(withoutRow.uuid, old, new))

    assertNull(credentials.findByUser(twoFactorOnly)?.hashedPassword)
    assertNull(credentials.findByUser(withoutRow))
  }

  @Test
  fun `stored passwords are counted per hashing algorithm`() {
    assertEquals(emptyMap(), credentials.countPasswordsByAlgorithm())

    fun store(name: String, algorithm: HashingAlgorithm?) {
      credentials.save(
        UserCredentials.create(
          newUser(name),
          algorithm?.let { HashedPassword(PasswordHash("hash-$name"), it) },
          if (algorithm == null) TOTPSecret("0123456789abcdef") else null,
        )
      )
    }
    store("Bcrypt1", HashingAlgorithm.BCRYPT)
    store("Bcrypt2", HashingAlgorithm.BCRYPT)
    store("Argon1", HashingAlgorithm.ARGON2)
    store("Libre1", HashingAlgorithm.LIBRELOGIN_SHA256)
    store("TotpOnly1", null)

    assertEquals(
      mapOf(
        HashingAlgorithm.BCRYPT to 2L,
        HashingAlgorithm.ARGON2 to 1L,
        HashingAlgorithm.LIBRELOGIN_SHA256 to 1L,
      ),
      credentials.countPasswordsByAlgorithm(),
    )
  }
}
