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

package integration.cache

import fake.FakeRedisNetwork
import fake.FakeSharedRedis
import integration.database.TestBackend
import integration.database.TestDatabase
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.domain.credentials.CredentialsSummary
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.cache.CachingUserCredentialsRepository
import pl.spcode.navauth.common.infra.cache.CachingUserRepository
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash
import pl.spcode.navauth.common.infra.crypto.TOTP2FA
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl
import pl.spcode.navauth.common.infra.redis.DisabledRedis
import utils.FakeTicker

/**
 * The database read cache on a real database: what it answers, what each write drops and when, and
 * how two proxies sharing one database keep each other's copies current.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DatabaseReadCacheTests {

  private lateinit var testDatabase: TestDatabase
  private lateinit var database: Database
  private lateinit var ticker: FakeTicker

  /** One proxy's repositories behind its own cache. */
  inner class Stack(
    config: DatabaseCacheConfig = DatabaseCacheConfig(),
    val redis: FakeSharedRedis? = null,
  ) {
    val bus = CacheInvalidationBus(redis ?: DisabledRedis)
    val cache = DatabaseReadCache(config, bus, ticker)
    val users = CachingUserRepository(UserRepositoryImpl(database), database, cache)
    val credentials =
      CachingUserCredentialsRepository(UserCredentialsRepositoryImpl(database), database, cache)
  }

  /** Writes past every cache, as manual SQL or a missed invalidation would. */
  private val behindTheCache by lazy { UserRepositoryImpl(database) }
  private val credentialsBehindTheCache by lazy { UserCredentialsRepositoryImpl(database) }

  @BeforeAll
  fun setUp() {
    testDatabase = TestDatabase(TestBackend.H2_MEM)
    SchemaMigrations.migrate(testDatabase.dataSource, TestBackend.H2_MEM.driverType)
    database = DatabaseManager.connectExposed(testDatabase.dataSource)
  }

  @AfterAll
  fun tearDown() {
    testDatabase.close()
  }

  @BeforeEach
  fun clean() {
    ticker = FakeTicker()
    transaction(database) {
      CredentialsTable.deleteAll()
      UsersTable.deleteAll()
    }
  }

  private fun longTtl() = DatabaseCacheConfig().apply { ttlWithoutRedis = Duration.ofMinutes(10) }

  private fun cracked(name: String) = User.nonPremium(UserUuid(UUID.randomUUID()), Username(name))

  private val secret: TOTPSecret = TOTP2FA().generateSecret()
  private val passwordOnly =
    CredentialsSummary(isPasswordRequired = true, isTwoFactorEnabled = false)
  private val withTwoFactor =
    CredentialsSummary(isPasswordRequired = true, isTwoFactorEnabled = true)

  private fun password(hash: String) = HashedPassword(PasswordHash(hash), HashingAlgorithm.BCRYPT)

  @Test
  fun `a cached read answers from memory until the entry expires`() {
    val proxy = Stack()
    val steve = cracked("Steve").also { proxy.users.insert(it) }

    assertFalse(proxy.users.findByUsernameIgnoreCaseCached("steve").fromCache)
    behindTheCache.update(steve.withNewUsername(Username("Alex")))
    val hit = proxy.users.findByUsernameIgnoreCaseCached("STEVE")
    assertTrue(hit.fromCache)
    assertEquals(steve, hit.value)
    assertEquals(steve, proxy.users.findByUserUuidCached(steve.uuid).value)

    // no Redis: 5 seconds by default
    ticker.advance(Duration.ofSeconds(5))
    assertNull(proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  @Test
  fun `plain reads always ask the database and refresh the cache`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    val premium = User.premium(steve.uuid, Username("Steve"), MojangId(UUID.randomUUID()))
    behindTheCache.update(premium)

    assertEquals(premium, proxy.users.findByUsernameIgnoreCase("steve"))
    assertEquals(premium, proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  @Test
  fun `a refused second account for a name leaves the cached answer as the database's`() {
    val proxy = Stack(longTtl())
    val first =
      User.nonPremium(
        UserUuid(UUID.fromString("ffffffff-0000-0000-0000-000000000001")),
        Username("Twin"),
      )
    proxy.users.insert(first)
    assertEquals(first, proxy.users.findByUsernameIgnoreCaseCached("twin").value)

    // a lower uuid would have won the lookups before the database refused duplicates
    assertFailsWith<UsernameAlreadyTakenException> {
      proxy.users.insert(
        User.nonPremium(
          UserUuid(UUID.fromString("00000000-0000-0000-0000-000000000001")),
          Username("TWIN"),
        )
      )
    }

    assertEquals(first, proxy.users.findByUsernameIgnoreCaseCached("twin").value)
    assertEquals(
      proxy.users.findByUsernameIgnoreCase("twin"),
      proxy.users.findByUsernameIgnoreCaseCached("twin").value,
    )
  }

  @Test
  fun `a rename drops the old name and the new one`() {
    val proxy = Stack(longTtl().apply { negativeTtl = Duration.ofMinutes(1) })
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    // "no account named Alex", cached
    assertNull(proxy.users.findByUsernameIgnoreCaseCached("alex").value)

    proxy.users.update(steve.withNewUsername(Username("Alex")))

    assertNull(proxy.users.findByUsernameIgnoreCaseCached("steve").value)
    assertEquals("Alex", proxy.users.findByUsernameIgnoreCaseCached("alex").value?.username?.value)
    assertEquals("Alex", proxy.users.findByUserUuidCached(steve.uuid).value?.username?.value)
  }

  @Test
  fun `a premium switch is seen by the next cached read`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    val premium = User.premium(steve.uuid, steve.username, MojangId(UUID.randomUUID()))

    proxy.users.update(premium)
    assertEquals(premium, proxy.users.findByUsernameIgnoreCaseCached("steve").value)

    proxy.users.update(premium.toNonPremium())
    assertEquals(premium.toNonPremium(), proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  @Test
  fun `every credentials write drops the cached credentials summary`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    assertNull(proxy.credentials.findSummaryByUserCached(steve))

    proxy.credentials.insert(UserCredentials.create(steve, password("one"), null))
    assertEquals(passwordOnly, proxy.credentials.findSummaryByUserCached(steve))

    proxy.credentials.save(UserCredentials.create(steve, password("two"), secret))
    assertEquals(withTwoFactor, proxy.credentials.findSummaryByUserCached(steve))

    proxy.credentials.save(UserCredentials.create(steve, null, secret))
    assertEquals(CredentialsSummary(false, true), proxy.credentials.findSummaryByUserCached(steve))

    proxy.credentials.deleteByUser(steve)
    assertNull(proxy.credentials.findSummaryByUserCached(steve))
  }

  @Test
  fun `password checks read the database, not a cached copy`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.credentials.insert(UserCredentials.create(steve, password("old"), null))
    proxy.credentials.findSummaryByUserCached(steve)

    credentialsBehindTheCache.save(UserCredentials.create(steve, password("new"), secret))

    assertEquals("new", proxy.credentials.findByUser(steve)?.hashedPassword?.passwordHash?.value)
    assertEquals(secret, proxy.credentials.findByUser(steve)?.totpSecret)
    assertEquals(passwordOnly, proxy.credentials.findSummaryByUserCached(steve))
  }

  @Test
  fun `changes are dropped only once the transaction commits, and not at all on rollback`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    val renamed = steve.withNewUsername(Username("Alex"))

    assertFailsWith<IllegalStateException> {
      transaction(database) {
        proxy.users.update(renamed)
        // inside the writing transaction: the database (uncommitted row), never the cache
        val inside = proxy.users.findByUserUuidCached(steve.uuid)
        assertFalse(inside.fromCache)
        assertEquals(renamed, inside.value)
        error("roll back")
      }
    }
    // rolled back: the cached copy is still right, and nothing uncommitted was cached
    val after = proxy.users.findByUserUuidCached(steve.uuid)
    assertTrue(after.fromCache)
    assertEquals(steve, after.value)

    transaction(database) {
      proxy.users.update(renamed)
      // not committed yet: another thread still gets the committed copy from the cache
      val other = Executors.newSingleThreadExecutor()
      try {
        val seen = other.submit<User?> { proxy.users.findByUserUuidCached(steve.uuid).value }
        assertEquals(steve, seen.get(10, TimeUnit.SECONDS))
      } finally {
        other.shutdownNow()
      }
    }
    assertEquals(renamed, proxy.users.findByUserUuidCached(steve.uuid).value)
  }

  @Test
  fun `a row read before a commit is never cached after the commit dropped it`() {
    val proxy = Stack(longTtl())
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    val ticket = proxy.cache.ticket()
    // a read that started before this commit answers the old row ...
    proxy.users.update(steve.withNewUsername(Username("Alex")))
    // ... and tries to cache it after the commit's invalidation
    proxy.cache.putUser(ticket, DatabaseReadCache.nameKey("steve"), steve)

    assertNull(proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  @Test
  fun `"no account" is cached only with a negative TTL, and never longer`() {
    val never = Stack(longTtl())
    assertNull(never.users.findByUsernameIgnoreCaseCached("nobody").value)
    assertFalse(never.users.findByUsernameIgnoreCaseCached("nobody").fromCache)

    val brief = Stack(longTtl().apply { negativeTtl = Duration.ofSeconds(3) })
    brief.users.findByUsernameIgnoreCaseCached("nobody")
    assertTrue(brief.users.findByUsernameIgnoreCaseCached("nobody").fromCache)
    ticker.advance(Duration.ofSeconds(3))
    assertFalse(brief.users.findByUsernameIgnoreCaseCached("nobody").fromCache)
  }

  @Test
  fun `a registration drops a cached "no account" of its name`() {
    val proxy = Stack(longTtl().apply { negativeTtl = Duration.ofMinutes(1) })
    proxy.users.findByUsernameIgnoreCaseCached("steve")

    val steve = cracked("Steve").also { proxy.users.insert(it) }

    assertEquals(steve, proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  @Test
  fun `the cache keeps at most maxSize accounts`() {
    val proxy = Stack(longTtl().apply { maxSize = 10 })
    repeat(100) { i ->
      val user = cracked("Player$i").also { proxy.users.insert(it) }
      proxy.users.findByUsernameIgnoreCaseCached(user.username.value)
    }
    assertTrue(proxy.cache.stats().entries <= 30)
  }

  @Test
  fun `disabled, every read asks the database`() {
    val proxy = Stack(longTtl().apply { enabled = false })
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    behindTheCache.update(steve.withNewUsername(Username("Alex")))

    assertFalse(proxy.users.findByUsernameIgnoreCaseCached("steve").fromCache)
    assertNull(proxy.users.findByUsernameIgnoreCaseCached("steve").value)
  }

  // two proxies, one database

  @Test
  fun `a change on one proxy drops the copy on the other at once with Redis`() {
    val network = FakeRedisNetwork()
    val a = Stack(redis = network.proxy())
    val b = Stack(redis = network.proxy())
    val steve = cracked("Steve").also { a.users.insert(it) }
    b.users.findByUsernameIgnoreCaseCached("steve")
    b.credentials.findSummaryByUserCached(steve)

    a.credentials.insert(UserCredentials.create(steve, password("new"), secret))
    a.users.update(steve.withNewUsername(Username("Alex")))

    assertNull(b.users.findByUsernameIgnoreCaseCached("steve").value)
    assertEquals(withTwoFactor, b.credentials.findSummaryByUserCached(steve))
    // with Redis the entries live the long TTL (10 minutes)
    b.users.findByUsernameIgnoreCaseCached("alex")
    ticker.advance(Duration.ofMinutes(9))
    assertTrue(b.users.findByUsernameIgnoreCaseCached("alex").fromCache)
  }

  @Test
  fun `a lost subscription drops everything and keeps entries only briefly until it is back`() {
    val network = FakeRedisNetwork()
    val redis = network.proxy()
    val b = Stack(redis = redis)
    val steve = cracked("Steve").also { b.users.insert(it) }
    b.users.findByUsernameIgnoreCaseCached("steve")
    assertTrue(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)

    redis.setSubscribed(false)
    assertFalse(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)
    ticker.advance(Duration.ofSeconds(5))
    assertFalse(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)

    redis.setSubscribed(true)
    assertFalse(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)
    ticker.advance(Duration.ofMinutes(5))
    assertTrue(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)
  }

  @Test
  fun `a change whose message Redis did not take drops every copy once Redis takes messages`() {
    val network = FakeRedisNetwork()
    val aRedis = network.proxy()
    val a = Stack(redis = aRedis)
    val b = Stack(redis = network.proxy())
    val cracked = cracked("Bob")
    val bob = User.premium(cracked.uuid, cracked.username, MojangId(UUID.randomUUID()))
    a.users.insert(bob)
    a.users.findByUsernameIgnoreCaseCached("bob")
    b.users.findByUsernameIgnoreCaseCached("bob")
    assertTrue(a.bus.coherent)

    // A's circuit is open: the switch to cracked is not heard by B
    aRedis.setReachable(false)
    a.users.update(bob.toNonPremium())
    assertFalse(a.bus.coherent)
    assertTrue(b.users.findByUsernameIgnoreCaseCached("bob").value!!.isPremium)
    // A itself keeps entries only briefly meanwhile
    a.users.findByUsernameIgnoreCaseCached("bob")
    ticker.advance(Duration.ofSeconds(5))
    assertFalse(a.users.findByUsernameIgnoreCaseCached("bob").fromCache)

    // once Redis takes A's messages, every proxy drops every cached account
    aRedis.setReachable(true)
    assertTrue(a.bus.coherent)
    assertFalse(b.users.findByUsernameIgnoreCaseCached("bob").value!!.isPremium)
  }

  @Test
  fun `clearing a name drops whatever a proxy holds under it, also a name the database lost`() {
    val network = FakeRedisNetwork()
    val a = Stack(redis = network.proxy())
    val b = Stack(redis = network.proxy())
    val steve = cracked("Steve").also { a.users.insert(it) }
    b.users.findByUsernameIgnoreCaseCached("steve")
    b.users.findByUserUuidCached(steve.uuid)
    // renamed by hand in the database: no proxy heard of it
    behindTheCache.update(steve.withNewUsername(Username("Alex")))
    assertEquals(steve, b.users.findByUsernameIgnoreCaseCached("steve").value)

    a.cache.changedName("STEVE")

    assertNull(b.users.findByUsernameIgnoreCaseCached("steve").value)
    assertEquals("Alex", b.users.findByUserUuidCached(steve.uuid).value?.username?.value)
  }

  @Test
  fun `the cache size limit saturates instead of overflowing`() {
    val config = DatabaseCacheConfig().apply { maxSize = Long.MAX_VALUE / 2 }
    val proxy = Stack(config)
    val steve = cracked("Steve").also { proxy.users.insert(it) }
    proxy.users.findByUsernameIgnoreCaseCached("steve")
    assertTrue(proxy.users.findByUsernameIgnoreCaseCached("steve").fromCache)
  }

  @Test
  fun `an import chunk drops every cached account on every proxy with one message`() {
    val network = FakeRedisNetwork()
    val a = Stack(redis = network.proxy())
    val b = Stack(redis = network.proxy())
    val steve = cracked("Steve").also { a.users.insert(it) }
    b.users.findByUsernameIgnoreCaseCached("steve")
    val before = a.redis!!.published.size

    transaction(database) { repeat(300) { a.users.insert(cracked("Imported$it")) } }

    assertFalse(b.users.findByUsernameIgnoreCaseCached("steve").fromCache)
    assertEquals(before + 1, a.redis.published.size)
  }

  @Test
  fun `concurrent registrations in their own transactions all reach the cache`() {
    val proxy = Stack(longTtl().apply { negativeTtl = Duration.ofMinutes(1) })
    val names = (1..16).map { "Concurrent$it" }
    names.forEach { proxy.users.findByUsernameIgnoreCaseCached(it) }
    val pool = Executors.newFixedThreadPool(names.size)
    val start = CountDownLatch(1)
    try {
      names
        .map { name ->
          pool.submit {
            start.await()
            transaction(database) {
              val user = cracked(name)
              proxy.users.insert(user)
              proxy.credentials.insert(UserCredentials.create(user, password(name), null))
            }
          }
        }
        .also { start.countDown() }
        .forEach { it.get(60, TimeUnit.SECONDS) }
    } finally {
      pool.shutdownNow()
    }
    names.forEach {
      assertEquals(it, proxy.users.findByUsernameIgnoreCaseCached(it).value?.username?.value)
    }
  }
}
