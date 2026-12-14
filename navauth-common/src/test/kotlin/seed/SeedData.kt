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

package seed

import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.random.Random
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.infra.crypto.hasher.Argon2CredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.LibreLoginSHACredentialsHasher
import pl.spcode.navauth.common.infra.crypto.hasher.SHACredentialsHasher

/**
 * One account as the seeder writes it. Cracked accounts use the offline UUID Velocity gives the
 * name, premium accounts their Mojang UUID, as NavAuth itself stores them. [password] is the plain
 * password behind [passwordHash] (null: no password), so a test or a bot can log in with it.
 */
data class SeedAccount(
  val uuid: UUID,
  val mojangUuid: UUID?,
  val username: String,
  val password: String?,
  val algo: HashingAlgorithm?,
  val passwordHash: String?,
  val twoFactorSecret: String?,
) {
  val premium: Boolean
    get() = mojangUuid != null

  /** `credentials_required`: cracked accounts, and premium accounts that kept a password. */
  val credentialsRequired: Boolean
    get() = !premium

  val hasCredentials: Boolean
    get() = passwordHash != null || twoFactorSecret != null
}

/** What [SeedData.generate] makes, in shares of the accounts (the rest is cracked BCRYPT). */
data class SeedMix(
  val premium: Double = 0.25,
  /** Of the premium accounts: those that still hold a password (as 0.4.0 left some). */
  val premiumWithPassword: Double = 0.1,
  val argon2: Double = 0.1,
  /** Imported hashes NavAuth only verifies: SHA512 (PBKDF2) and LibreLogin's SHA-512. */
  val imported: Double = 0.05,
  /** Of the cracked accounts with a password: those with 2FA. */
  val twoFactor: Double = 0.1,
)

/**
 * Fake but realistic accounts for tests and playtests: valid, unique Minecraft names, the UUIDs
 * NavAuth derives, and real hashes of known passwords in every format NavAuth stores. The same
 * [seed] always gives the same accounts, so a failure can be repeated. No real player's name or
 * UUID: premium lookups go to a fake Mojang (`FakeProfileService` in tests).
 */
object SeedData {

  /** The UUID Velocity gives a cracked (offline-mode) player called [name]. */
  fun offlineUuid(name: String): UUID =
    UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(StandardCharsets.UTF_8))

  /** The password of the account at [index]: easy to type for a bot, different per account. */
  fun passwordOf(index: Int): String = "seed-pass-${index % PASSWORDS}"

  /** Hashing costs time, so the passwords repeat: one hash per password and algorithm. */
  private const val PASSWORDS = 16

  private val hashes = HashMap<Pair<HashingAlgorithm, String>, String>()

  /** A real hash of [password] made by NavAuth's own hasher for [algo] (cached). */
  @Synchronized
  fun hashOf(algo: HashingAlgorithm, password: String): String =
    hashes.getOrPut(algo to password) {
      when (algo) {
          HashingAlgorithm.BCRYPT -> BCryptCredentialsHasher().hash(password)
          HashingAlgorithm.ARGON2 ->
            // small costs: the format is the point, not the strength
            Argon2CredentialsHasher(
                hashLength = 16,
                memoryKb = 1024,
                iterations = 1,
                parallelism = 1,
              )
              .hash(password)
          HashingAlgorithm.SHA512 -> SHACredentialsHasher().hash(password)
          HashingAlgorithm.LIBRELOGIN_SHA512 -> LibreLoginSHACredentialsHasher().hash(password)
          else -> error("The seeder does not write $algo hashes")
        }
        .also { check(it.algo == algo) { "$algo hasher wrote ${it.algo}" } }
        .passwordHash
        .value
    }

  /** [count] accounts from [seed]; names are unique ignoring case. */
  fun generate(count: Int, seed: Long = 1430L, mix: SeedMix = SeedMix()): List<SeedAccount> {
    val random = Random(seed)
    val names = HashSet<String>()
    return List(count) { index ->
      val name = generateSequence { randomName(random) }.first { names.add(it.lowercase()) }
      val roll = random.nextDouble()
      when {
        roll < mix.premium -> {
          val mojang = UUID(random.nextLong(), random.nextLong()).withVersion4()
          val keepsPassword = random.nextDouble() < mix.premiumWithPassword
          val password = if (keepsPassword) passwordOf(index) else null
          SeedAccount(
            uuid = mojang,
            mojangUuid = mojang,
            username = name,
            password = password,
            algo = password?.let { HashingAlgorithm.BCRYPT },
            passwordHash = password?.let { hashOf(HashingAlgorithm.BCRYPT, it) },
            twoFactorSecret = null,
          )
        }
        else -> {
          val algoRoll = random.nextDouble()
          val algo =
            when {
              algoRoll < mix.imported / 2 -> HashingAlgorithm.SHA512
              algoRoll < mix.imported -> HashingAlgorithm.LIBRELOGIN_SHA512
              algoRoll < mix.imported + mix.argon2 -> HashingAlgorithm.ARGON2
              else -> HashingAlgorithm.BCRYPT
            }
          val password = passwordOf(index)
          SeedAccount(
            uuid = offlineUuid(name),
            mojangUuid = null,
            username = name,
            password = password,
            algo = algo,
            passwordHash = hashOf(algo, password),
            twoFactorSecret = if (random.nextDouble() < mix.twoFactor) totpSecret(random) else null,
          )
        }
      }
    }
  }

  private val SYLLABLES =
    listOf("ka", "ri", "mo", "zen", "ta", "lu", "vex", "no", "dra", "pi", "sol", "quo", "fen", "ix")

  /** A valid Minecraft name (3–16 of `[A-Za-z0-9_]`) in the shapes players pick. */
  private fun randomName(random: Random): String {
    val base = buildString {
      repeat(random.nextInt(2, 4)) { append(SYLLABLES[random.nextInt(SYLLABLES.size)]) }
    }
    val styled =
      when (random.nextInt(5)) {
        0 -> base.replaceFirstChar { it.uppercase() }
        1 -> base.replaceFirstChar { it.uppercase() } + random.nextInt(1, 999)
        2 -> base + "_" + random.nextInt(10, 99)
        3 -> base.uppercase().take(12)
        else -> "x" + base.replaceFirstChar { it.uppercase() } + "x"
      }
    return styled.take(16).padEnd(3, '_')
  }

  private fun totpSecret(random: Random): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    return String(CharArray(32) { alphabet[random.nextInt(alphabet.length)] })
  }

  private fun UUID.withVersion4(): UUID =
    UUID(
      (mostSignificantBits and 0xFFFF_FFFF_FFFF_0FFFuL.toLong()) or 0x4000L,
      (leastSignificantBits and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE,
    )
}
