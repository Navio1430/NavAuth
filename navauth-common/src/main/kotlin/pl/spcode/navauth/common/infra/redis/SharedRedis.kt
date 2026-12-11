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

import java.time.Duration

/**
 * The optional Redis connection every proxy of a network shares. Keys are given without the
 * configured prefix. Implementations never throw and never block longer than the command timeout:
 * an unreachable Redis answers like an empty one, and writes that fail are dropped.
 */
interface SharedRedis : AutoCloseable {

  val enabled: Boolean

  /**
   * True while this proxy is subscribed to the invalidation channel, so every invalidation another
   * proxy publishes reaches it.
   */
  val subscribed: Boolean

  /** Connects in the background; NavAuth does not wait for it. */
  fun start()

  /**
   * The value of [key] and its remaining time to live; null when there is none or Redis cannot
   * answer within the command timeout. Blocking: never call it on a network thread or inside a
   * database transaction (it answers null there).
   */
  fun get(key: String): RedisValue?

  /** Stores [value] under [key] for [ttl]; does not wait. */
  fun set(key: String, value: String, ttl: Duration)

  /** Deletes [key]; does not wait. */
  fun delete(key: String)

  /** Deletes every key starting with [keyPrefix]; does not wait. */
  fun deleteByPrefix(keyPrefix: String)

  /**
   * Sends [message] to the invalidation channel of every proxy (this one included); does not wait.
   */
  fun publish(message: String)

  fun addListener(listener: Listener)

  fun stats(): RedisStats

  override fun close()

  interface Listener {
    /** A message on the invalidation channel; runs on a Redis thread, must not block. */
    fun onMessage(message: String)

    /** [subscribed] changed: invalidations may have been missed while it was false. */
    fun onSubscriptionChange(subscribed: Boolean)
  }
}

/** @property remainingTtl null when the key has no expiry */
data class RedisValue(val value: String, val remainingTtl: Duration?)

data class RedisStats(
  val enabled: Boolean,
  val connected: Boolean,
  val subscribed: Boolean,
  val circuitOpen: Boolean,
  val hits: Long,
  val misses: Long,
  val failures: Long,
  /** The configured address without user name and password. */
  val address: String,
)

/** Redis is not enabled. */
object DisabledRedis : SharedRedis {
  override val enabled = false
  override val subscribed = false

  override fun start() {}

  override fun get(key: String): RedisValue? = null

  override fun set(key: String, value: String, ttl: Duration) {}

  override fun delete(key: String) {}

  override fun deleteByPrefix(keyPrefix: String) {}

  override fun publish(message: String) {}

  override fun addListener(listener: SharedRedis.Listener) {}

  override fun stats() = RedisStats(false, false, false, false, 0, 0, 0, "")

  override fun close() {}
}
