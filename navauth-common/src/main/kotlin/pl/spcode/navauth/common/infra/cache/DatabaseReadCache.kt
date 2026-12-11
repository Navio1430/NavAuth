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

import com.google.common.base.Ticker
import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import com.google.inject.Inject
import com.google.inject.Singleton
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.domain.credentials.CredentialsSummary
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid

/**
 * Accounts and credentials read from the database, kept in the proxy's memory for the reads that
 * may use them
 * ([pl.spcode.navauth.common.domain.user.UserRepository.findByUsernameIgnoreCaseCached] and the
 * like). Keys: `uuid:<uuid>` holds the row, `name:<name.lowercase()>` points to the uuid the
 * database lookup returned (with duplicate rows, the same one), `credentials:<uuid>` holds the
 * credentials. A pointer is used only while its row is cached and still has that name, so a renamed
 * or dropped row never answers under an old name.
 *
 * Entries live [DatabaseCacheConfig.ttl] while every invalidation of other proxies reaches this one
 * (Redis subscribed), else [DatabaseCacheConfig.ttlWithoutRedis]; every change of that state drops
 * everything. A fill takes a [ticket] before its database read and is dropped when an invalidation
 * came in between, so an old row read before a commit never outlives the invalidation of it.
 */
@Singleton
class DatabaseReadCache(
  config: DatabaseCacheConfig,
  private val bus: CacheInvalidationBus,
  private val ticker: Ticker,
) {

  @Inject
  constructor(
    config: DatabaseCacheConfig,
    bus: CacheInvalidationBus,
  ) : this(config, bus, Ticker.systemTicker())

  private val ttl = config.ttl.nonNegative()
  private val ttlWithoutRedis = config.ttlWithoutRedis.nonNegative()
  private val negativeTtl = config.negativeTtl.nonNegative()

  val enabled: Boolean =
    config.enabled && config.maxSize > 0 && !(ttl.isZero && ttlWithoutRedis.isZero)

  private sealed interface Entry {
    val expiresAtNanos: Long
  }

  /** null [user]: no row with this uuid. */
  private class Row(val user: User?, override val expiresAtNanos: Long) : Entry

  /** null [uuid]: no account with this name. */
  private class Pointer(val uuid: UserUuid?, override val expiresAtNanos: Long) : Entry

  /** Only the summary: no password hash or 2FA secret stays in memory. */
  private class Credentials(val summary: CredentialsSummary?, override val expiresAtNanos: Long) :
    Entry

  /** A cache hit; [value] may be null (no row). */
  class Hit<T>(val value: T)

  private val entries: Cache<String, Entry> =
    CacheBuilder.newBuilder()
      .ticker(ticker)
      .expireAfterWrite(
        maxOf(ttl, ttlWithoutRedis).toNanos().coerceAtLeast(1),
        TimeUnit.NANOSECONDS,
      )
      // a row, its name pointer and its credentials per account
      .maximumSize(if (enabled) saturatingTimes(config.maxSize, ENTRIES_PER_ACCOUNT) else 0)
      .build()

  private val lock = Any()
  @Volatile private var generation = 0L
  private val hits = AtomicLong()
  private val misses = AtomicLong()

  init {
    bus.onInvalidation { invalidation ->
      when (invalidation) {
        is Invalidation.Users -> {
          val uuid = invalidation.uuid
          if (uuid == null) invalidateAll() else invalidateUser(UserUuid(uuid), invalidation.keys)
        }
        is Invalidation.UserName -> invalidateName(invalidation.name)
        is Invalidation.Profiles -> {}
      }
    }
    // invalidations may have been missed, and the TTL changes
    bus.onCoherenceChange { invalidateAll() }
  }

  /** Take it before the database read whose answer is put with [putUser] or [putCredentials]. */
  fun ticket(): Long = generation

  /** The cached account under [key] ([nameKey] or [uuidKey]); null: not cached. */
  fun user(key: String): Hit<User?>? {
    if (!enabled) return null
    val now = ticker.read()
    val hit =
      when (val entry = entries.getIfPresent(key)) {
        is Row -> if (entry.alive(now)) Hit<User?>(entry.user) else null
        is Pointer ->
          when {
            !entry.alive(now) -> null
            entry.uuid == null -> Hit<User?>(null)
            else -> {
              val row = entries.getIfPresent(uuidKey(entry.uuid)) as? Row
              val user = row?.user
              if (row != null && row.alive(now) && user != null && key in keysOf(user))
                Hit<User?>(user)
              else null
            }
          }
        else -> null
      }
    if (hit == null) misses.incrementAndGet() else hits.incrementAndGet()
    return hit
  }

  fun credentials(uuid: UserUuid): Hit<CredentialsSummary?>? {
    if (!enabled) return null
    val entry = entries.getIfPresent(credentialsKey(uuid)) as? Credentials
    val hit =
      if (entry != null && entry.alive(ticker.read())) Hit<CredentialsSummary?>(entry.summary)
      else null
    if (hit == null) misses.incrementAndGet() else hits.incrementAndGet()
    return hit
  }

  /** Caches what the database answered for [key] (null: no account), unless invalidated since. */
  fun putUser(ticket: Long, key: String, user: User?) {
    if (!enabled) return
    synchronized(lock) {
      if (generation != ticket) return
      val now = ticker.read()
      if (user == null) {
        val ttl = minOf(negativeTtl, currentTtl())
        if (ttl.isZero) return
        entries.put(
          key,
          if (key.startsWith(UUID)) Row(null, now + ttl.toNanos())
          else Pointer(null, now + ttl.toNanos()),
        )
      } else {
        val ttl = currentTtl()
        if (ttl.isZero) return
        entries.put(uuidKey(user.uuid), Row(user, now + ttl.toNanos()))
        if (!key.startsWith(UUID)) entries.put(key, Pointer(user.uuid, now + ttl.toNanos()))
      }
    }
  }

  fun putCredentials(ticket: Long, uuid: UserUuid, credentials: CredentialsSummary?) {
    if (!enabled) return
    synchronized(lock) {
      if (generation != ticket) return
      val ttl = currentTtl()
      if (ttl.isZero) return
      entries.put(credentialsKey(uuid), Credentials(credentials, ticker.read() + ttl.toNanos()))
    }
  }

  /**
   * Drops account [uuid] on this proxy: its row, credentials, the keys of the cached row and [keys]
   * (the keys it has now, which may hold a "no account" entry).
   */
  fun invalidateUser(uuid: UserUuid, keys: Collection<String>) {
    synchronized(lock) {
      generation++
      (entries.getIfPresent(uuidKey(uuid)) as? Row)?.user?.let { entries.invalidateAll(keysOf(it)) }
      entries.invalidate(uuidKey(uuid))
      entries.invalidate(credentialsKey(uuid))
      entries.invalidateAll(keys)
    }
  }

  /**
   * Drops the name [name] on this proxy, and the account it points to: for a name the database no
   * longer has, whose account is unknown.
   */
  fun invalidateName(name: String) {
    val key = nameKey(name)
    synchronized(lock) {
      generation++
      val uuid = (entries.getIfPresent(key) as? Pointer)?.uuid
      if (uuid != null) {
        (entries.getIfPresent(uuidKey(uuid)) as? Row)?.user?.let {
          entries.invalidateAll(keysOf(it))
        }
        entries.invalidate(uuidKey(uuid))
        entries.invalidate(credentialsKey(uuid))
      }
      entries.invalidate(key)
    }
  }

  /** Drops everything on this proxy. */
  fun invalidateAll() {
    synchronized(lock) {
      generation++
      entries.invalidateAll()
    }
  }

  /** After a committed change of account [uuid]: drops it here and on every other proxy. */
  fun changed(uuid: UserUuid, keys: Collection<String>) {
    invalidateUser(uuid, keys)
    bus.publish(Invalidation.Users(uuid.value, keys.toList()))
  }

  /** Drops [name] and the account it points to here and on every other proxy. */
  fun changedName(name: String) {
    invalidateName(name)
    bus.publish(Invalidation.UserName(name.lowercase()))
  }

  /** After changes of many accounts (an import) or outside NavAuth: drops everything everywhere. */
  fun changedAll() {
    invalidateAll()
    bus.publish(Invalidation.Users(null))
  }

  fun stats() =
    DatabaseCacheStats(
      enabled = enabled,
      entries = entries.size(),
      hits = hits.get(),
      misses = misses.get(),
      sharedInvalidations = bus.coherent,
      currentTtl = if (enabled) currentTtl() else Duration.ZERO,
    )

  private fun currentTtl(): Duration = if (bus.coherent) ttl else ttlWithoutRedis

  private fun Entry.alive(now: Long) = now - expiresAtNanos < 0

  private fun Duration.nonNegative(): Duration = if (isNegative) Duration.ZERO else this

  companion object {
    private const val UUID = "uuid:"
    private const val ENTRIES_PER_ACCOUNT = 3

    private fun saturatingTimes(a: Long, b: Int): Long =
      if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b

    fun uuidKey(uuid: UserUuid) = UUID + uuid.value

    fun nameKey(username: String) = "name:" + username.lowercase()

    fun credentialsKey(uuid: UserUuid) = "credentials:" + uuid.value

    /** Every key [user] can be found under. */
    fun keysOf(user: User): List<String> = listOf(uuidKey(user.uuid), nameKey(user.username.value))
  }
}

data class DatabaseCacheStats(
  val enabled: Boolean,
  val entries: Long,
  val hits: Long,
  val misses: Long,
  /** Whether invalidations of other proxies reach this one (Redis subscribed). */
  val sharedInvalidations: Boolean,
  val currentTtl: Duration,
)
