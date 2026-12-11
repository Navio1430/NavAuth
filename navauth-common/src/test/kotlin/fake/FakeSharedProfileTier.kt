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

package fake

import java.time.Duration
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.SharedProfileEntry
import pl.spcode.navauth.common.infra.mojang.SharedProfileTier

/**
 * An in-memory shared tier: what Redis holds for the whole network. [remainingTtl] answers every
 * read with the given remaining time; [failing] makes it answer like an unreachable Redis.
 */
class FakeSharedProfileTier : SharedProfileTier {

  override val enabled = true

  val entries = mutableMapOf<String, CachedProfile>()
  val ttls = mutableMapOf<String, Duration>()
  val published = mutableListOf<String?>()
  var remainingTtl: Duration? = null
  var failing = false
  /** Runs at the start of every read, as something landing while Redis answers. */
  var beforeGet: () -> Unit = {}
  /** Runs at every published invalidation. */
  var onPublish: () -> Unit = {}
  private val listeners = mutableListOf<(String?) -> Unit>()

  override fun get(key: String): SharedProfileEntry? {
    if (failing) return null
    beforeGet()
    val value = entries[key] ?: return null
    return SharedProfileEntry(value, remainingTtl ?: ttls.getValue(key))
  }

  override fun put(key: String, value: CachedProfile, ttl: Duration) {
    if (failing) return
    entries[key] = value
    ttls[key] = ttl
  }

  override fun delete(key: String) {
    entries.remove(key)
  }

  override fun deleteAll(then: () -> Unit) {
    entries.clear()
    then()
  }

  override fun publishInvalidation(key: String?) {
    onPublish()
    published += key
  }

  override fun onInvalidation(listener: (key: String?) -> Unit) {
    listeners += listener
  }

  /** Another proxy asked to drop [key] (null: every key). */
  fun receiveInvalidation(key: String?) {
    listeners.forEach { it(key) }
  }
}
