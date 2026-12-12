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

import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.application.credentials.PasswordRehashResult
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.config.EncryptionQueueConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.common.TransactionService
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.player.PlayerAdapter
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal
import pl.spcode.navauth.common.infra.auth.LoginAuthSession
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.Argon2CredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.SHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.queue.EncryptionQueueServiceImpl

/**
 * Rehashing a password on login with the real credentials service, encryption queue and repository
 * on every database: the stored hash moves to the configured algorithm and keeps verifying, and
 * nothing else changes.
 */
abstract class PasswordRehashTests : AbstractRepositoryIntegrationTest() {

  private val password = "password1"

  private val passwordsConfig = PasswordsConfig()
  private val dbExecutor =
    ThreadPoolExecutor(2, 2, 60, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
      allowCoreThreadTimeOut(true)
    }
  private lateinit var queue: EncryptionQueueServiceImpl
  private lateinit var service: UserCredentialsService

  @BeforeEach
  fun configure() {
    passwordsConfig.hashingAlgorithm = HashingAlgorithm.ARGON2
    passwordsConfig.rehashOnLogin = true
    passwordsConfig.argon2.apply {
      memoryKb = 128
      iterations = 1
      parallelism = 1
      hashLength = 16
    }
    useQueue(maxThreads = 2)
  }

  @AfterAll
  fun stopExecutor() {
    dbExecutor.shutdownNow()
  }

  private fun useQueue(maxThreads: Int) {
    queue =
      EncryptionQueueServiceImpl(
        EncryptionQueueConfig().apply {
          encryptionQueueMinThreads = 1
          encryptionQueueMaxThreads = maxThreads
        }
      )
    val transactions =
      object : TransactionService {
        override fun <R> inTransaction(block: () -> R): R = transaction(database) { block() }
      }
    service =
      UserCredentialsService(
        credentials,
        transactions,
        CredentialsHasherFactory(passwordsConfig),
        queue,
        dbExecutor,
      )
  }

  private fun storeUser(stored: HashedPassword, secret: TOTPSecret? = null): User {
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Player${counter++}"))
    users.insert(user)
    credentials.save(UserCredentials.create(user, stored, secret))
    return user
  }

  private var counter = 0

  private fun storedPassword(user: User): HashedPassword? =
    credentials.findByUser(user)?.hashedPassword

  private fun verifies(user: User, candidate: String): Boolean {
    val stored = assertNotNull(credentials.findByUser(user))
    return service
      .enqueueVerifyPassword(stored, candidate, UUID.randomUUID())
      .get(30, TimeUnit.SECONDS)
  }

  private fun rehash(user: User, candidate: String = password): PasswordRehashResult =
    service
      .rehashAfterLogin(assertNotNull(credentials.findByUser(user)), candidate)
      .get(30, TimeUnit.SECONDS)

  /** Blocks every thread of a one-thread queue until the returned latch is counted down. */
  private fun occupyQueue(): CountDownLatch {
    useQueue(maxThreads = 1)
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    queue.submitTask(
      UUID.randomUUID(),
      {
        started.countDown()
        release.await(30, TimeUnit.SECONDS)
      },
      {},
    )
    assertTrue(started.await(10, TimeUnit.SECONDS))
    return release
  }

  private fun loginSession(user: User): LoginAuthSession<PlayerAdapter> {
    val player =
      mockk<PlayerAdapter>(relaxed = true) {
        every { identifier } returns user.uuid.value
        every { isOnline() } returns true
      }
    return LoginAuthSession(
      player,
      assertNotNull(credentials.findByUser(user)),
      service,
      3,
      NavAuthEventBusInternal(),
    )
  }

  private fun libreLoginSha256(candidate: String): HashedPassword {
    val salt = "0123456789abcdef"
    val inner = LibreLoginSHACredentialsHasher.plainHash(candidate, HashingAlgorithm.SHA256)
    val hash = LibreLoginSHACredentialsHasher.plainHash(inner + salt, HashingAlgorithm.SHA256)
    return HashedPassword(PasswordHash("SHA256$$salt$$hash"), HashingAlgorithm.LIBRELOGIN_SHA256)
  }

  /** LibreLogin's LOGIT-SHA-256: hex(SHA-256(password + salt)), the salt is text. */
  private fun logit(candidate: String): HashedPassword {
    val salt = "text-salt"
    val hash = LibreLoginSHACredentialsHasher.plainHash(candidate + salt, HashingAlgorithm.SHA256)
    return HashedPassword(
      PasswordHash("SHA256$$salt$$hash"),
      HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256,
    )
  }

