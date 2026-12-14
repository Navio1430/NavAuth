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

package unit.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.Argon2CredentialsHasher

class Argon2CredentialsHasherTests {

  @Test
  fun `default hasher produces PHC with correct properties`() {
    val hasher = Argon2CredentialsHasher()
    val phc = hasher.hash("TestPassword123!").passwordHash.value

    val parts = phc.split("$")
    assertEquals(parts[1], "argon2id")
    assertEquals(parts[2], "v=19")
    assertEquals(parts[3], "m=65536,t=3,p=4")
  }

  @Test
  fun `custom hasher produces PHC with matching properties`() {
    val hasher =
      Argon2CredentialsHasher(hashLength = 32, memoryKb = 128, iterations = 5, parallelism = 2)
    val phc = hasher.hash("TestPassword123!").passwordHash.value

    val parts = phc.split("$")
    assertEquals(parts[1], "argon2id")
    assertEquals(parts[2], "v=19")
    assertEquals(parts[3], "m=128,t=5,p=2")
  }

  @Test
  fun `hash and verify round-trip with default hasher`() {
    val hasher = Argon2CredentialsHasher()
    val password = "TestPassword123!"

    val hashed = hasher.hash(password)

    assertTrue(hasher.verify(password, hashed.passwordHash))
    assertFalse(hasher.verify("wrongPassword", hashed.passwordHash))
  }

  @Test
  fun `hash and verify round-trip with custom hasher`() {
    val hasher =
      Argon2CredentialsHasher(hashLength = 32, memoryKb = 128, iterations = 5, parallelism = 2)
    val password = "TestPassword123!"

    val hashed = hasher.hash(password)

    assertTrue(hasher.verify(password, hashed.passwordHash))
    assertFalse(hasher.verify("wrongPassword", hashed.passwordHash))
  }

  @Test
  fun `verify with manually crafted argon2id PHC works`() {
    val hasher = Argon2CredentialsHasher()
    val phc = $$"$argon2id$v=19$m=65536,t=3,p=4$cz7sQK/RvBYgFpiBqQxM3w$6fo3usNp7CdtjYZxbfT0OA"
    val passwordHash = PasswordHash(phc)

    assertTrue(hasher.verify("TestPassword123!", passwordHash))
    assertFalse(hasher.verify("wrong", passwordHash))
  }

  @Test
  fun `verify with manually crafted argon2i PHC works`() {
    val hasher = Argon2CredentialsHasher()
    val phc = $$"$argon2i$v=19$m=16,t=2,p=1$VklGNXdOeU9KaDZrNkoybQ$Jx2+0wy31xNwJCHDNB19YQ"
    val passwordHash = PasswordHash(phc)

    assertTrue(hasher.verify("TestPassword123!", passwordHash))
    assertFalse(hasher.verify("wrong", passwordHash))
  }

  @Test
  fun `a hash with weaker settings needs a rehash, the same or stronger settings do not`() {
    val configured =
      Argon2CredentialsHasher(hashLength = 16, memoryKb = 256, iterations = 2, parallelism = 2)
    fun hashWith(
      hashLength: Int = 16,
      memoryKb: Int = 256,
      iterations: Int = 2,
      parallel: Int = 2,
    ) = Argon2CredentialsHasher(hashLength, memoryKb, iterations, parallel).hash("pw1").passwordHash

    assertFalse(configured.needsRehash(configured.hash("pw1").passwordHash))
    assertTrue(configured.needsRehash(hashWith(memoryKb = 128)))
    assertTrue(configured.needsRehash(hashWith(iterations = 1)))
    assertTrue(configured.needsRehash(hashWith(parallel = 1)))
    assertTrue(configured.needsRehash(hashWith(hashLength = 8)))
    // stronger settings are kept: lowering a setting never rehashes stored passwords
    assertFalse(configured.needsRehash(hashWith(memoryKb = 512)))
    assertFalse(configured.needsRehash(hashWith(iterations = 3)))
    assertFalse(configured.needsRehash(hashWith(parallel = 4)))
    assertFalse(configured.needsRehash(hashWith(hashLength = 32)))
    assertFalse(
      configured.needsRehash(
        hashWith(memoryKb = 512, iterations = 3, parallel = 4, hashLength = 32)
      )
    )
  }

  @Test
  fun `argon2i, argon2d and version 16 hashes need a rehash, unreadable ones do not`() {
    val configured =
      Argon2CredentialsHasher(hashLength = 16, memoryKb = 16, iterations = 2, parallelism = 1)

    assertTrue(
      configured.needsRehash(
        PasswordHash($$"$argon2i$v=19$m=16,t=2,p=1$VklGNXdOeU9KaDZrNkoybQ$Jx2+0wy31xNwJCHDNB19YQ")
      )
    )
    assertTrue(
      configured.needsRehash(
        PasswordHash($$"$argon2d$v=19$m=16,t=2,p=1$VklGNXdOeU9KaDZrNkoybQ$xWb4I3lKxryS2fVn11QgSQ")
      )
    )
    assertTrue(
      configured.needsRehash(
        PasswordHash($$"$argon2id$v=16$m=16,t=2,p=1$VklGNXdOeU9KaDZrNkoybQ$xWb4I3lKxryS2fVn11QgSQ")
      )
    )
    assertFalse(configured.needsRehash(PasswordHash("not-an-argon2-hash")))
  }

  @Test
  fun `verify with manually crafted argon2d PHC works`() {
    val hasher = Argon2CredentialsHasher()
    val phc = $$"$argon2d$v=19$m=16,t=2,p=1$VklGNXdOeU9KaDZrNkoybQ$xWb4I3lKxryS2fVn11QgSQ"
    val passwordHash = PasswordHash(phc)

    assertTrue(hasher.verify("TestPassword123!", passwordHash))
    assertFalse(hasher.verify("wrong", passwordHash))
  }
}
