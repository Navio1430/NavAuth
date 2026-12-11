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

import com.google.common.base.Ticker
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.inject.Inject
import com.google.inject.Singleton
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.Username

/** Where a cached profile answer came from. Stored in Redis (`src`): the names are a format. */
enum class ProfileSource {
  PLAYERDB,
  MINETOOLS,
  MOJANG,

  /** Mojang's session server authenticated a connection with this name and UUID. */
  VERIFIED;

  companion object {
    fun of(api: MojangProfileApi): ProfileSource =
      when (api) {
        MojangProfileApi.PLAYERDB -> PLAYERDB
        MojangProfileApi.MINETOOLS -> MINETOOLS
        MojangProfileApi.MOJANG -> MOJANG
      }
  }
}

sealed interface CachedProfile {
  /**
   * @property shared read from the shared tier (Redis): any proxy, or anyone who can write to
   *   Redis, may have written it, whatever its [source] says
   */
  data class Found(
    val profile: MojangProfile,
    val source: ProfileSource,
    val shared: Boolean = false,
  ) : CachedProfile {
    /**
     * Whether this answer may rename an account or link one to a Mojang account: only an answer
     * this proxy got itself, from a profile API or from a login Mojang's session server verified
     * here. An answer read from Redis never is, whatever its [source].
     */
    val trustedForRename: Boolean
      get() = !shared
  }

  data object NotFound : CachedProfile
}

/**
 * Profile answers by name (key `name.lowercase()`), in two tiers: the proxy's memory, then the
 * optional [SharedProfileTier] (Redis) that every proxy of the network reads and writes. A found
 * answer lives `profileCacheTTL`, a "not found" answer `profileNotFoundCacheTTL` (default: the
 * same), in both tiers. An entry read from the shared tier fills the memory tier for its remaining
 * time there, never longer than the memory TTL.
 */
