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

package unit.crypto

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginLogitCredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.SHACredentialsHasher

/**
 * Hashes as LibreLogin 0.24.0 writes them. The expected values were computed once with Python's
 * hashlib from LibreLogin's algorithms (not with NavAuth's code):
 * - `SHA-*`: hex(SHA(hex(SHA(password)) + salt)), hex(SHA(password)) without a salt;
 * - `LOGIT-SHA-256`: hex(SHA-256(password + salt)), hex(SHA-256(password)) without a salt;
 * - hex is Java's `%064x`: lower case, padded only to 64 digits.
 */
class LibreLoginImportedHashesTests :
  FunSpec({
    val libreSha = LibreLoginSHACredentialsHasher()
    val logit = LibreLoginLogitCredentialsHasher()

    fun PasswordHash.verifiesOnly(hasher: (String, PasswordHash) -> Boolean, password: String) {
      hasher(password, this) shouldBe true
      hasher(password + "x", this) shouldBe false
      hasher("", this) shouldBe false
    }

    test("SHA-256 with a salt of 31 hex digits (LibreLogin's %016x salt can be shorter than 32)") {
      PasswordHash(
          "SHA256\$f2d8a9c3b1e7d40a6c9e2f1b8d3a7c5\$" +
            "bc81bfd344ee5d0d85ad39ea5577dde2bc4da4090d632f02f0bb6e45719ba6b4"
        )
        .verifiesOnly(libreSha::verify, "Secret123")
    }

    test("SHA-256 without a salt, as LibreLogin's Authy import writes it") {
      PasswordHash("SHA256\$2ed06766795d58a4f22d511a672f20a6b096d3fe5b56af3a744678a9a356fd82")
        .verifiesOnly(libreSha::verify, "Secret123")
    }

    test("SHA-512 of a non-ASCII password") {
      PasswordHash(
          "SHA512\$0a1b2c3d4e5f60718293a4b5c6d7e8f9\$" +
            "dd72aab5a1d227b67e3c0065f28123168d021a91d99ccbb8c96cc6b2a246cededd756ec12e0c03de830d" +
            "1ebecad6dac94a2753e33504ef61ef5b5c8376ab7bbd"
        )
        .verifiesOnly(libreSha::verify, "Zażółć1")
    }

    test("SHA-512 whose inner and outer digests start with zero digits (127 and 126 hex digits)") {
      PasswordHash(
          "SHA512\$0a1b2c3d4e5f60718293a4b5c6d7e8f9\$" +
            "6915cea557a7634a22b4434726cdabf41d8dd86d6648e77a7221e74877a02a0ba7b8f95905b241149da7" +
            "4a68b902fa7193fd942d22e4154e9fbd641549b267"
        )
        .verifiesOnly(libreSha::verify, "Lead41")
    }

    test("LOGIT-SHA-256 with a salt that is not hex and contains a dollar sign") {
      PasswordHash(
          "SHA256\$Xy7\$Qp-salt\$e617eed2d9d99acb3e03afd23e6ee79a62bf31f22d5d9f16bb3a9f562335c39e"
        )
        .verifiesOnly(logit::verify, "Secret123")
    }

    test("LOGIT-SHA-256 without a salt") {
      PasswordHash("SHA256\$2ed06766795d58a4f22d511a672f20a6b096d3fe5b56af3a744678a9a356fd82")
        .verifiesOnly(logit::verify, "Secret123")
    }

    test(
      "LOGIT rows that NavAuth stored as SHA256 before the fix verify, whatever the salt's case"
    ) {
      val sha = SHACredentialsHasher()
      // salt a1b2c3d4e5f60718, then A1B2C3D4E5F60718, decoded to bytes; Base64 without padding
      PasswordHash("pbkdf2-sha256\$obLD1OX2Bxg\$nyxM9KeypfyP18RgfjTuSJHEEhUonkHURvJQZCq0Dgk")
        .verifiesOnly(sha::verify, "Secret123")
      PasswordHash("pbkdf2-sha256\$obLD1OX2Bxg\$GE5VFTIxCTYd0sC4kGLq69DCkdWgYZSPUWrKq1PL9xw")
        .verifiesOnly(sha::verify, "Secret123")
    }

    test("a PBKDF2 SHA256 or SHA512 hash still verifies only with its password") {
      val sha = SHACredentialsHasher()
      sha.hash("Secret123").passwordHash.verifiesOnly(sha::verify, "Secret123")
    }

    test("LIBRELOGIN_LOGIT_SHA256 verifies imported hashes and never hashes a new password") {
      CredentialsHasherFactory(PasswordsConfig())
        .createHasher(HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256)
        .shouldBeInstanceOf<LibreLoginLogitCredentialsHasher>()
      shouldThrow<UnsupportedOperationException> { logit.hash("Secret123") }
    }

    test("a stored LibreLogin hash that is not hex is refused") {
      shouldThrow<IllegalArgumentException> {
        LibreLoginSHACredentialsHasher.LibreLoginPasswordHash.fromPasswordHash(
          PasswordHash("SHA256\$salt\$not-hex")
        )
      }
    }
  })
