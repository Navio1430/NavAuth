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

package pl.spcode.navauth.common.infra.cache

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.inject.Inject
import com.google.inject.Singleton
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.infra.redis.SharedRedis

/** What another proxy asks this one to drop from its memory caches. */
sealed interface Invalidation {
  /** The profile answer of [name] (`name.lowercase()`); null: every profile answer. */
  data class Profiles(val name: String?) : Invalidation

  /**
   * The cached account [uuid] and the lookup [keys] it had or has; null [uuid]: every cached
   * account.
   */
  data class Users(val uuid: UUID?, val keys: List<String> = emptyList()) : Invalidation

  /**
   * The cached account found under [name] (`name.lowercase()`), whichever it is, and the name
   * itself: for a name the database no longer has.
   */
  data class UserName(val name: String) : Invalidation
}

/**
 * Tells the other proxies of the network which cache entries to drop, over the Redis channel
 * `<prefix>invalidate:v1`. Messages carry only keys and UUIDs, never account data, and a proxy
 * ignores its own. Without Redis nothing is sent and [coherent] is false.
 */
@Singleton
class CacheInvalidationBus @Inject constructor(private val redis: SharedRedis) {

  private val logger: Logger = LoggerFactory.getLogger(CacheInvalidationBus::class.java)
  private val gson = Gson()
  private val instanceId: String = UUID.randomUUID().toString()
  private val listeners = CopyOnWriteArrayList<(Invalidation) -> Unit>()
  private val coherenceListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

  /** [coherent] as listeners were last told. */
  private var coherenceNotified = redis.enabled && redis.subscribed && redis.publishing

  init {
    redis.addListener(
      object : SharedRedis.Listener {
        override fun onMessage(message: String) {
          val invalidation = decode(message) ?: return
          listeners.forEach { it(invalidation) }
        }

        override fun onSubscriptionChange(subscribed: Boolean) {
          refreshCoherence()
        }

        override fun onPublishingChange(publishing: Boolean) {
          refreshCoherence()
        }

        override fun onPublishRecovered() {
          // the lost messages are unknown: every proxy drops everything
          publish(Invalidation.Users(null))
          publish(Invalidation.Profiles(null))
        }
      }
    )
  }

  /**
   * True while every invalidation another proxy publishes reaches this proxy and this proxy's own
   * reach the others. While false, other proxies may hold copies this proxy changed, and this proxy
   * copies other proxies changed.
   */
  val coherent: Boolean
    get() = redis.enabled && redis.subscribed && redis.publishing

  private fun refreshCoherence() {
    val now = coherent
    synchronized(this) {
      if (coherenceNotified == now) return
      coherenceNotified = now
    }
    coherenceListeners.forEach { it(now) }
  }

  fun publish(invalidation: Invalidation) {
    if (!redis.enabled) return
    redis.publish(encode(invalidation))
  }

  /** [listener] runs on a Redis thread for each invalidation of another proxy; must not block. */
  fun onInvalidation(listener: (Invalidation) -> Unit) {
    listeners += listener
  }

  /** [listener] runs when [coherent] changes. */
  fun onCoherenceChange(listener: (Boolean) -> Unit) {
    coherenceListeners += listener
  }

  internal fun encode(invalidation: Invalidation): String {
    val json = JsonObject()
    json.addProperty("v", 1)
    json.addProperty("proxy", instanceId)
    when (invalidation) {
      is Invalidation.Profiles ->
        if (invalidation.name == null) {
          json.addProperty("kind", "profiles")
        } else {
          json.addProperty("kind", "profile")
          json.addProperty("name", invalidation.name)
        }
      is Invalidation.UserName -> {
        json.addProperty("kind", "user_name")
        json.addProperty("name", invalidation.name)
      }
      is Invalidation.Users ->
        if (invalidation.uuid == null) {
          json.addProperty("kind", "users")
        } else {
          json.addProperty("kind", "user")
          json.addProperty("uuid", invalidation.uuid.toString())
          json.add("keys", gson.toJsonTree(invalidation.keys))
        }
    }
    return gson.toJson(json)
  }

  /** null for this proxy's own messages, other versions and anything malformed. */
  internal fun decode(message: String): Invalidation? =
    try {
      val json = JsonParser.parseString(message).asJsonObject
      if (json.get("v")?.asInt != 1 || json.get("proxy")?.asString == instanceId) {
        null
      } else {
        when (json.get("kind")?.asString) {
          "profile" -> Invalidation.Profiles(json.get("name").asString.lowercase())
          "profiles" -> Invalidation.Profiles(null)
          "user" ->
            Invalidation.Users(
              UUID.fromString(json.get("uuid").asString),
              json.getAsJsonArray("keys")?.map { it.asString } ?: emptyList(),
            )
          "users" -> Invalidation.Users(null)
          "user_name" -> Invalidation.UserName(json.get("name").asString.lowercase())
          else -> null
        }
      }
    } catch (e: Exception) {
      logger.debug("Ignored a malformed cache invalidation message: {}", e.message)
      null
    }
}
