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

package unit.redis

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.time.Duration
import pl.spcode.navauth.common.infra.redis.CircuitBreaker
import utils.FakeTicker

class CircuitBreakerTest :
  FunSpec({
    lateinit var ticker: FakeTicker
    lateinit var breaker: CircuitBreaker
    var opened = 0
    var closed = 0

    beforeTest {
      ticker = FakeTicker()
      opened = 0
      closed = 0
      breaker = CircuitBreaker(3, Duration.ofSeconds(30), ticker, { opened++ }, { closed++ })
    }

    test("opens after three failures in a row, once") {
      repeat(2) { breaker.recordFailure() }
      breaker.allowRequest().shouldBeTrue()
      breaker.recordFailure()
      breaker.isOpen.shouldBeTrue()
      breaker.allowRequest().shouldBeFalse()
      breaker.recordFailure()
      opened shouldBe 1
    }

    test("a success between failures keeps it closed") {
      repeat(2) { breaker.recordFailure() }
      breaker.recordSuccess()
      repeat(2) { breaker.recordFailure() }
      breaker.isOpen.shouldBeFalse()
      closed shouldBe 0
    }

    test("after the open period one trial decides") {
      repeat(3) { breaker.recordFailure() }
      ticker.advance(Duration.ofSeconds(30))
      breaker.allowRequest().shouldBeTrue()
      // only one trial at a time
      breaker.allowRequest().shouldBeFalse()
      breaker.recordFailure()
      breaker.isOpen.shouldBeTrue()
      breaker.allowRequest().shouldBeFalse()
      opened shouldBe 1

      ticker.advance(Duration.ofSeconds(30))
      breaker.allowRequest().shouldBeTrue()
      breaker.recordSuccess()
      breaker.isOpen.shouldBeFalse()
      breaker.allowRequest().shouldBeTrue()
      closed shouldBe 1
    }
  })
