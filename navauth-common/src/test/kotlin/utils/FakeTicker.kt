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

package utils

import com.google.common.base.Ticker
import java.time.Duration

/** A [Ticker] that moves only when a test calls [advance]. */
class FakeTicker : Ticker() {
  @Volatile private var nanos: Long = 0

  override fun read(): Long = nanos

  fun advance(duration: Duration) {
    nanos += duration.toNanos()
  }
}
