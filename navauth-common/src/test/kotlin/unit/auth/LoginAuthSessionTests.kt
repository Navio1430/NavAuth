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

package unit.auth

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import pl.spcode.navauth.common.application.credentials.PasswordRehashResult
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.player.PlayerAdapter
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal
import pl.spcode.navauth.common.infra.auth.LoginAuthSession
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash

private const val MAX_LOGIN_ATTEMPTS = 3

private class CountingLoginSession(credentials: UserCredentials, service: UserCredentialsService) :
  LoginAuthSession<PlayerAdapter>(
    mockk<PlayerAdapter>(relaxed = true) {
      every { identifier } returns UUID.randomUUID()
      every { isOnline() } returns true
    },
    credentials,
    service,
    MAX_LOGIN_ATTEMPTS,
    // the real bus: a successful login posts an event through it
    NavAuthEventBusInternal(),
  ) {
  val tooManyAttemptsCalls = AtomicInteger()
  val credentialsChangedCalls = AtomicInteger()

  override fun onTooManyLoginAttempts() {
    tooManyAttemptsCalls.incrementAndGet()
  }

  override fun onCredentialsChanged() {
    credentialsChangedCalls.incrementAndGet()
  }
}

class LoginAuthSessionTests :
  FunSpec({
    fun twoFactorOnlyCredentials(): UserCredentials =
      mockk<UserCredentials> {
        every { isTwoFactorEnabled } returns true
        every { isPasswordRequired } returns false
      }

    test("parallel wrong 2FA codes are verified at most maxLoginAttempts times") {
      val credentials = twoFactorOnlyCredentials()
      val verifications = AtomicInteger()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } answers
            {
              verifications.incrementAndGet()
              Thread.sleep(2)
              null
            }
        }
      val session = CountingLoginSession(credentials, service)

      val threads = 32
      val executor = Executors.newFixedThreadPool(threads)
      val start = CountDownLatch(1)
      val tooManyResults = AtomicInteger()
      try {
        val futures =
          (1..threads).map {
            executor.submit {
              start.await()
              repeat(20) {
                try {
                  val result = session.enqueueAuthTask(null, "000000").get(5, TimeUnit.SECONDS)
                  if (result == LoginAuthSession.AuthTaskResult.FailedTooManyAttempts) {
                    tooManyResults.incrementAndGet()
                  }
                } catch (_: EncryptionTaskAlreadyQueuedException) {
                  // refused while another attempt is verified
                }
              }
            }
          }
        start.countDown()
        futures.forEach { it.get(30, TimeUnit.SECONDS) }
      } finally {
        executor.shutdownNow()
      }

      verifications.get() shouldBeLessThanOrEqual MAX_LOGIN_ATTEMPTS
      session.tooManyAttemptsCalls.get() shouldBe 1
      (tooManyResults.get() >= 1) shouldBe true
    }

    test("a second attempt while one is verified is refused") {
      val credentials = twoFactorOnlyCredentials()
      val entered = CountDownLatch(1)
      val release = CountDownLatch(1)
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } answers
            {
              entered.countDown()
              release.await(5, TimeUnit.SECONDS)
              null
            }
        }
      val session = CountingLoginSession(credentials, service)

      val first = Thread { session.enqueueAuthTask(null, "000000") }
      first.start()
      entered.await(5, TimeUnit.SECONDS) shouldBe true

      shouldThrow<EncryptionTaskAlreadyQueuedException> { session.enqueueAuthTask(null, "111111") }

      release.countDown()
      first.join(5000)

      // the attempt slot is free again once the first attempt completed
      session.enqueueAuthTask(null, "222222").get(5, TimeUnit.SECONDS) shouldBe
        LoginAuthSession.AuthTaskResult.WrongCredentials
    }

    test("no code is verified once the attempts are used up") {
      val credentials = twoFactorOnlyCredentials()
      val verifications = AtomicInteger()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } answers
            {
              verifications.incrementAndGet()
              null
            }
        }
      val session = CountingLoginSession(credentials, service)

      repeat(MAX_LOGIN_ATTEMPTS + 2) { session.enqueueAuthTask(null, "000000").get() }

      verifications.get() shouldBe MAX_LOGIN_ATTEMPTS
      session.tooManyAttemptsCalls.get() shouldBe 1
    }

    test("an invalidated session does not verify codes") {
      val credentials = twoFactorOnlyCredentials()
      val verifications = AtomicInteger()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } answers
            {
              verifications.incrementAndGet()
              1L
            }
          every { useCodeStep(credentials, any()) } returns true
        }
      val session = CountingLoginSession(credentials, service)
      session.markInvalidated()

      session.enqueueAuthTask(null, "000000").get() shouldBe
        LoginAuthSession.AuthTaskResult.FailedTooManyAttempts
      verifications.get() shouldBe 0
      session.isAuthenticated shouldBe false
    }

    fun passwordCredentials(twoFactor: Boolean = false): UserCredentials =
      UserCredentials.create(
        UserUuid(UUID.randomUUID()),
        HashedPassword(PasswordHash("stored-hash"), HashingAlgorithm.BCRYPT),
        if (twoFactor) TOTPSecret("ABCDEFGHIJKLMNOP") else null,
      )

    test("a password login asks for a rehash only once the player is logged in") {
      val credentials = passwordCredentials()
      val sessionRef = AtomicReference<CountingLoginSession>()
      val loggedInAtRehash = AtomicReference<Boolean>()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { enqueueVerifyPassword(credentials, "wrong1", any()) } returns
            CompletableFuture.completedFuture(false)
          every { enqueueVerifyPassword(credentials, "right1", any()) } returns
            CompletableFuture.completedFuture(true)
          every { rehashAfterLogin(credentials, any()) } answers
            {
              loggedInAtRehash.set(sessionRef.get().isAuthenticated)
              CompletableFuture.completedFuture(PasswordRehashResult.REHASHED)
            }
        }
      val session = CountingLoginSession(credentials, service).also { sessionRef.set(it) }

      session.enqueueAuthTask("wrong1", null).get() shouldBe
        LoginAuthSession.AuthTaskResult.WrongCredentials
      verify(exactly = 0) { service.rehashAfterLogin(any(), any()) }

      session.enqueueAuthTask("right1", null).get() shouldBe LoginAuthSession.AuthTaskResult.Success
      verify(exactly = 1) { service.rehashAfterLogin(credentials, "right1") }
      loggedInAtRehash.get() shouldBe true
    }

    test("a rehash that fails to start does not fail the login") {
      val credentials = passwordCredentials()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { enqueueVerifyPassword(credentials, any(), any()) } returns
            CompletableFuture.completedFuture(true)
          every { rehashAfterLogin(credentials, any()) } throws IllegalStateException("boom")
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask("right1", null).get() shouldBe LoginAuthSession.AuthTaskResult.Success
      session.isAuthenticated shouldBe true
    }

    test("a 2FA-only login never rehashes, even when a password was typed") {
      val credentials = twoFactorOnlyCredentials()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } returns 7L
          every { useCodeStep(credentials, 7L) } returns true
          every { rehashAfterLogin(any(), any()) } returns
            CompletableFuture.completedFuture(PasswordRehashResult.REHASHED)
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask("typed1", "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.Success
      verify(exactly = 0) { service.rehashAfterLogin(any(), any()) }
    }

    test("a right password with a 2FA code used up meanwhile is no login and no rehash") {
      val credentials = passwordCredentials(twoFactor = true)
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(any()) } returns CompletableFuture.completedFuture(true)
          every { findUnusedCodeStep(credentials, any()) } returns 7L
          every { enqueueVerifyPassword(credentials, any(), any()) } returns
            CompletableFuture.completedFuture(true)
          every { useCodeStep(credentials, 7L) } returnsMany listOf(false, true)
          every { rehashAfterLogin(credentials, any()) } returns
            CompletableFuture.completedFuture(PasswordRehashResult.REHASHED)
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask("right1", "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.WrongCredentials
      verify(exactly = 0) { service.rehashAfterLogin(any(), any()) }

      session.enqueueAuthTask("right1", "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.Success
      verify(exactly = 1) { service.rehashAfterLogin(credentials, "right1") }
    }

    test("a login completes only while the stored credentials are the ones the session read") {
      val credentials = passwordCredentials(twoFactor = true)
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(credentials) } returns CompletableFuture.completedFuture(false)
          every { findUnusedCodeStep(credentials, any()) } returns 7L
          every { enqueueVerifyPassword(credentials, any(), any()) } returns
            CompletableFuture.completedFuture(true)
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask("right1", "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.CredentialsChanged
      session.isAuthenticated shouldBe false
      session.credentialsChangedCalls.get() shouldBe 1
      verify(exactly = 0) { service.useCodeStep(any(), any()) }
      verify(exactly = 0) { service.rehashAfterLogin(any(), any()) }

      session.enqueueAuthTask("right1", "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.FailedTooManyAttempts
      session.credentialsChangedCalls.get() shouldBe 1
    }

    test("a 2FA-only login completes only while the stored credentials are unchanged") {
      val credentials = twoFactorOnlyCredentials()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(credentials) } returns CompletableFuture.completedFuture(false)
          every { findUnusedCodeStep(credentials, any()) } returns 7L
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask(null, "123456").get() shouldBe
        LoginAuthSession.AuthTaskResult.CredentialsChanged
      session.isAuthenticated shouldBe false
      verify(exactly = 0) { service.useCodeStep(any(), any()) }
    }

    test("once the stored credentials changed, a wrong password ends the session too") {
      val credentials = passwordCredentials()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(credentials) } returns CompletableFuture.completedFuture(false)
          every { enqueueVerifyPassword(credentials, any(), any()) } returns
            CompletableFuture.completedFuture(false)
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask("other1", null).get() shouldBe
        LoginAuthSession.AuthTaskResult.CredentialsChanged
      session.tooManyAttemptsCalls.get() shouldBe 0
      session.credentialsChangedCalls.get() shouldBe 1
    }

    test("once the stored credentials changed, a wrong 2FA code ends the session too") {
      val credentials = twoFactorOnlyCredentials()
      val service =
        mockk<UserCredentialsService> {
          every { isStillStored(credentials) } returns CompletableFuture.completedFuture(false)
          every { findUnusedCodeStep(credentials, any()) } returns null
        }
      val session = CountingLoginSession(credentials, service)

      session.enqueueAuthTask(null, "000000").get() shouldBe
        LoginAuthSession.AuthTaskResult.CredentialsChanged
      session.credentialsChangedCalls.get() shouldBe 1
    }
  })
