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

import java.math.BigInteger
import java.security.MessageDigest
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.application.credentials.CredentialsHasher
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash

/**
 * LibreLogin's `SHA-256` and `SHA-512`: hex(SHA(hex(SHA(password)) + salt)), or hex(SHA(password))
 * for a row without a salt (rows LibreLogin's Authy import wrote).
 */
class LibreLoginSHACredentialsHasher : CredentialsHasher {

  private val logger: Logger = LoggerFactory.getLogger(LibreLoginSHACredentialsHasher::class.java)

  companion object {
    private val random = java.security.SecureRandom()
    private val hexPattern = Regex("^[0-9a-fA-F]+$")

    /**
     * hex of the [baseAlgorithm] digest of [input], formatted like LibreLogin (`%064x`: lower case,
     * leading zeros only up to 64 digits).
     */
    fun plainHash(input: String, baseAlgorithm: HashingAlgorithm): String {
      val digest =
        when (baseAlgorithm) {
          HashingAlgorithm.SHA256 -> MessageDigest.getInstance("SHA-256")
          HashingAlgorithm.SHA512 -> MessageDigest.getInstance("SHA-512")
          else -> throw IllegalArgumentException("Unsupported base SHA algorithm: $baseAlgorithm")
        }
      return String.format("%064x", BigInteger(1, digest.digest(input.toByteArray())))
    }
  }

  override fun hash(password: String): HashedPassword {
    val baseAlgo = HashingAlgorithm.SHA512
    val salt = randomSalt()
    val plain = plainHash(password, baseAlgo)
    val hash = plainHash(plain + salt, baseAlgo)
    val libreLoginHash = LibreLoginPasswordHash.fromRaw(hash, salt, baseAlgo)
    logger.warn(
      "Generated {} hash which is not considered secure and reliable.",
      HashingAlgorithm.LIBRELOGIN_SHA512.name,
    )
    return HashedPassword(libreLoginHash.toPasswordHash(), HashingAlgorithm.LIBRELOGIN_SHA512)
  }

  override fun verify(password: String, passwordHash: PasswordHash): Boolean {
    val libreLoginHash = LibreLoginPasswordHash.fromPasswordHash(passwordHash)
    val passwordDigest = plainHash(password, libreLoginHash.baseAlgorithm)
    val hashedInput =
      libreLoginHash.saltHex?.let { plainHash(passwordDigest + it, libreLoginHash.baseAlgorithm) }
        ?: passwordDigest
    return MessageDigest.isEqual(
      hashedInput.toByteArray(Charsets.UTF_8),
      libreLoginHash.hashHex.toByteArray(Charsets.UTF_8),
    )
  }

  private fun randomSalt(): String {
    val bytes = ByteArray(16)
    random.nextBytes(bytes)
    return String.format("%016x", BigInteger(1, bytes))
  }

  /**
   * A LibreLogin hash as NavAuth stores it: `<SHA256|SHA512>$<salt>$<hash>`, or `<SHA…>$<hash>` for
   * a row without a salt. [saltHex] is the salt exactly as LibreLogin stored it: hex for `SHA-*`,
   * any text for `LOGIT-SHA-256` (it may contain `$`; the hash never does).
   */
  class LibreLoginPasswordHash(
    val hashHex: String,
    val saltHex: String?,
    val baseAlgorithm: HashingAlgorithm,
  ) {

    init {
      require(baseAlgorithm == HashingAlgorithm.SHA256 || baseAlgorithm == HashingAlgorithm.SHA512)
      require(hexPattern.matches(hashHex)) { "LibreLogin hash is not hex" }
    }

    companion object {
      fun fromRaw(
        hashHex: String,
        saltHex: String?,
        baseAlgorithm: HashingAlgorithm,
      ): LibreLoginPasswordHash {
        return LibreLoginPasswordHash(hashHex, saltHex, baseAlgorithm)
      }

      fun fromPasswordHash(passwordHash: PasswordHash): LibreLoginPasswordHash {
        val value = passwordHash.value
        val first = value.indexOf('$')
        val last = value.lastIndexOf('$')
        require(first > 0) { "Invalid LibreLogin hash format" }
        val salt = if (first == last) null else value.substring(first + 1, last)
        val algorithm =
          HashingAlgorithm.entries.find { it.name == value.substring(0, first).uppercase() }
            ?: throw IllegalArgumentException("Invalid LibreLogin hash format")
        return fromRaw(value.substring(last + 1), salt, algorithm)
      }
    }

    fun toPasswordHash(): PasswordHash {
      val prefix = baseAlgorithm.name
      return PasswordHash(if (saltHex == null) "$prefix$$hashHex" else "$prefix$$saltHex$$hashHex")
    }
  }
}