@Singleton
class ProfileCache(
  config: MojangAPIConfig,
  private val shared: SharedProfileTier = SharedProfileTier.NONE,
  private val ticker: Ticker = Ticker.systemTicker(),
) {

  @Inject
  constructor(
    config: MojangAPIConfig,
    shared: SharedProfileTier,
  ) : this(config, shared, Ticker.systemTicker())

  private class Entry(val value: CachedProfile, val expiresAtNanos: Long)

  private val foundTtl: Duration = config.profileCacheTTL.nonNegative()
  private val notFoundTtl: Duration =
    (config.profileNotFoundCacheTTL ?: config.profileCacheTTL).nonNegative()

  private val memory: Cache<String, Entry> =
    CacheBuilder.newBuilder()
      .ticker(ticker)
      .expireAfterWrite(maxOf(foundTtl, notFoundTtl))
      .maximumSize(config.profileCacheMaxSize.coerceAtLeast(0))
      .build()

  private val memoryHits = AtomicLong()
  private val sharedHits = AtomicLong()
  private val misses = AtomicLong()

  /**
   * Counts invalidations: a shared-tier answer read before one is not put into memory after it, so
   * a late Redis reply never brings back a dropped entry.
   */
  private val lock = Any()
  @Volatile private var generation = 0L

  init {
    // another proxy changed or cleared a shared entry: drop the copy in memory
    shared.onInvalidation { key -> dropFromMemory(key) }
  }

  private fun dropFromMemory(key: String?) {
    synchronized(lock) {
      generation++
      if (key == null) memory.invalidateAll() else memory.invalidate(key)
    }
  }

  /**
   * The cached answer for [username], or null. Blocking when the shared tier is asked (bounded by
   * its timeout): never call it on a network thread.
   *
   * @param sharedAnswers false: only this proxy's own answers (see
   *   [CachedProfile.Found.trustedForRename]); anything read from Redis is skipped
   */
  fun get(username: Username, sharedAnswers: Boolean = true): CachedProfile? {
    val key = key(username)
    val entry = memory.getIfPresent(key)
    if (entry != null) {
      if (ticker.read() - entry.expiresAtNanos >= 0) {
        memory.invalidate(key)
      } else if (sharedAnswers || entry.value.isTrusted()) {
        memoryHits.incrementAndGet()
        return entry.value
      }
    }

    val ticket = generation
    val sharedEntry = shared.get(key)
    if (sharedEntry != null) {
      // any proxy may have written it: marked, so that it renames nothing unless verified
      val value =
        when (val read = sharedEntry.value) {
          is CachedProfile.Found -> read.copy(shared = true)
          CachedProfile.NotFound -> read
        }
      if (sharedAnswers || value.isTrusted()) {
        val ttl = minOf(sharedEntry.remainingTtl, ttlOf(value))
        if (!ttl.isZero && !ttl.isNegative) {
          synchronized(lock) {
            if (generation == ticket) memory.put(key, Entry(value, ticker.read() + ttl.toNanos()))
          }
        }
        sharedHits.incrementAndGet()
        return value
      }
    }

    misses.incrementAndGet()
    return null
  }

  /** Stores an API's answer that [username] is [profile] in both tiers. */
  fun putFound(username: Username, profile: MojangProfile, source: ProfileSource) {
    put(key(username), CachedProfile.Found(profile, source))
  }

  /** Stores the APIs' answer that no premium account is named [username] in both tiers. */
  fun putNotFound(username: Username) {
    put(key(username), CachedProfile.NotFound)
  }

  /**
   * Stores what Mojang's session server confirmed during a login: [profile] is the account with
   * that name. Other proxies drop their memory copy of the name when this one held another answer
   * for it, so they read the confirmed one.
   */
  fun putVerified(profile: MojangProfile) {
    val key = key(profile.name)
    val before = memory.getIfPresent(key)?.value
    val verified = CachedProfile.Found(profile, ProfileSource.VERIFIED)
    put(key, verified)
    if (before !is CachedProfile.Found || before.profile != profile) {
      shared.publishInvalidation(key)
    }
  }

  /** Drops the answer for [username] in both tiers and on every proxy. */
  fun invalidate(username: Username) {
    val key = key(username)
    dropFromMemory(key)
    // sent in this order on one connection: the key is gone before the others hear of it
    shared.delete(key)
    shared.publishInvalidation(key)
  }

  /** Drops every answer in both tiers and on every proxy. */
  fun invalidateAll() {
    dropFromMemory(null)
    // the others drop their memory copies only once Redis holds no old answer to refill them
    shared.deleteAll { shared.publishInvalidation(null) }
  }

  fun stats(): ProfileCacheStats =
    ProfileCacheStats(
      memoryEntries = memory.size(),
      memoryHits = memoryHits.get(),
      sharedHits = sharedHits.get(),
      misses = misses.get(),
      sharedTierEnabled = shared.enabled,
    )

  private fun put(key: String, value: CachedProfile) {
    val ttl = ttlOf(value)
    if (ttl.isZero) return
    memory.put(key, Entry(value, ticker.read() + ttl.toNanos()))
    shared.put(key, value, ttl)
  }

  private fun ttlOf(value: CachedProfile): Duration =
    when (value) {
      is CachedProfile.Found -> foundTtl
      CachedProfile.NotFound -> notFoundTtl
    }

  private fun CachedProfile.isTrusted(): Boolean =
    this is CachedProfile.Found && this.trustedForRename

  private fun key(username: Username): String = username.value.lowercase()

  private fun Duration.nonNegative(): Duration = if (isNegative) Duration.ZERO else this
}

/** Counters of [ProfileCache] since the start, for `/navauth cache stats`. */
data class ProfileCacheStats(
  val memoryEntries: Long,
  val memoryHits: Long,
  val sharedHits: Long,
  val misses: Long,
  val sharedTierEnabled: Boolean,
)