  @Test
  fun `a login with a LibreLogin SHA password stores it with the configured algorithm`() {
    val user = storeUser(libreLoginSha256(password))
    val session = loginSession(user)

    assertEquals(
      LoginAuthSession.AuthTaskResult.Success,
      session.enqueueAuthTask(password, null).get(30, TimeUnit.SECONDS),
    )

    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (storedPassword(user)?.algo != HashingAlgorithm.ARGON2 && System.nanoTime() < deadline) {
      Thread.sleep(20)
    }
    val stored = assertNotNull(storedPassword(user))
    assertEquals(HashingAlgorithm.ARGON2, stored.algo)
    assertTrue(stored.passwordHash.value.startsWith($$"$argon2id$v=19$m=128,t=1,p=1$"))
    assertTrue(verifies(user, password))
    assertEquals(false, verifies(user, "wrongpassword1"))
  }

  @Test
  fun `a login with a wrong password changes nothing`() {
    val before = libreLoginSha256(password)
    val user = storeUser(before)
    val session = loginSession(user)

    assertEquals(
      LoginAuthSession.AuthTaskResult.WrongCredentials,
      session.enqueueAuthTask("wrongpassword1", null).get(30, TimeUnit.SECONDS),
    )
    Thread.sleep(300)

    assertEquals(before, storedPassword(user))
  }

  @Test
  fun `every algorithm other than the configured one moves to it and keeps verifying`() {
    val legacy =
      listOf(
        BCryptCredentialsHasher().hash(password),
        SHACredentialsHasher().hash(password),
        LibreLoginSHACredentialsHasher().hash(password),
        libreLoginSha256(password),
        logit(password),
      )
    legacy.forEach { before ->
      val user = storeUser(before)
      assertTrue(verifies(user, password), "${before.algo} verifies before")

      assertEquals(PasswordRehashResult.REHASHED, rehash(user), "${before.algo}")

      assertEquals(HashingAlgorithm.ARGON2, storedPassword(user)?.algo)
      assertTrue(verifies(user, password), "${before.algo} verifies after")
    }

    passwordsConfig.hashingAlgorithm = HashingAlgorithm.BCRYPT
    val argonUser = storeUser(Argon2CredentialsHasher(16, 128, 1, 1).hash(password))
    assertEquals(PasswordRehashResult.REHASHED, rehash(argonUser))
    assertEquals(HashingAlgorithm.BCRYPT, storedPassword(argonUser)?.algo)
    assertTrue(verifies(argonUser, password))
  }

  @Test
  fun `weaker Argon2 settings are raised, the configured ones are left as they are`() {
    val weak = storeUser(Argon2CredentialsHasher(16, 64, 1, 1).hash(password))
    val current = storeUser(Argon2CredentialsHasher(16, 128, 1, 1).hash(password))
    val currentBefore = storedPassword(current)

    assertEquals(PasswordRehashResult.REHASHED, rehash(weak))
    assertEquals(PasswordRehashResult.NOT_NEEDED, rehash(current))

    assertTrue(assertNotNull(storedPassword(weak)).passwordHash.value.contains("m=128,"))
    assertTrue(verifies(weak, password))
    assertEquals(currentBefore, storedPassword(current))
  }

  @Test
  fun `the 2FA secret stays`() {
    val secret = TOTPSecret("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567")
    val user = storeUser(BCryptCredentialsHasher().hash(password), secret)

    assertEquals(PasswordRehashResult.REHASHED, rehash(user))

    assertEquals(secret, credentials.findByUser(user)?.totpSecret)
    assertEquals(HashingAlgorithm.ARGON2, storedPassword(user)?.algo)
  }

  @Test
  fun `with rehashOnLogin off, or an algorithm that cannot hash, nothing changes`() {
    val before = BCryptCredentialsHasher().hash(password)
    val user = storeUser(before)

    passwordsConfig.rehashOnLogin = false
    assertEquals(PasswordRehashResult.DISABLED, rehash(user))

    passwordsConfig.rehashOnLogin = true
    passwordsConfig.hashingAlgorithm = HashingAlgorithm.LIBRELOGIN_SHA512
    assertEquals(PasswordRehashResult.NOT_NEEDED, rehash(user))

    assertEquals(before, storedPassword(user))
  }

  @Test
  fun `a login session completes only with the credentials stored now`() {
    val user = storeUser(Argon2CredentialsHasher(16, 128, 1, 1).hash(password))
    val readBefore = loginSession(user)
    val readBeforeToo = loginSession(user)
    service.updatePassword(user, "password2").get(30, TimeUnit.SECONDS)

    assertEquals(
      LoginAuthSession.AuthTaskResult.CredentialsChanged,
      readBefore.enqueueAuthTask(password, null).get(30, TimeUnit.SECONDS),
    )
    assertFalse(readBefore.isAuthenticated)
    assertEquals(
      LoginAuthSession.AuthTaskResult.CredentialsChanged,
      readBeforeToo.enqueueAuthTask("password2", null).get(30, TimeUnit.SECONDS),
    )
    assertFalse(readBeforeToo.isAuthenticated)

    val readAfter = loginSession(user)
    assertEquals(
      LoginAuthSession.AuthTaskResult.Success,
      readAfter.enqueueAuthTask("password2", null).get(30, TimeUnit.SECONDS),
    )
  }

