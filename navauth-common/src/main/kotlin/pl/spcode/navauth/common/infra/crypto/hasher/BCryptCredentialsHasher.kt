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

package pl.spcode.navauth.common.infra.crypto.hasher

import at.favre.lib.crypto.bcrypt.BCrypt
import pl.spcode.navauth.common.application.credentials.CredentialsHasher
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash

class BCryptCredentialsHasher : CredentialsHasher {

  companion object {
    /** BCrypt reads at most this many bytes of a UTF-8 password; longer ones cannot be hashed. */
    const val MAX_PASSWORD_BYTES = 72

    /** The cost (log2 of the rounds) of every new hash. */
    const val COST = 10

    private val hasher: BCrypt.Hasher = BCrypt.withDefaults()
    private val verifier: BCrypt.Verifyer = BCrypt.verifyer()
  }

  override fun hash(password: String): HashedPassword {
    val hash: String = hasher.hashToString(COST, password.toCharArray())
    return HashedPassword(PasswordHash(hash), HashingAlgorithm.BCRYPT)
  }

  override fun canHash(password: String): Boolean =
    password.toByteArray(Charsets.UTF_8).size <= MAX_PASSWORD_BYTES

  /** A hash with a lower cost than [COST]; a higher cost is kept. */
  override fun needsRehash(passwordHash: PasswordHash): Boolean {
    // $<version>$<cost>$<salt><hash>
    val cost = passwordHash.value.split('$').getOrNull(2)?.toIntOrNull() ?: return false
    return cost < COST
  }

  override fun verify(password: String, passwordHash: PasswordHash): Boolean {
    val passwordBytes = password.toByteArray(Charsets.UTF_8)
    // the library throws for longer input; no stored hash was made from such a password
    if (passwordBytes.size > MAX_PASSWORD_BYTES) return false
    return verifier.verify(passwordBytes, passwordHash.value.toByteArray()).verified
  }
}
