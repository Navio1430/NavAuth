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

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.inject.Inject
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.cache.Invalidation
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.ProfileSource
import pl.spcode.navauth.common.infra.mojang.SharedProfileEntry
import pl.spcode.navauth.common.infra.mojang.SharedProfileTier

/**
 * Profile answers in Redis: key `<prefix>profile:v1:<name.lowercase()>`, a JSON value, expiring
 * with the TTL of its kind. A value that is not a valid entry for its key is a miss.
 */
class RedisProfileTier
@Inject
constructor(private val redis: SharedRedis, private val bus: CacheInvalidationBus) :
  SharedProfileTier {

  private val logger: Logger = LoggerFactory.getLogger(RedisProfileTier::class.java)
  private val malformedLogged = AtomicBoolean()

  override val enabled: Boolean
    get() = redis.enabled

  override fun get(key: String): SharedProfileEntry? {
    val stored = redis.get(KEY_PREFIX + key) ?: return null
    val value = decode(key, stored.value)
    if (value == null) {
      if (malformedLogged.compareAndSet(false, true)) {
        logger.debug("Ignored an invalid profile entry in Redis for {}", key)
      }
      return null
    }
    // no expiry: someone else wrote it; memory keeps it for its own TTL at most
    return SharedProfileEntry(value, stored.remainingTtl ?: ChronoMax)
  }

  override fun put(key: String, value: CachedProfile, ttl: Duration) {
    redis.set(KEY_PREFIX + key, encode(value), ttl)
  }

  override fun delete(key: String) {
    redis.delete(KEY_PREFIX + key)
  }

  override fun deleteAll(then: () -> Unit) {
    redis.deleteByPrefix(KEY_PREFIX, then)
  }

  override fun publishInvalidation(key: String?) {
    bus.publish(Invalidation.Profiles(key))
  }

  override fun onInvalidation(listener: (key: String?) -> Unit) {
    bus.onInvalidation { if (it is Invalidation.Profiles) listener(it.name) }
  }

  companion object {
    const val KEY_PREFIX = "profile:v1:"
    private val ChronoMax: Duration = Duration.ofDays(3650)
    private val NAME = Regex("^[A-Za-z0-9_]{1,16}$")

    fun encode(value: CachedProfile): String {
      val json = JsonObject()
      when (value) {
        is CachedProfile.Found -> {
          json.addProperty("s", "found")
          json.addProperty("id", value.profile.uuid.value.toString())
          json.addProperty("name", value.profile.name.value)
          json.addProperty("src", value.source.name)
        }
        CachedProfile.NotFound -> json.addProperty("s", "not_found")
      }
      json.addProperty("at", System.currentTimeMillis())
      return json.toString()
    }

    /** null unless [raw] is a valid entry for [key]. */
    fun decode(key: String, raw: String): CachedProfile? =
      try {
        val json = JsonParser.parseString(raw).asJsonObject
        when (json.get("s")?.asString) {
          "not_found" -> CachedProfile.NotFound
          "found" -> {
            val name = json.get("name").asString
            val source = ProfileSource.valueOf(json.get("src").asString)
            val id = json.get("id").asString
            val uuid = UUID.fromString(id)
            if (
              !NAME.matches(name) || name.lowercase() != key || uuid.toString() != id.lowercase()
            ) {
              null
            } else {
              CachedProfile.Found(MojangProfile(MojangId(uuid), Username(name)), source)
            }
          }
          else -> null
        }
      } catch (_: Exception) {
        null
      }
  }
}
