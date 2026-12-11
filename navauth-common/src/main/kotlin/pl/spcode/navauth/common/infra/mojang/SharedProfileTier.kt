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

import java.time.Duration

/**
 * The second tier of [ProfileCache], shared by every proxy of the network (Redis). Keys are
 * `name.lowercase()`. Implementations never throw: an unreachable store answers like an empty one,
 * and writes that fail are dropped.
 */
interface SharedProfileTier {

  val enabled: Boolean

  /**
   * The entry of [key] with its remaining time to live; null when there is none, the value is not a
   * valid entry, or the store cannot answer now. Blocking, bounded by the store's timeout.
   */
  fun get(key: String): SharedProfileEntry?

  /** Stores [value] under [key] for [ttl]; does not wait for the store. */
  fun put(key: String, value: CachedProfile, ttl: Duration)

  fun delete(key: String)

  /** Deletes every entry; [then] runs once they are deleted (or deleting failed). */
  fun deleteAll(then: () -> Unit = {})

  /** Tells the other proxies to drop their memory copy of [key]; null: of every key. */
  fun publishInvalidation(key: String?)

  /** [listener] runs when another proxy asks to drop the copy of a key (null: of every key). */
  fun onInvalidation(listener: (key: String?) -> Unit)

  companion object {
    /** No shared tier: Redis is not enabled. */
    val NONE: SharedProfileTier =
      object : SharedProfileTier {
        override val enabled = false

        override fun get(key: String): SharedProfileEntry? = null

        override fun put(key: String, value: CachedProfile, ttl: Duration) {}

        override fun delete(key: String) {}

        override fun deleteAll(then: () -> Unit) {
          then()
        }

        override fun publishInvalidation(key: String?) {}

        override fun onInvalidation(listener: (key: String?) -> Unit) {}
      }
  }
}

data class SharedProfileEntry(val value: CachedProfile, val remainingTtl: Duration)
