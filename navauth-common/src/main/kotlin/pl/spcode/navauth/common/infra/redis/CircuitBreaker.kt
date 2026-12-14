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

package pl.spcode.navauth.common.infra.redis

import com.google.common.base.Ticker
import java.time.Duration

/**
 * Stops asking Redis after [failureThreshold] failures in a row for [openFor]; then one trial
 * command decides whether it stays open. [onOpen] and [onClose] run once per change, so the log
 * gets one warning and one "back" line, not one per command.
 */
class CircuitBreaker(
  private val failureThreshold: Int = 3,
  private val openFor: Duration = Duration.ofSeconds(30),
  private val ticker: Ticker = Ticker.systemTicker(),
  private val onOpen: () -> Unit = {},
  private val onClose: () -> Unit = {},
) {
  private var failuresInRow = 0
  private var openedAtNanos: Long? = null
  private var trialRunning = false

  /** Whether a command may be sent now. While open, one trial is let through after [openFor]. */
  @Synchronized
  fun allowRequest(): Boolean {
    val openedAt = openedAtNanos ?: return true
    if (trialRunning) return false
    if (ticker.read() - openedAt < openFor.toNanos()) return false
    trialRunning = true
    return true
  }

  @get:Synchronized
  val isOpen: Boolean
    get() = openedAtNanos != null

  @Synchronized
  fun recordSuccess() {
    failuresInRow = 0
    trialRunning = false
    if (openedAtNanos != null) {
      openedAtNanos = null
      onClose()
    }
  }

  @Synchronized
  fun recordFailure() {
    failuresInRow++
    if (openedAtNanos != null) {
      // the trial failed: stay open for another period
      openedAtNanos = ticker.read()
      trialRunning = false
    } else if (failuresInRow >= failureThreshold) {
      openedAtNanos = ticker.read()
      onOpen()
    }
  }
}
