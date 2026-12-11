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

package unit.offlineencryption

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.security.KeyPair
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import pl.spcode.navauth.velocity.infra.offlineencryption.RotatingKeyPair
import unit.offlineencryption.fake.MutableClock

/** NavAuth's RSA key for offline encryption is replaced every hour. */
class RotatingKeyPairTests :
  FunSpec({
    test("the same key for an hour, then a new one, which again lasts an hour") {
      val clock = MutableClock()
      val keys = RotatingKeyPair.rsa(SecureRandom(), clock)
      val first = keys.current()

      clock.advance(RotatingKeyPair.LIFETIME.minusSeconds(1))
      keys.current() shouldBeSameInstanceAs first
      clock.advance(Duration.ofSeconds(1))
      val second = keys.current()
      second shouldNotBeSameInstanceAs first
      second.public shouldNotBe first.public
      clock.advance(RotatingKeyPair.LIFETIME.minusSeconds(1))
      keys.current() shouldBeSameInstanceAs second
    }

    test("1024-bit RSA keys: Velocity reads at most 128 bytes per encrypted field") {
      val key = RotatingKeyPair.rsa(SecureRandom()).current()

      (key.public as RSAPublicKey).modulus.bitLength() shouldBe 1024
      RotatingKeyPair.LIFETIME shouldBe Duration.ofHours(1)
    }

    test("the first key is made at once; a new one only when the old one expired") {
      var made = 0
      val clock = MutableClock()
      val keys =
        RotatingKeyPair(Duration.ofMinutes(5), clock) {
          made++
          KeyPair(null, null)
        }
      made shouldBe 1

      repeat(3) { keys.current() }
      made shouldBe 1
      clock.advance(Duration.ofMinutes(12))
      keys.current()
      made shouldBe 2
    }
  })
