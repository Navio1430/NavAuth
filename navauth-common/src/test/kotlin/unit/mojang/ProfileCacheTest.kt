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

package unit.mojang

import fake.FakeSharedProfileTier
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.mojang.ProfileSource
import utils.FakeTicker

class ProfileCacheTest :
  FunSpec({
    lateinit var cache: ProfileCache
    lateinit var ticker: FakeTicker
    lateinit var shared: FakeSharedProfileTier
    val username = Username("test")
    val profile = MojangProfile(MojangId(UUID.randomUUID()), Username("Test"))

    fun config(
      found: Duration = Duration.ofMinutes(5),
      notFound: Duration? = null,
      maxSize: Long = 100_000,
    ) =
      MojangAPIConfig().apply {
        profileCacheTTL = found
        profileNotFoundCacheTTL = notFound
        profileCacheMaxSize = maxSize
      }

    fun memoryOnly(config: MojangAPIConfig = config()) =
      ProfileCache(config, ticker = ticker).also { cache = it }

    fun withShared(config: MojangAPIConfig = config()) =
      ProfileCache(config, shared, ticker).also { cache = it }

    beforeTest {
      ticker = FakeTicker()
      shared = FakeSharedProfileTier()
      memoryOnly()
    }

    test("get returns null for uncached username") { cache.get(username).shouldBeNull() }

    test("get returns Found with its source after putFound") {
      cache.putFound(username, profile, ProfileSource.MINETOOLS)
      cache.get(username) shouldBe CachedProfile.Found(profile, ProfileSource.MINETOOLS)
    }

    test("get returns NotFound after putNotFound") {
      cache.putNotFound(username)
      cache.get(username) shouldBe CachedProfile.NotFound
    }

    test("keys ignore letter case") {
      cache.putFound(Username("TeSt"), profile, ProfileSource.MOJANG)
      cache.get(Username("TEST")) shouldBe CachedProfile.Found(profile, ProfileSource.MOJANG)
    }

    test("putFound overwrites existing entry") {
      val newProfile = MojangProfile(MojangId(UUID.randomUUID()), username)
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putFound(username, newProfile, ProfileSource.MOJANG)
      cache.get(username) shouldBe CachedProfile.Found(newProfile, ProfileSource.MOJANG)
    }

    test("putFound and putNotFound overwrite each other") {
      cache.putNotFound(username)
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.get(username) shouldBe CachedProfile.Found(profile, ProfileSource.MOJANG)
      cache.putNotFound(username)
      cache.get(username) shouldBe CachedProfile.NotFound
    }

    test("invalidate removes Found and NotFound entries, missing keys are fine") {
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.invalidate(username)
      cache.get(username).shouldBeNull()
      cache.putNotFound(username)
      cache.invalidate(username)
      cache.get(username).shouldBeNull()
      cache.invalidate(Username("nonexistent"))
    }

    test("invalidateAll removes every entry") {
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putNotFound(Username("other"))
      cache.invalidateAll()
      cache.get(username).shouldBeNull()
      cache.get(Username("other")).shouldBeNull()
    }

    test("found and not-found answers expire after their own TTL") {
      memoryOnly(config(found = Duration.ofMinutes(10), notFound = Duration.ofMinutes(1)))
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putNotFound(Username("cracked"))

      ticker.advance(Duration.ofSeconds(59))
      cache.get(Username("cracked")) shouldBe CachedProfile.NotFound
      ticker.advance(Duration.ofSeconds(1))
      cache.get(Username("cracked")).shouldBeNull()
      cache.get(username) shouldBe CachedProfile.Found(profile, ProfileSource.MOJANG)

      ticker.advance(Duration.ofMinutes(9))
      cache.get(username).shouldBeNull()
    }

    test("without its own TTL a not-found answer lives as long as a found one") {
      memoryOnly(config(found = Duration.ofMinutes(7), notFound = null))
      cache.putNotFound(username)
      ticker.advance(Duration.ofMinutes(6))
      cache.get(username) shouldBe CachedProfile.NotFound
      ticker.advance(Duration.ofMinutes(1))
      cache.get(username).shouldBeNull()
    }

    test("a not-found TTL longer than the found TTL is kept") {
      memoryOnly(config(found = Duration.ofMinutes(1), notFound = Duration.ofMinutes(3)))
      cache.putNotFound(username)
      ticker.advance(Duration.ofMinutes(2))
      cache.get(username) shouldBe CachedProfile.NotFound
    }

    test("TTL 0s keeps nothing") {
      memoryOnly(config(found = Duration.ZERO, notFound = Duration.ZERO))
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putNotFound(Username("other"))
      cache.get(username).shouldBeNull()
      cache.get(Username("other")).shouldBeNull()
    }

    test("the memory tier never holds more than profileCacheMaxSize names") {
      memoryOnly(config(maxSize = 50))
      repeat(5_000) { cache.putNotFound(Username("bot$it")) }
      cache.stats().memoryEntries shouldBeLessThanOrEqual 50
    }

    test("profileCacheMaxSize 0 keeps nothing") {
      memoryOnly(config(maxSize = 0))
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.get(username).shouldBeNull()
    }

    test("a verified profile is stored under its own name and may rename") {
      cache.putVerified(profile)
      val found = cache.get(Username("tEsT")) as CachedProfile.Found
      found shouldBe CachedProfile.Found(profile, ProfileSource.VERIFIED)
      found.trustedForRename shouldBe true
    }

    // shared tier (Redis)

    test("a miss in memory reads the shared tier and fills memory") {
      withShared()
      shared.put(
        "test",
        CachedProfile.Found(profile, ProfileSource.PLAYERDB),
        Duration.ofMinutes(5),
      )

      cache.get(username) shouldBe
        CachedProfile.Found(profile, ProfileSource.PLAYERDB, shared = true)
      shared.failing = true
      cache.get(username) shouldBe
        CachedProfile.Found(profile, ProfileSource.PLAYERDB, shared = true)
      cache.stats().sharedHits shouldBe 1
      cache.stats().memoryHits shouldBe 1
    }

    test("memory keeps a shared entry only for its remaining time in the shared tier") {
      withShared(config(found = Duration.ofMinutes(5)))
      shared.put("test", CachedProfile.Found(profile, ProfileSource.MOJANG), Duration.ofMinutes(5))
      shared.remainingTtl = Duration.ofSeconds(30)
      cache.get(username)
      shared.failing = true

      ticker.advance(Duration.ofSeconds(29))
      cache.get(username) shouldBe CachedProfile.Found(profile, ProfileSource.MOJANG, shared = true)
      ticker.advance(Duration.ofSeconds(1))
      cache.get(username).shouldBeNull()
    }

    test("memory keeps a shared entry no longer than its own TTL") {
      withShared(config(found = Duration.ofMinutes(1)))
      shared.put("test", CachedProfile.Found(profile, ProfileSource.MOJANG), Duration.ofHours(1))
      cache.get(username)
      shared.failing = true

      ticker.advance(Duration.ofMinutes(1))
      cache.get(username).shouldBeNull()
    }

    test("answers are written to both tiers with the TTL of their kind") {
      withShared(config(found = Duration.ofMinutes(10), notFound = Duration.ofMinutes(2)))
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putNotFound(Username("cracked"))

      shared.entries["test"] shouldBe CachedProfile.Found(profile, ProfileSource.MOJANG)
      shared.ttls["test"] shouldBe Duration.ofMinutes(10)
      shared.entries["cracked"] shouldBe CachedProfile.NotFound
      shared.ttls["cracked"] shouldBe Duration.ofMinutes(2)
    }

    test("an unreachable shared tier is a miss, never a not-found answer") {
      withShared()
      shared.put("test", CachedProfile.NotFound, Duration.ofMinutes(5))
      shared.failing = true
      cache.get(username).shouldBeNull()
    }

    test("a shared answer is never trusted, whatever source it claims") {
      withShared()
      shared.put("test", CachedProfile.Found(profile, ProfileSource.MOJANG), Duration.ofMinutes(5))
      (cache.get(username) as CachedProfile.Found).trustedForRename shouldBe false
      // also not once it is in memory
      cache.get(username, sharedAnswers = false).shouldBeNull()

      // anyone who can write to Redis can write "VERIFIED"
      cache.invalidate(username)
      shared.put(
        "test",
        CachedProfile.Found(profile, ProfileSource.VERIFIED),
        Duration.ofMinutes(5),
      )
      (cache.get(username) as CachedProfile.Found).trustedForRename shouldBe false
      cache.get(username, sharedAnswers = false).shouldBeNull()
    }

    test("a login this proxy verified is trusted") {
      withShared()
      cache.putVerified(profile)
      (cache.get(username, sharedAnswers = false) as CachedProfile.Found).trustedForRename shouldBe
        true
    }

    test("a shared answer read before an invalidation does not come back into memory") {
      withShared()
      shared.put("test", CachedProfile.Found(profile, ProfileSource.MOJANG), Duration.ofMinutes(5))
      // the invalidation lands while the Redis read is in flight
      shared.beforeGet = { shared.receiveInvalidation("test") }

      cache.get(username).shouldNotBeNull()
      shared.beforeGet = {}
      shared.entries.remove("test")

      cache.get(username).shouldBeNull()
    }

    test("clearing everything tells the other proxies only after Redis holds no old answer") {
      withShared()
      shared.put("test", CachedProfile.Found(profile, ProfileSource.MOJANG), Duration.ofMinutes(5))
      var entriesWhenPublished: Int? = null
      shared.onPublish = { entriesWhenPublished = shared.entries.size }

      cache.invalidateAll()

      entriesWhenPublished shouldBe 0
      shared.published shouldBe listOf(null)
    }

    test("this proxy's own API answer stays trusted for renames") {
      withShared()
      cache.putFound(username, profile, ProfileSource.MINETOOLS)
      (cache.get(username, sharedAnswers = false) as CachedProfile.Found).trustedForRename shouldBe
        true
    }

    test("invalidate and invalidateAll clear both tiers and tell the other proxies") {
      withShared()
      cache.putFound(username, profile, ProfileSource.MOJANG)
      cache.putNotFound(Username("other"))

      cache.invalidate(username)
      shared.entries.keys shouldBe setOf("other")
      shared.published shouldBe listOf("test")

      cache.invalidateAll()
      shared.entries.keys shouldBe emptySet()
      shared.published shouldBe listOf("test", null)
      cache.get(Username("other")).shouldBeNull()
    }

    test("another proxy's invalidation drops the copy in memory") {
      withShared()
      cache.putFound(username, profile, ProfileSource.MOJANG)
      shared.entries.clear()

      shared.receiveInvalidation("test")
      cache.get(username).shouldBeNull()

      cache.putFound(username, profile, ProfileSource.MOJANG)
      shared.entries.clear()
      shared.receiveInvalidation(null)
      cache.get(username).shouldBeNull()
    }

    test("a verified profile that changes the answer is announced to the other proxies") {
      withShared()
      val newOwner = MojangProfile(MojangId(UUID.randomUUID()), Username("Test"))
      cache.putFound(username, profile, ProfileSource.MOJANG)

      cache.putVerified(profile)
      shared.published shouldBe emptyList()

      cache.putVerified(newOwner)
      shared.published shouldBe listOf("test")
      shared.entries["test"] shouldBe CachedProfile.Found(newOwner, ProfileSource.VERIFIED)
    }
  })
