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

package pl.spcode.navauth.common.application.credentials

import com.google.inject.Inject
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.hasher.Argon2CredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginLogitCredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.SHACredentialsHasher

class CredentialsHasherFactory @Inject constructor(val passwordsConfig: PasswordsConfig) {

  companion object {
    /** The algorithms [createDefaultHasher] can hash new passwords with. */
    val NEW_PASSWORD_ALGORITHMS: Set<HashingAlgorithm> =
      setOf(HashingAlgorithm.BCRYPT, HashingAlgorithm.ARGON2)
  }

  /**
   * The hasher for new passwords, from `passwordsConfig.hashingAlgorithm` of `config.yml`.
   *
   * @throws IllegalArgumentException if that algorithm can only verify imported hashes
   */
  fun createDefaultHasher(): CredentialsHasher {
    return when (val algorithm = passwordsConfig.hashingAlgorithm) {
      HashingAlgorithm.BCRYPT -> BCryptCredentialsHasher()
      HashingAlgorithm.ARGON2 -> argon2Hasher()
      else ->
        throw IllegalArgumentException(
          "passwordsConfig.hashingAlgorithm $algorithm in config.yml cannot hash new passwords " +
            "(it only checks passwords imported from another plugin). Set it to BCRYPT or ARGON2."
        )
    }
  }

  /**
   * Whether [stored] should be replaced by a new hash of the same password: its algorithm is not
   * the configured `hashingAlgorithm`, or the configured hasher writes stronger settings
   * ([CredentialsHasher.needsRehash]). False when the configured algorithm cannot hash new
   * passwords.
   */
  fun needsRehash(stored: HashedPassword): Boolean {
    val configured = passwordsConfig.hashingAlgorithm
    if (configured !in NEW_PASSWORD_ALGORITHMS) return false
    return stored.algo != configured || createDefaultHasher().needsRehash(stored.passwordHash)
  }

  fun createHasher(algo: HashingAlgorithm): CredentialsHasher {
    return when (algo) {
      HashingAlgorithm.BCRYPT -> BCryptCredentialsHasher()
      HashingAlgorithm.ARGON2 -> argon2Hasher()
      HashingAlgorithm.SHA256,
      HashingAlgorithm.SHA512 -> SHACredentialsHasher()
      HashingAlgorithm.LIBRELOGIN_SHA256,
      HashingAlgorithm.LIBRELOGIN_SHA512 -> LibreLoginSHACredentialsHasher()
      HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256 -> LibreLoginLogitCredentialsHasher()
    }
  }

  private fun argon2Hasher() =
    Argon2CredentialsHasher(
      hashLength = passwordsConfig.argon2.hashLength,
      memoryKb = passwordsConfig.argon2.memoryKb,
      iterations = passwordsConfig.argon2.iterations,
      parallelism = passwordsConfig.argon2.parallelism,
    )
}
