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

import at.favre.lib.crypto.bcrypt.BCrypt
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher

class BCryptCredentialsHasherTests {

  private val hasher = BCryptCredentialsHasher()

  @Test
  fun `test correct password hash and verify`() {
    val password = "correctPassword"
    val hashedPassword = hasher.hash(password)

    val result = hasher.verify(password, hashedPassword.passwordHash)

    assertTrue(result)
  }

  @Test
  fun `test wrong password hash and verify failure`() {
    val password = "correctPassword"
    val wrongPassword = "wrongPassword"
    val hashedPassword = hasher.hash(password)

    val result = hasher.verify(wrongPassword, hashedPassword.passwordHash)

    assertFalse(result)
  }

  @Test
  fun `a password of 72 bytes is hashed and verifies, a longer one is refused without an exception`() {
    val password = "a".repeat(BCryptCredentialsHasher.MAX_PASSWORD_BYTES)
    val hashedPassword = hasher.hash(password)

    assertTrue(hasher.verify(password, hashedPassword.passwordHash))
    assertFalse(hasher.verify(password + "a", hashedPassword.passwordHash))
    assertFalse(hasher.verify("a".repeat(200), hashedPassword.passwordHash))
  }

  @Test
  fun `canHash counts UTF-8 bytes, not characters`() {
    assertTrue(hasher.canHash("a".repeat(BCryptCredentialsHasher.MAX_PASSWORD_BYTES)))
    assertFalse(hasher.canHash("a".repeat(BCryptCredentialsHasher.MAX_PASSWORD_BYTES + 1)))
    // 36 two-byte letters are 72 bytes, 37 are 74
    assertTrue(hasher.canHash("\u0105".repeat(36)))
    assertFalse(hasher.canHash("\u0105".repeat(37)))
  }

  @Test
  fun `a hash with a lower cost needs a rehash, the same or a higher cost does not`() {
    fun hashWithCost(cost: Int) =
      PasswordHash(BCrypt.withDefaults().hashToString(cost, "password1".toCharArray()))

    assertTrue(hasher.needsRehash(hashWithCost(4)))
    assertTrue(hasher.needsRehash(hashWithCost(BCryptCredentialsHasher.COST - 1)))
    assertFalse(hasher.needsRehash(hashWithCost(BCryptCredentialsHasher.COST)))
    assertFalse(hasher.needsRehash(hashWithCost(12)))
    assertFalse(hasher.needsRehash(hasher.hash("password1").passwordHash))
    // a lower-cost hash still verifies (the cost is read from the hash)
    assertTrue(hasher.verify("password1", hashWithCost(4)))
  }

  @Test
  fun `a hash without a readable cost does not need a rehash`() {
    assertFalse(hasher.needsRehash(PasswordHash("not-a-bcrypt-hash")))
    assertFalse(hasher.needsRehash(PasswordHash($$"$2a$xx$abc")))
  }
}
