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

package pl.spcode.navauth.common.infra.mojang

import com.google.inject.Inject
import com.google.inject.Singleton
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi

/**
 * Which profile APIs to ask now. A rate-limited API (HTTP 429) is not asked until its `Retry-After`
 * (or [MojangAPIConfig.rateLimitCooldown], doubled per 429 in a row) has passed; an API that failed
 * otherwise is asked after the others for [MojangAPIConfig.failureCooldown]. Any answer (a profile
 * or "not found") clears its state. Thread-safe.
 */
@Singleton
class ProfileApiCooldowns(private val config: MojangAPIConfig, private val clock: Clock) {

  @Inject constructor(config: MojangAPIConfig) : this(config, Clock.systemUTC())

  private val logger: Logger = LoggerFactory.getLogger(ProfileApiCooldowns::class.java)

  /** [rateLimitStrikes]: 429s in a row without an answer in between (0 after a plain failure). */
  private data class Cooldown(val until: Instant, val rateLimitStrikes: Int)

  private val cooldowns = ConcurrentHashMap<MojangProfileApi, Cooldown>()

  /**
   * [ask]: the APIs to ask, in this order: those without a cooldown in [order], then those that
   * failed recently. [rateLimited]: the APIs skipped now, with the time left.
   */
  data class Plan(val ask: List<MojangProfileApi>, val rateLimited: Map<MojangProfileApi, Duration>)

  fun plan(order: List<MojangProfileApi>): Plan {
    val now = clock.instant()
    val ready = mutableListOf<MojangProfileApi>()
    val failedRecently = mutableListOf<MojangProfileApi>()
    val rateLimited = linkedMapOf<MojangProfileApi, Duration>()
    for (api in order.distinct()) {
      val cooldown = cooldowns[api]
      when {
        cooldown == null || !cooldown.until.isAfter(now) -> ready.add(api)
        cooldown.rateLimitStrikes > 0 -> rateLimited[api] = Duration.between(now, cooldown.until)
        else -> failedRecently.add(api)
      }
    }
    return Plan(ready + failedRecently, rateLimited)
  }

  /** [api] answered (a profile or "not found"). */
  fun onAnswer(api: MojangProfileApi) {
    cooldowns.remove(api)
  }

  /** [api] answered HTTP 429 with [retryAfter] as its `Retry-After` header, if any. */
  fun onRateLimited(api: MojangProfileApi, retryAfter: String?) {
    val now = clock.instant()
    var entered: Duration? = null
    cooldowns.compute(api) { _, current ->
      val active = current != null && current.until.isAfter(now)
      if (active && current.rateLimitStrikes > 0) {
        // a request sent before the first 429 arrived: the cooldown already runs, only a later
        // Retry-After extends it
        val until = parseRetryAfter(retryAfter, now)?.let { now.plus(it) }
        return@compute if (until != null && until.isAfter(current.until))
          current.copy(until = until)
        else current
      }
      val strikes = (current?.rateLimitStrikes ?: 0) + 1
      val wait = parseRetryAfter(retryAfter, now) ?: backoff(strikes)
      entered = wait
      Cooldown(now.plus(wait), strikes)
    }
    entered?.let {
      logger.warn(
        "{} rate limited NavAuth's profile lookups, not asking it for {} s",
        api,
        it.toSeconds(),
      )
    }
  }

  /** [api] failed with something other than a rate limit. */
  fun onFailure(api: MojangProfileApi, cause: Exception) {
    val wait = config.failureCooldown
    if (wait.isZero || wait.isNegative) {
      return
    }
    val now = clock.instant()
    var entered = false
    cooldowns.compute(api) { _, current ->
      when {
        current != null && current.until.isAfter(now) -> current
        else -> {
          entered = true
          Cooldown(now.plus(wait), 0)
        }
      }
    }
    if (entered) {
      logger.warn(
        "{} profile lookup failed ({}), asking it after the other APIs for {} s",
        api,
        cause.message,
        wait.toSeconds(),
      )
    }
  }

  private fun backoff(strikes: Int): Duration {
    val base = config.rateLimitCooldown.takeIf { !it.isNegative && !it.isZero } ?: MIN_WAIT
    val doubled = base.multipliedBy(1L shl (strikes - 1).coerceIn(0, 20))
    return if (doubled > MAX_BACKOFF) maxOf(base, MAX_BACKOFF) else doubled
  }

  companion object {
    /** Longest wait a Retry-After header can ask for. */
    val MAX_RETRY_AFTER: Duration = Duration.ofHours(1)

    /** Longest wait the doubling of [MojangAPIConfig.rateLimitCooldown] reaches. */
    val MAX_BACKOFF: Duration = Duration.ofMinutes(10)

    private val MIN_WAIT: Duration = Duration.ofSeconds(1)

    /**
     * `Retry-After` as seconds or an HTTP date, between 1 s and [MAX_RETRY_AFTER]; null when
     * missing or unreadable.
     */
    fun parseRetryAfter(value: String?, now: Instant): Duration? {
      val text = value?.trim()
      if (text.isNullOrEmpty()) {
        return null
      }
      val wait =
        text.toLongOrNull()?.let { if (it < 0) null else Duration.ofSeconds(it) }
          ?: try {
            Duration.between(
              now,
              ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(),
            )
          } catch (_: DateTimeParseException) {
            null
          }
          ?: return null
      return wait.coerceIn(MIN_WAIT, MAX_RETRY_AFTER)
    }
  }
}
