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

package pl.spcode.navauth.common.infra.crypto.hasher

import java.security.MessageDigest
import pl.spcode.navauth.common.application.credentials.CredentialsHasher
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher.LibreLoginPasswordHash

/**
 * LibreLogin's `LOGIT-SHA-256` (`HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256`), which LibreLogin's
 * LogIt import writes: hex(SHA-256(password + salt)), or hex(SHA-256(password)) without a salt. The
 * salt is text, not hex. Stored as [LibreLoginPasswordHash] with the base algorithm `SHA256`. It
 * only verifies imported passwords; new passwords are never hashed with it.
 */
class LibreLoginLogitCredentialsHasher : CredentialsHasher {

  override fun hash(password: String): HashedPassword {
    throw UnsupportedOperationException(
      "${HashingAlgorithm.LIBRELOGIN_LOGIT_SHA256} only verifies imported passwords"
    )
  }

  override fun verify(password: String, passwordHash: PasswordHash): Boolean {
    val logitHash = LibreLoginPasswordHash.fromPasswordHash(passwordHash)
    val hashedInput =
      LibreLoginSHACredentialsHasher.plainHash(
        password + logitHash.saltHex.orEmpty(),
        logitHash.baseAlgorithm,
      )
    return MessageDigest.isEqual(
      hashedInput.toByteArray(Charsets.UTF_8),
      logitHash.hashHex.toByteArray(Charsets.UTF_8),
    )
  }
}