  @Test
  fun `a password BCrypt cannot hash keeps its hash when BCrypt is configured`() {
    val long = "p".repeat(BCryptCredentialsHasher.MAX_PASSWORD_BYTES + 8)
    val before = Argon2CredentialsHasher(16, 128, 1, 1).hash(long)
    val user = storeUser(before)
    passwordsConfig.hashingAlgorithm = HashingAlgorithm.BCRYPT

    assertEquals(PasswordRehashResult.UNSUPPORTED_PASSWORD, rehash(user, long))
    assertEquals(PasswordRehashResult.UNSUPPORTED_PASSWORD, rehash(user, long))

    assertEquals(before, storedPassword(user))
    assertTrue(verifies(user, long))
  }

  @Test
  fun `a password changed after the login wins over the rehash`() {
    val user = storeUser(BCryptCredentialsHasher().hash(password))
    val verifiedAtLogin = assertNotNull(credentials.findByUser(user))
    service.updatePassword(user, "newpassword2").get(30, TimeUnit.SECONDS)

    assertEquals(
      PasswordRehashResult.PASSWORD_CHANGED,
      service.rehashAfterLogin(verifiedAtLogin, password).get(30, TimeUnit.SECONDS),
    )
    assertTrue(verifies(user, "newpassword2"))
    assertEquals(false, verifies(user, password))
  }

  @Test
  fun `a password change queued at the same moment as the rehash wins`() {
    val user = storeUser(BCryptCredentialsHasher().hash(password))
    val verifiedAtLogin = assertNotNull(credentials.findByUser(user))
    val release = occupyQueue()

    // the rehash waits; the password change is queued after it but hashed first. Whichever of the
    // two writes comes first, the new password stays: the rehash writes only over the old hash.
    val rehashed = service.rehashAfterLogin(verifiedAtLogin, password)
    val changed = service.updatePassword(user, "newpassword2")
    release.countDown()
    changed.get(30, TimeUnit.SECONDS)
    val result = rehashed.get(30, TimeUnit.SECONDS)

    assertTrue(
      result == PasswordRehashResult.PASSWORD_CHANGED || result == PasswordRehashResult.REHASHED,
      "$result",
    )
    assertTrue(verifies(user, "newpassword2"))
    assertEquals(false, verifies(user, password))
  }

  @Test
  fun `a password removed meanwhile is not written back`() {
    val user = storeUser(BCryptCredentialsHasher().hash(password), TOTPSecret("ABCDEFGHIJKLMNOP"))
    val verifiedAtLogin = assertNotNull(credentials.findByUser(user))
    credentials.save(verifiedAtLogin.withoutPassword())

    assertEquals(
      PasswordRehashResult.PASSWORD_CHANGED,
      service.rehashAfterLogin(verifiedAtLogin, password).get(30, TimeUnit.SECONDS),
    )
    assertNull(storedPassword(user))
  }

  @Test
  fun `a saturated queue skips the rehash and a later login does it`() {
    val before = BCryptCredentialsHasher().hash(password)
    val user = storeUser(before)
    val release = occupyQueue()
    val waitingLogin = CompletableFuture<Unit>()
    queue.submitTask(UUID.randomUUID(), { waitingLogin.complete(Unit) }, {})

    assertEquals(PasswordRehashResult.QUEUE_SATURATED, rehash(user))
    release.countDown()
    waitingLogin.get(30, TimeUnit.SECONDS)
    assertEquals(before, storedPassword(user))

    assertEquals(PasswordRehashResult.REHASHED, rehash(user))
    assertEquals(HashingAlgorithm.ARGON2, storedPassword(user)?.algo)
  }

  @Test
  fun `one rehash per account at a time`() {
    val user = storeUser(BCryptCredentialsHasher().hash(password))
    val release = occupyQueue()

    val first = service.rehashAfterLogin(assertNotNull(credentials.findByUser(user)), password)
    assertEquals(PasswordRehashResult.ALREADY_QUEUED, rehash(user))
    release.countDown()

    assertEquals(PasswordRehashResult.REHASHED, first.get(30, TimeUnit.SECONDS))
    val after = storedPassword(user)
    assertEquals(PasswordRehashResult.NOT_NEEDED, rehash(user))
    assertEquals(after, storedPassword(user))
  }

  @Test
  fun `the startup count reads every database`() {
    storeUser(BCryptCredentialsHasher().hash(password))
    service.logPasswordAlgorithmCounts().get(30, TimeUnit.SECONDS)
  }
}
