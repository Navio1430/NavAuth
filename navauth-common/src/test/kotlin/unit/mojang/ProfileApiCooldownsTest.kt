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

package unit.mojang

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi.MINETOOLS
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi.MOJANG
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi.PLAYERDB
import pl.spcode.navauth.common.infra.mojang.ProfileApiCooldowns

/** A clock the test moves by hand. */
class TestClock(var now: Instant = Instant.parse("2026-01-01T12:00:00Z")) : Clock() {
  override fun getZone() = ZoneOffset.UTC

  override fun withZone(zone: java.time.ZoneId?) = this

  override fun instant() = now

  fun advance(duration: Duration) {
    now = now.plus(duration)
  }
}

class ProfileApiCooldownsTest :
  FunSpec({
    lateinit var config: MojangAPIConfig
    lateinit var clock: TestClock
    lateinit var cooldowns: ProfileApiCooldowns
    val order = listOf(PLAYERDB, MINETOOLS, MOJANG)

    beforeTest {
      config = MojangAPIConfig()
      clock = TestClock()
      cooldowns = ProfileApiCooldowns(config, clock)
    }

    test("every API is asked in the configured order without cooldowns") {
      val plan = cooldowns.plan(order)

      plan.ask shouldBe order
      plan.rateLimited.shouldBeEmpty()
    }

    test("a rate-limited API is not asked until its Retry-After has passed") {
      cooldowns.onRateLimited(PLAYERDB, "30")

      cooldowns.plan(order).ask shouldBe listOf(MINETOOLS, MOJANG)
      cooldowns.plan(order).rateLimited shouldBe mapOf(PLAYERDB to Duration.ofSeconds(30))
      clock.advance(Duration.ofSeconds(29))
      cooldowns.plan(order).ask shouldBe listOf(MINETOOLS, MOJANG)
      clock.advance(Duration.ofSeconds(1))
      cooldowns.plan(order).ask shouldBe order
    }

    test("a 429 without Retry-After waits rateLimitCooldown, doubled per 429 in a row") {
      config.rateLimitCooldown = Duration.ofSeconds(60)

      cooldowns.onRateLimited(MOJANG, null)
      cooldowns.plan(order).rateLimited[MOJANG] shouldBe Duration.ofSeconds(60)
      clock.advance(Duration.ofSeconds(60))
      cooldowns.onRateLimited(MOJANG, null)
      cooldowns.plan(order).rateLimited[MOJANG] shouldBe Duration.ofSeconds(120)
      clock.advance(Duration.ofSeconds(120))
      cooldowns.onRateLimited(MOJANG, null)
      cooldowns.plan(order).rateLimited[MOJANG] shouldBe Duration.ofSeconds(240)
    }

    test("the doubling stops at 10 minutes") {
      config.rateLimitCooldown = Duration.ofMinutes(4)

      repeat(5) {
        cooldowns.onRateLimited(MOJANG, null)
        clock.advance(cooldowns.plan(order).rateLimited.getValue(MOJANG))
      }
      cooldowns.onRateLimited(MOJANG, null)

      cooldowns.plan(order).rateLimited[MOJANG] shouldBe ProfileApiCooldowns.MAX_BACKOFF
    }

    test("an answer ends the doubling") {
      cooldowns.onRateLimited(MOJANG, null)
      clock.advance(Duration.ofSeconds(60))
      cooldowns.onAnswer(MOJANG)
      cooldowns.onRateLimited(MOJANG, null)

      cooldowns.plan(order).rateLimited[MOJANG] shouldBe Duration.ofSeconds(60)
    }

    test("429s of requests sent before the first one arrived do not double the wait") {
      cooldowns.onRateLimited(MOJANG, null)
      cooldowns.onRateLimited(MOJANG, null)
      cooldowns.onRateLimited(MOJANG, null)

      cooldowns.plan(order).rateLimited[MOJANG] shouldBe Duration.ofSeconds(60)
    }

    test("a later Retry-After extends a running rate limit") {
      cooldowns.onRateLimited(PLAYERDB, "10")
      cooldowns.onRateLimited(PLAYERDB, "50")

      cooldowns.plan(order).rateLimited[PLAYERDB] shouldBe Duration.ofSeconds(50)
    }

    test("a failed API is asked after the others for failureCooldown") {
      config.failureCooldown = Duration.ofSeconds(30)

      cooldowns.onFailure(PLAYERDB, RuntimeException("timeout"))

      cooldowns.plan(order).ask shouldBe listOf(MINETOOLS, MOJANG, PLAYERDB)
      cooldowns.plan(order).rateLimited.shouldBeEmpty()
      clock.advance(Duration.ofSeconds(30))
      cooldowns.plan(order).ask shouldBe order
    }

    test("failureCooldown 0s keeps a failed API in its place") {
      config.failureCooldown = Duration.ZERO

      cooldowns.onFailure(PLAYERDB, RuntimeException("timeout"))

      cooldowns.plan(order).ask shouldBe order
    }

    test("a failure does not shorten a running rate limit") {
      cooldowns.onRateLimited(PLAYERDB, "120")
      cooldowns.onFailure(PLAYERDB, RuntimeException("timeout"))

      cooldowns.plan(order).rateLimited[PLAYERDB] shouldBe Duration.ofSeconds(120)
    }

    test("an answer ends a failure cooldown") {
      cooldowns.onFailure(PLAYERDB, RuntimeException("timeout"))
      cooldowns.onAnswer(PLAYERDB)

      cooldowns.plan(order).ask shouldBe order
    }

    context("Retry-After") {
      val now = Instant.parse("2026-01-01T12:00:00Z")

      test("seconds") {
        ProfileApiCooldowns.parseRetryAfter("120", now) shouldBe Duration.ofSeconds(120)
      }

      test("an HTTP date") {
        ProfileApiCooldowns.parseRetryAfter("Thu, 01 Jan 2026 12:01:30 GMT", now) shouldBe
          Duration.ofSeconds(90)
      }

      test("at least 1 second, at most 1 hour") {
        ProfileApiCooldowns.parseRetryAfter("0", now) shouldBe Duration.ofSeconds(1)
        ProfileApiCooldowns.parseRetryAfter("Thu, 01 Jan 2026 11:00:00 GMT", now) shouldBe
          Duration.ofSeconds(1)
        ProfileApiCooldowns.parseRetryAfter("86400", now) shouldBe Duration.ofHours(1)
      }

      test("missing or unreadable is null") {
        ProfileApiCooldowns.parseRetryAfter(null, now) shouldBe null
        ProfileApiCooldowns.parseRetryAfter(" ", now) shouldBe null
        ProfileApiCooldowns.parseRetryAfter("soon", now) shouldBe null
        ProfileApiCooldowns.parseRetryAfter("-5", now) shouldBe null
      }
    }
  })
