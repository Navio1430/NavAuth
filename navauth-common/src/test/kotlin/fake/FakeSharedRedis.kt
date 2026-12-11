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
import java.util.concurrent.CopyOnWriteArrayList
import pl.spcode.navauth.common.infra.redis.RedisStats
import pl.spcode.navauth.common.infra.redis.RedisValue
import pl.spcode.navauth.common.infra.redis.SharedRedis

/**
 * In-memory Redis pub/sub: every [FakeSharedRedis] of one network receives what another one
 * publishes while both are subscribed. No keys: the profile tier has its own fake.
 */
class FakeRedisNetwork {
  internal val members = CopyOnWriteArrayList<FakeSharedRedis>()

  fun proxy(): FakeSharedRedis = FakeSharedRedis(this).also { members += it }
}

class FakeSharedRedis internal constructor(private val network: FakeRedisNetwork) : SharedRedis {
  private val listeners = CopyOnWriteArrayList<SharedRedis.Listener>()
  /** Messages Redis took from this proxy. */
  val published = CopyOnWriteArrayList<String>()

  @Volatile
  override var subscribed: Boolean = true
    private set

  /** Whether Redis takes this proxy's messages (false: its circuit is open, or it is cut off). */
  @Volatile private var reachable = true
  @Volatile private var lost = false

  override val publishing: Boolean
    get() = reachable && !lost

  override val enabled = true

  /** Loses or regains the subscription, as a Redis outage or reconnect does. */
  fun setSubscribed(value: Boolean) {
    if (subscribed == value) return
    subscribed = value
    listeners.forEach { it.onSubscriptionChange(value) }
  }

  /**
   * Cuts this proxy's commands off from Redis (a paused circuit) or lets them through again, while
   * its subscription stays; once reachable, lost messages are recovered as the health check does.
   */
  fun setReachable(value: Boolean) {
    reachable = value
    listeners.forEach { it.onPublishingChange(publishing) }
    if (value && lost) {
      lost = false
      listeners.forEach { it.onPublishRecovered() }
      listeners.forEach { it.onPublishingChange(publishing) }
    }
  }

  override fun start() {}

  override fun get(key: String): RedisValue? = null

  override fun set(key: String, value: String, ttl: Duration) {}

  override fun delete(key: String) {}

  override fun deleteByPrefix(keyPrefix: String, then: () -> Unit) {
    then()
  }

  override fun publish(message: String) {
    if (!reachable) {
      if (!lost) {
        lost = true
        listeners.forEach { it.onPublishingChange(false) }
      }
      return
    }
    published += message
    if (!subscribed) return
    network.members
      .filter { it.subscribed }
      .forEach { member ->
        member.listeners.forEach { it.onMessage(message) }
      }
  }

  override fun addListener(listener: SharedRedis.Listener) {
    listeners += listener
  }

  override fun stats() = RedisStats(true, reachable, subscribed, publishing, false, 0, 0, 0, "fake")

  override fun close() {}
}
