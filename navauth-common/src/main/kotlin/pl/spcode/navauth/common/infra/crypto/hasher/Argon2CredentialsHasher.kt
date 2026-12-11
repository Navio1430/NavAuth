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

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import pl.spcode.navauth.common.application.credentials.CredentialsHasher
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.CryptoUtils
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash

class Argon2CredentialsHasher(
  private val hashLength: Int = 16,
  private val memoryKb: Int = 65536,
  private val iterations: Int = 3,
  private val parallelism: Int = 4,
) : CredentialsHasher {

  companion object {
    private const val SALT_LENGTH: Int = 16
  }

  override fun hash(password: String): HashedPassword {
    val salt = CryptoUtils.generateBytes(SALT_LENGTH)
    val params =
      Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
        .withSalt(salt)
        .withIterations(iterations)
        .withMemoryAsKB(memoryKb)
        .withParallelism(parallelism)
        .build()

    val version = params.version

    val generator = Argon2BytesGenerator()
    generator.init(params)

    val passwordBytes = password.toByteArray(StandardCharsets.UTF_8)
    val hash = ByteArray(hashLength)
    generator.generateBytes(passwordBytes, hash)

    val saltB64 = CryptoUtils.base64EncodeToString(salt)
    val hashB64 = CryptoUtils.base64EncodeToString(hash)

    // PHC-style: $argon2id$v=19$m=65536,t=3,p=4$<salt_b64>$<hash_b64>
    val encoded = buildString {
      append($$"$argon2id")
      append($$"$v=").append(version)
      append($$"$m=").append(memoryKb)
      append(",t=").append(iterations)
      append(",p=").append(parallelism)
      append("$").append(saltB64)
      append("$").append(hashB64)
    }

    return HashedPassword(PasswordHash(encoded), HashingAlgorithm.ARGON2)
  }

  override fun verify(password: String, passwordHash: PasswordHash): Boolean {
    val parsed = parsePhcString(passwordHash.value)

    val params =
      Argon2Parameters.Builder(parsed.type)
        .withVersion(parsed.version)
        .withMemoryAsKB(parsed.memoryKb)
        .withIterations(parsed.iterations)
        .withParallelism(parsed.parallelism)
        .withSalt(parsed.salt)
        .build()

    val generator = Argon2BytesGenerator()
    generator.init(params)

    val pwdBytes = password.toByteArray(Charsets.UTF_8)
    val testHash = ByteArray(parsed.hash.size)
    generator.generateBytes(pwdBytes, testHash)

    return MessageDigest.isEqual(parsed.hash, testHash)
  }

  /**
   * A hash that is not Argon2id version 19, or has less memory, fewer iterations, a lower
   * parallelism, a shorter hash or a shorter salt than this hasher writes. A stronger setting is
   * kept: lowering a setting in the config never rehashes stored passwords.
   */
  override fun needsRehash(passwordHash: PasswordHash): Boolean {
    val parsed = runCatching { parsePhcString(passwordHash.value) }.getOrNull() ?: return false
    return parsed.type != Argon2Parameters.ARGON2_id ||
      parsed.version < Argon2Parameters.ARGON2_VERSION_13 ||
      parsed.memoryKb < memoryKb ||
      parsed.iterations < iterations ||
      parsed.parallelism < parallelism ||
      parsed.hash.size < hashLength ||
      parsed.salt.size < SALT_LENGTH
  }

  @Suppress("ArrayInDataClass")
  data class ParsedArgon2(
    val type: Int,
    val version: Int,
    val memoryKb: Int,
    val iterations: Int,
    val parallelism: Int,
    val salt: ByteArray,
    val hash: ByteArray,
  )

  private fun parsePhcString(encoded: String): ParsedArgon2 {
    // Example: $argon2id$v=19$m=65536,t=3,p=4$<salt>$<hash>
    val parts = encoded.split("$")
    require(parts.size == 6) { "Invalid Argon2 format" }

    val type =
      when (parts[1]) {
        "argon2id" -> Argon2Parameters.ARGON2_id
        "argon2i" -> Argon2Parameters.ARGON2_i
        "argon2d" -> Argon2Parameters.ARGON2_d
        else -> error("Unsupported Argon2 type: ${parts[1]}")
      }

    val version = parts[2].removePrefix("v=").toInt()

    val paramMap =
      parts[3].split(",").associate {
        val kv = it.split("=")
        kv[0] to kv[1].toInt()
      }

    val memoryKb = paramMap["m"] ?: error("Missing m")
    val iterations = paramMap["t"] ?: error("Missing t")
    val parallelism = paramMap["p"] ?: error("Missing p")

    val salt = CryptoUtils.base64DecodeFromString(parts[4])
    val hash = CryptoUtils.base64DecodeFromString(parts[5])

    return ParsedArgon2(type, version, memoryKb, iterations, parallelism, salt, hash)
  }
}
