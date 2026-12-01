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

package unit.credentials

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.ExecutionException
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.credentials.queue.EncryptionQueueService
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.TOTP2FA

class UserCredentialsServiceTests :
  FunSpec({
    val totp2fa = TOTP2FA()

    fun service() =
      UserCredentialsService(
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
        mockk(relaxed = true),
      )

    fun credentials() =
      UserCredentials.create(UserUuid(UUID.randomUUID()), null, totp2fa.generateSecret())

    test("a TOTP code is accepted once") {
      val service = service()
      val credentials = credentials()
      val code = totp2fa.generateTOTP(credentials.totpSecret!!)

      service.verifyCode(credentials, code) shouldBe true
      service.verifyCode(credentials, code) shouldBe false
    }

    test("a checked code stays usable until it is used") {
      val service = service()
      val credentials = credentials()
      val code = totp2fa.generateTOTP(credentials.totpSecret!!)

      val step = service.findUnusedCodeStep(credentials, code)
      step.shouldNotBeNull()
      service.findUnusedCodeStep(credentials, code) shouldBe step

      service.useCodeStep(credentials, step) shouldBe true
      service.findUnusedCodeStep(credentials, code).shouldBeNull()
      service.useCodeStep(credentials, step) shouldBe false
    }

    test("a code of an older step is refused after a newer one was accepted") {
      val service = service()
      val credentials = credentials()
      val now = System.currentTimeMillis() / 1000
      val current = totp2fa.generateTOTP(credentials.totpSecret!!, now)
      val previous = totp2fa.generateTOTP(credentials.totpSecret, now - 30)

      service.verifyCode(credentials, current) shouldBe true
      if (previous != current) {
        service.verifyCode(credentials, previous) shouldBe false
      }
    }

    test("accepted codes of one account do not affect another account") {
      val service = service()
      val first = credentials()
      val second = UserCredentials.create(UserUuid(UUID.randomUUID()), null, first.totpSecret)
      val code = totp2fa.generateTOTP(first.totpSecret!!)

      service.verifyCode(first, code) shouldBe true
      service.verifyCode(second, code) shouldBe true
    }

    test("an algorithm that only checks imported hashes gives a failed hash and queues nothing") {
      HashingAlgorithm.entries
        .filterNot { it == HashingAlgorithm.BCRYPT || it == HashingAlgorithm.ARGON2 }
        .forEach { algorithm ->
          val queue = mockk<EncryptionQueueService>()
          val service =
            UserCredentialsService(
              mockk(relaxed = true),
              mockk(relaxed = true),
              CredentialsHasherFactory(PasswordsConfig().apply { hashingAlgorithm = algorithm }),
              queue,
              mockk(relaxed = true),
            )

          val future = service.enqueueHashPassword("password1", UUID.randomUUID())

          future.isCompletedExceptionally shouldBe true
          val cause = shouldThrow<ExecutionException> { future.get() }.cause
          cause.shouldBeInstanceOf<IllegalArgumentException>()
          cause.message shouldContain "$algorithm"
          cause.message shouldContain "BCRYPT or ARGON2"
          verify(exactly = 0) { queue.submitTask(any(), any(), any()) }
        }
    }

    test("a wrong TOTP code is refused") {
      val service = service()
      val credentials = credentials()
      val code = totp2fa.generateTOTP(credentials.totpSecret!!)
      val wrong = if (code == "000000") "000001" else "000000"

      service.verifyCode(credentials, wrong) shouldBe false
      service.verifyCode(credentials, code) shouldBe true
    }

    test("the code that confirmed a 2FA setup is not accepted again") {
      val service = service()
      val credentials = credentials()
      val secret = credentials.totpSecret!!
      val code = totp2fa.generateTOTP(secret)

      service.verifySetupCode(credentials.userUuid, secret, code) shouldBe true
      service.findUnusedCodeStep(credentials, code).shouldBeNull()
      service.verifySetupCode(credentials.userUuid, secret, code) shouldBe false
    }

    test("a wrong setup code is refused and uses nothing up") {
      val service = service()
      val credentials = credentials()
      val secret = credentials.totpSecret!!
      val code = totp2fa.generateTOTP(secret)
      val wrong = if (code == "000000") "000001" else "000000"

      service.verifySetupCode(credentials.userUuid, secret, wrong) shouldBe false
      service.verifyCode(credentials, code) shouldBe true
    }
  })
