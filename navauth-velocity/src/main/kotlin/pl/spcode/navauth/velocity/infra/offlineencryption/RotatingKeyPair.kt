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

package pl.spcode.navauth.velocity.infra.offlineencryption

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * NavAuth's RSA key pair for offline encryption, replaced by a new one once it is [lifetime] old.
 * Every request carries its public key, so clients need nothing; an exchange keeps the key it
 * started with. A key that lives for the whole uptime would give anyone who can talk to the proxy
 * unlimited time to probe it with crafted answers (RSA with PKCS#1 v1.5 padding).
 *
 * The first key is created by the constructor. A new one is created when [current] finds the old
 * one expired, on the calling thread (an event thread, never a network thread); in memory only.
 */
class RotatingKeyPair(
  private val lifetime: Duration = LIFETIME,
  private val clock: Clock = Clock.systemUTC(),
  private val generate: () -> KeyPair,
) {

  private var key: KeyPair = generate()
  private var createdAt: Instant = clock.instant()

  /** The key for a new exchange. */
  @Synchronized
  fun current(): KeyPair {
    val now = clock.instant()
    if (Duration.between(createdAt, now) >= lifetime) {
      key = generate()
      createdAt = now
    }
    return key
  }

  companion object {
    /**
     * RSA key size, as Velocity's and the vanilla server's: Velocity reads at most 128 bytes per
     * encrypted field of the client's answer.
     */
    const val RSA_KEY_BITS = 1024

    /** How long one key is used for new exchanges. */
    val LIFETIME: Duration = Duration.ofHours(1)

    /** RSA-[RSA_KEY_BITS] keys from [random]. */
    fun rsa(random: SecureRandom, clock: Clock = Clock.systemUTC()): RotatingKeyPair =
      RotatingKeyPair(LIFETIME, clock) {
        KeyPairGenerator.getInstance("RSA")
          .apply { initialize(RSA_KEY_BITS, random) }
          .generateKeyPair()
      }
  }
}
