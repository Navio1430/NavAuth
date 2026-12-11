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

package integration.redis

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.Clock
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.application.mojang.ProfileLookup
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.CompositeProfileService
import pl.spcode.navauth.common.infra.mojang.MineToolsProfileService
import pl.spcode.navauth.common.infra.mojang.MojangProfileServiceImpl
import pl.spcode.navauth.common.infra.mojang.PlayerDbProfileService
import pl.spcode.navauth.common.infra.mojang.ProfileApiCooldowns
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.redis.LettuceRedis
import pl.spcode.navauth.common.infra.redis.RedisProfileTier

/**
 * Two profile caches on one Redis behave like two proxies of one network: one profile API call per
 * name, invalidations reach the other proxy, and a Redis that fails or freezes never fails a
 * lookup.
 */
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisProfileCacheTests {

  private lateinit var server: RedisTestServer
  private val opened = mutableListOf<LettuceRedis>()

  /** One proxy: its Redis connection, profile cache and the profile API it asks. */
  inner class Proxy(
    redisConfig: RedisConfig,
    logger: Logger = LoggerFactory.getLogger(LettuceRedis::class.java),
  ) {
    val redis = LettuceRedis(redisConfig, logger).also { opened += it }
    val bus = CacheInvalidationBus(redis)
    val cache = ProfileCache(MojangAPIConfig(), RedisProfileTier(redis, bus))
    val mojang = mockk<MojangProfileServiceImpl>()
    val profiles: CompositeProfileService

    init {
      val config = MojangAPIConfig().apply { apiOrder = listOf(MojangProfileApi.MOJANG) }
      profiles =
        CompositeProfileService(
          config,
          mojang,
          mockk<MineToolsProfileService>(),
          mockk<PlayerDbProfileService>(),
          cache,
          ProfileApiCooldowns(config, Clock.systemUTC()),
        )
      redis.start()
    }

    fun awaitSubscribed() = waitUntil { redis.subscribed }
  }

  @BeforeAll
  fun startRedis() {
    server = RedisTestServer()
  }

  @AfterEach
  fun closeProxies() {
    opened.forEach { it.close() }
    opened.clear()
  }

  @AfterAll
  fun stopRedis() {
    server.close()
  }

  private fun network(config: RedisConfig = server.config()): Pair<Proxy, Proxy> {
    val a = Proxy(config)
    val b = Proxy(config)
    a.awaitSubscribed()
    b.awaitSubscribed()
    return a to b
  }

  private fun profile(name: String) = MojangProfile(MojangId(UUID.randomUUID()), Username(name))

  @Test
  fun `the profile APIs are asked once per name for the whole network`() {
    val (a, b) = network()
    val notch = profile("Notch")
    every { a.mojang.fetchProfileInfo(any()) } returns notch
    every { b.mojang.fetchProfileInfo(any()) } throws AssertionError("B must not ask")

    assertEquals(ProfileLookup(notch, true), a.profiles.lookupProfile(Username("Notch")))
    // written in the background
    waitUntil { b.cache.get(Username("notch")) != null }

    // B uses the shared answer, but may not rename with it
    assertEquals(ProfileLookup(notch, false), b.profiles.lookupProfile(Username("NOTCH")))
    verify(exactly = 1) { a.mojang.fetchProfileInfo(any()) }
  }

  @Test
  fun `a "not premium" answer is shared too, and only joins use it`() {
    val (a, b) = network()
    every { a.mojang.fetchProfileInfo(any()) } returns null
    every { b.mojang.fetchProfileInfo(any()) } returns null

    assertNull(a.profiles.lookupProfile(Username("Cracked1"), useNotFoundCache = true).profile)
    waitUntil { b.cache.get(Username("cracked1")) == CachedProfile.NotFound }
    assertNull(b.profiles.lookupProfile(Username("Cracked1"), useNotFoundCache = true).profile)
    verify(exactly = 0) { b.mojang.fetchProfileInfo(any()) }

    // commands never use a "not premium" answer, also not a shared one
    assertNull(b.profiles.fetchProfileInfo(Username("Cracked1")))
    verify(exactly = 1) { b.mojang.fetchProfileInfo(any()) }
  }

  @Test
  fun `a verified login on one proxy replaces the other proxy's copy at once`() {
    val (a, b) = network()
    val oldOwner = profile("Steve")
    every { a.mojang.fetchProfileInfo(any()) } returns oldOwner
    a.profiles.fetchProfileInfo(Username("Steve"))
    waitUntil { b.cache.get(Username("steve")) != null }

    val newOwner = profile("Steve")
    a.profiles.rememberVerified(newOwner)

    waitUntil {
      (b.cache.get(Username("steve")) as? CachedProfile.Found)?.profile == newOwner
    }
    // only A verified it: on B it is a shared answer, which never renames or links an account
    assertNull(b.cache.get(Username("steve"), sharedAnswers = false))
    assertTrue(
      (a.cache.get(Username("steve"), sharedAnswers = false) as CachedProfile.Found)
        .trustedForRename
    )
  }

  @Test
  fun `a forged verified answer in Redis renames nothing and reaches no command`() {
    val config = server.config()
    val a = Proxy(config)
    a.awaitSubscribed()
    val victim = UUID.randomUUID()
    server.cli(
      "SET",
      "${config.keyPrefix}profile:v1:alt1",
      "{\"s\":\"found\",\"id\":\"$victim\",\"name\":\"Alt1\",\"src\":\"VERIFIED\"," +
        "\"at\":${System.currentTimeMillis()}}",
      "PX",
      "60000",
    )
    val real = profile("Alt1")
    every { a.mojang.fetchProfileInfo(any()) } returns real

    // a join sees the forged answer, but may not rename with it
    val joined = a.profiles.lookupProfile(Username("Alt1"))
    assertEquals(MojangId(victim), joined.profile?.uuid)
    assertFalse(joined.trustedForRename)
    // commands that link accounts ask the profile APIs
    assertEquals(real, a.profiles.fetchProfileInfo(Username("Alt1")))
  }

  @Test
  fun `an invalidation Redis refused is made up for once Redis takes messages again`() {
    val prefix = "lostnet-${UUID.randomUUID()}:"
    server.cli(
      "ACL",
      "SETUSER",
      "publisher",
      "reset",
      "on",
      ">acl-password-2",
      "~${prefix}*",
      "&${prefix}*",
      "+@all",
    )
    val a =
      Proxy(server.config(keyPrefix = prefix, username = "publisher", password = "acl-password-2"))
    val b = Proxy(server.config(keyPrefix = prefix))
    a.awaitSubscribed()
    b.awaitSubscribed()
    waitUntil { a.bus.coherent && b.bus.coherent }
    every { a.mojang.fetchProfileInfo(any()) } answers { profile(firstArg<Any>().toString()) }
    a.profiles.fetchProfileInfo(Username("Alex"))
    // B copies it into memory
    waitUntil { b.cache.get(Username("alex")) != null }

    server.cli("ACL", "SETUSER", "publisher", "-publish")
    try {
      a.cache.invalidate(Username("Alex"))
      waitUntil { !a.bus.coherent && !a.redis.stats().publishing }
      // gone from Redis, but B never heard of it
      assertTrue(b.cache.get(Username("alex")) != null)
    } finally {
      server.cli("ACL", "SETUSER", "publisher", "+publish")
    }

    waitUntil(Duration.ofSeconds(20)) { b.cache.get(Username("alex")) == null }
    waitUntil { a.bus.coherent }
  }

  @Test
  fun `an ACL user without the channel permission works, warns, and is never coherent`() {
    val prefix = "nochannel-${UUID.randomUUID()}:"
    server.cli(
      "ACL",
      "SETUSER",
      "nochannel",
      "reset",
      "on",
      ">acl-password-3",
      "~${prefix}*",
      "resetchannels",
      "+@all",
    )
    val logger = mockk<Logger>(relaxed = true)
    val a =
      Proxy(
        server.config(keyPrefix = prefix, username = "nochannel", password = "acl-password-3"),
        logger,
      )
    val b = Proxy(server.config(keyPrefix = prefix))
    b.awaitSubscribed()
    every { a.mojang.fetchProfileInfo(any()) } answers { profile(firstArg<Any>().toString()) }

    a.profiles.fetchProfileInfo(Username("Alex"))
    // its answers still reach the other proxies through the keys
    waitUntil { b.cache.get(Username("alex")) != null }
    verify(timeout = 5000) {
      logger.warn(match<String> { it.startsWith("Redis refused the subscription") }, *anyVararg())
    }
    assertFalse(a.redis.subscribed)
    assertFalse(a.bus.coherent)
  }

  @Test
  fun `clearing on one proxy clears Redis and the other proxy's memory`() {
    val config = server.config()
    val (a, b) = network(config)
    every { a.mojang.fetchProfileInfo(any()) } answers { profile(firstArg<Any>().toString()) }
    listOf("Alex", "Steve", "Notch").forEach { a.profiles.fetchProfileInfo(Username(it)) }
    waitUntil { b.cache.get(Username("alex")) != null && b.cache.get(Username("notch")) != null }

    a.cache.invalidateAll()

    waitUntil { b.cache.get(Username("alex")) == null && b.cache.get(Username("notch")) == null }
    waitUntil { server.cli("--scan", "--pattern", "${config.keyPrefix}*").isEmpty() }
  }

  @Test
  fun `forgetting one name drops it on every proxy, other names stay`() {
    val (a, b) = network()
    every { a.mojang.fetchProfileInfo(any()) } answers { profile(firstArg<Any>().toString()) }
    a.profiles.fetchProfileInfo(Username("Alex"))
    a.profiles.fetchProfileInfo(Username("Steve"))
    waitUntil { b.cache.get(Username("alex")) != null && b.cache.get(Username("steve")) != null }

    b.profiles.forget(Username("Alex"))

    waitUntil { a.cache.get(Username("alex")) == null }
    assertTrue(a.cache.get(Username("steve")) != null)
  }

  @Test
  fun `a malformed value in Redis is a miss and the APIs answer`() {
    val config = server.config()
    val a = Proxy(config)
    a.awaitSubscribed()
    server.cli(
      "SET",
      "${config.keyPrefix}profile:v1:notch",
      "{\"s\":\"found\",\"id\":\"x\"}",
      "PX",
      "60000",
    )
    val notch = profile("Notch")
    every { a.mojang.fetchProfileInfo(any()) } returns notch

    assertEquals(notch, a.profiles.fetchProfileInfo(Username("Notch")))
    verify(exactly = 1) { a.mojang.fetchProfileInfo(any()) }
  }

  @Test
  fun `a wrong password leaves NavAuth working without Redis`() {
    val a = Proxy(server.config(password = "wrong"))
    val notch = profile("Notch")
    every { a.mojang.fetchProfileInfo(any()) } returns notch

    assertEquals(notch, a.profiles.fetchProfileInfo(Username("Notch")))
    Thread.sleep(500)
    assertFalse(a.redis.subscribed)
    assertFalse(a.redis.stats().connected)
  }

  @Test
  fun `an ACL user limited to the key prefix can do everything NavAuth needs`() {
    val prefix = "aclnet:"
    server.cli(
      "ACL",
      "SETUSER",
      "navauth",
      "reset",
      "on",
      ">acl-password-1",
      "~${prefix}*",
      "&${prefix}*",
      "+@read",
      "+@write",
      "+@pubsub",
      "+@connection",
      "+select",
      "-@dangerous",
    )
    val config =
      server.config(keyPrefix = prefix, username = "navauth", password = "acl-password-1")
    val a = Proxy(config)
    val b = Proxy(config)
    a.awaitSubscribed()
    b.awaitSubscribed()
    every { a.mojang.fetchProfileInfo(any()) } answers { profile(firstArg<Any>().toString()) }

    a.profiles.fetchProfileInfo(Username("Alex"))
    waitUntil { b.cache.get(Username("alex")) != null }
    a.cache.invalidateAll()
    waitUntil { b.cache.get(Username("alex")) == null }
    assertEquals(0, a.redis.stats().failures)
  }

  @Test
  fun `a frozen Redis is skipped within the timeout, the subscription is lost and comes back`() {
    val (a, b) = network()
    val changes = mutableListOf<Boolean>()
    b.bus.onCoherenceChange { synchronized(changes) { changes += it } }
    val notch = profile("Notch")
    every { b.mojang.fetchProfileInfo(any()) } returns notch

    server.pause()
    try {
      val started = System.nanoTime()
      assertEquals(notch, b.profiles.fetchProfileInfo(Username("Notch")))
      assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(3))
      waitUntil { !b.redis.subscribed && !b.bus.coherent }
    } finally {
      server.unpause()
    }
    waitUntil(Duration.ofSeconds(30)) { b.redis.subscribed && b.bus.coherent }
    synchronized(changes) { assertEquals(listOf(false, true), changes) }
  }
}
