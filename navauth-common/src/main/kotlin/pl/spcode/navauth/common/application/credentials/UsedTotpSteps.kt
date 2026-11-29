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

import com.google.common.base.Ticker
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import java.time.Duration
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.TOTP2FA

/**
 * The last 2FA time step accepted per account, so that each code is accepted once. An entry is
 * dropped [RETENTION] after it was last written: by then no code of that step or an earlier one is
 * inside the accepted window any more, so forgetting it cannot let a code in twice.
 *
 * @param ticker time source of the expiry; the system ticker unless a test replaces it
 */
class UsedTotpSteps(ticker: Ticker = Ticker.systemTicker()) {

  companion object {
    /**
     * An accepted step is at most `window` steps ahead of the clock when it is stored, and its
     * codes stop matching `window` steps after it has passed: `2 * window + 1` steps in all (90 s).
     */
    val RETENTION: Duration =
      Duration.ofSeconds(TOTP2FA.TIME_STEP_SECONDS * (2 * TOTP2FA.DEFAULT_WINDOW + 1))
  }

  private val lastSteps: Cache<UserUuid, Long> =
    CacheBuilder.newBuilder().ticker(ticker).expireAfterWrite(RETENTION).build()

  /** The last step accepted for [account] within [RETENTION], else null. */
  fun lastStep(account: UserUuid): Long? = lastSteps.getIfPresent(account)

  /**
   * Records [step] as used for [account]. False when that step or a later one was used before; the
   * code must then be refused.
   */
  fun use(account: UserUuid, step: Long): Boolean {
    var accepted = false
    lastSteps.asMap().compute(account) { _, lastStep ->
      if (lastStep == null || step > lastStep) {
        accepted = true
        step
      } else {
        lastStep
      }
    }
    return accepted
  }
}
