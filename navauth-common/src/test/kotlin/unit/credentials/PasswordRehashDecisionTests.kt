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

import at.favre.lib.crypto.bcrypt.BCrypt
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.Argon2CredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.SHACredentialsHasher

/** Which stored hashes a login moves to the configured algorithm and settings. */
class PasswordRehashDecisionTests :
  FunSpec({
    fun factory(algorithm: HashingAlgorithm, argon2: PasswordsConfig.Argon2Config.() -> Unit = {}) =
      CredentialsHasherFactory(
        PasswordsConfig().apply {
          hashingAlgorithm = algorithm
          this.argon2.apply {
            memoryKb = 256
            iterations = 2
            parallelism = 2
            hashLength = 16
          }
          this.argon2.argon2()
        }
      )

    val bcrypt =
      HashedPassword(
        PasswordHash(BCrypt.withDefaults().hashToString(10, "password1".toCharArray())),
        HashingAlgorithm.BCRYPT,
      )
    val weakBcrypt =
      HashedPassword(
        PasswordHash(BCrypt.withDefaults().hashToString(4, "password1".toCharArray())),
        HashingAlgorithm.BCRYPT,
      )
    val argon2 = Argon2CredentialsHasher(16, 256, 2, 2).hash("password1")
    val weakArgon2 = Argon2CredentialsHasher(16, 128, 2, 2).hash("password1")
    val pbkdf2 = SHACredentialsHasher().hash("password1")
    val pbkdf2Sha256 = HashedPassword(pbkdf2.passwordHash, HashingAlgorithm.SHA256)
    val libreLoginSha512 = LibreLoginSHACredentialsHasher().hash("password1")
    val libreLoginSha256 =
      HashedPassword(
        PasswordHash(
          "SHA256$" + LibreLoginSHACredentialsHasher.plainHash("password1", HashingAlgorithm.SHA256)
        ),
        HashingAlgorithm.LIBRELOGIN_SHA256,
      )
    val logit =
      HashedPassword(
        PasswordHash(
          "SHA256$" + LibreLoginSHACredentialsHasher.plainHash("password1", HashingAlgorithm.SHA256)
        ),
        HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256,
      )
    val legacy = listOf(pbkdf2, pbkdf2Sha256, libreLoginSha512, libreLoginSha256, logit)

    test("with BCRYPT: every other algorithm and a lower BCrypt cost are rehashed") {
      val factory = factory(HashingAlgorithm.BCRYPT)

      factory.needsRehash(bcrypt) shouldBe false
      factory.needsRehash(weakBcrypt) shouldBe true
      factory.needsRehash(argon2) shouldBe true
      legacy.forEach { factory.needsRehash(it) shouldBe true }
    }

    test("with ARGON2: every other algorithm and weaker Argon2 settings are rehashed") {
      val factory = factory(HashingAlgorithm.ARGON2)

      factory.needsRehash(argon2) shouldBe false
      factory.needsRehash(weakArgon2) shouldBe true
      factory.needsRehash(bcrypt) shouldBe true
      factory.needsRehash(weakBcrypt) shouldBe true
      legacy.forEach { factory.needsRehash(it) shouldBe true }
    }

    test("raising an Argon2 setting rehashes, lowering one does not") {
      factory(HashingAlgorithm.ARGON2) { iterations = 3 }.needsRehash(argon2) shouldBe true
      factory(HashingAlgorithm.ARGON2) { memoryKb = 512 }.needsRehash(argon2) shouldBe true
      factory(HashingAlgorithm.ARGON2) { parallelism = 4 }.needsRehash(argon2) shouldBe true
      factory(HashingAlgorithm.ARGON2) { hashLength = 32 }.needsRehash(argon2) shouldBe true
      factory(HashingAlgorithm.ARGON2) { memoryKb = 128 }.needsRehash(argon2) shouldBe false
      factory(HashingAlgorithm.ARGON2) { iterations = 1 }.needsRehash(argon2) shouldBe false
    }

    test("an algorithm that cannot hash new passwords rehashes nothing") {
      HashingAlgorithm.entries
        .filterNot { it in CredentialsHasherFactory.NEW_PASSWORD_ALGORITHMS }
        .forEach { configured ->
          val factory = factory(configured)
          (legacy + bcrypt + weakBcrypt + argon2).forEach { factory.needsRehash(it) shouldBe false }
        }
    }

    test("hashers without settings never ask for a rehash of their own hashes") {
      SHACredentialsHasher().needsRehash(pbkdf2.passwordHash) shouldBe false
      LibreLoginSHACredentialsHasher().needsRehash(libreLoginSha512.passwordHash) shouldBe false
    }
  })
