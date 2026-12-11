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

import integration.database.TestBackend
import integration.database.TestDatabase
import java.time.Duration
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.junit.jupiter.Testcontainers
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm
import pl.spcode.navauth.common.domain.credentials.UserCredentials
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
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl
import pl.spcode.navauth.common.infra.redis.LettuceRedis

/**
 * Two database caches on one database and one Redis behave like two proxies: a change on one
 * reaches the other at once, and while Redis is unreachable each keeps entries only briefly.
 */
@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisDatabaseCacheTests {

  private lateinit var server: RedisTestServer
  private lateinit var testDatabase: TestDatabase
  private lateinit var database: Database
  private val opened = mutableListOf<LettuceRedis>()

  inner class Proxy(redisConfig: RedisConfig) {
    val redis = LettuceRedis(redisConfig).also { opened += it }
    val cache = DatabaseReadCache(DatabaseCacheConfig(), CacheInvalidationBus(redis))
    val users = CachingUserRepository(UserRepositoryImpl(database), database, cache)
    val credentials =
      CachingUserCredentialsRepository(UserCredentialsRepositoryImpl(database), database, cache)

    init {
      redis.start()
    }
  }

  @BeforeAll
  fun setUp() {
    server = RedisTestServer()
    testDatabase = TestDatabase(TestBackend.H2_MEM)
    SchemaMigrations.migrate(testDatabase.dataSource, TestBackend.H2_MEM.driverType)
    database = DatabaseManager.connectExposed(testDatabase.dataSource)
  }

  @AfterEach
  fun closeProxies() {
    opened.forEach { it.close() }
    opened.clear()
  }

  @AfterAll
  fun tearDown() {
    testDatabase.close()
    server.close()
  }

  private fun network(): Pair<Proxy, Proxy> {
    val config = server.config()
    val a = Proxy(config)
    val b = Proxy(config)
    waitUntil { a.redis.subscribed && b.redis.subscribed }
    return a to b
  }

  private fun password(user: User, hash: String) =
    UserCredentials.create(user, HashedPassword(PasswordHash(hash), HashingAlgorithm.BCRYPT), null)

  @Test
  fun `a password change and a rename on one proxy reach the other proxy's cache`() {
    val (a, b) = network()
    val steve =
      User.nonPremium(
        UserUuid(UUID.randomUUID()),
        Username("Steve${UUID.randomUUID().toString().take(6)}"),
      )
    a.users.insert(steve)
    a.credentials.insert(password(steve, "old"))
    // A's messages about the insert arrive a moment later and drop what B read before them
    waitUntil { b.users.findByUsernameIgnoreCaseCached(steve.username.value).fromCache }
    b.credentials.findSummaryByUserCached(steve)

    a.credentials.save(
      UserCredentials.create(
        steve,
        HashedPassword(PasswordHash("new"), HashingAlgorithm.BCRYPT),
        TOTP2FA().generateSecret(),
      )
    )
    val renamed = steve.withNewUsername(Username("Alex${UUID.randomUUID().toString().take(6)}"))
    a.users.update(renamed)

    waitUntil { !b.users.findByUsernameIgnoreCaseCached(steve.username.value).fromCache }
    waitUntil { b.credentials.findSummaryByUserCached(steve)?.isTwoFactorEnabled == true }
    assertEquals(null, b.users.findByUsernameIgnoreCaseCached(steve.username.value).value)
    assertEquals(renamed, b.users.findByUserUuidCached(steve.uuid).value)
  }

  @Test
  fun `while Redis is unreachable the cache drops everything and keeps entries briefly`() {
    val (_, b) = network()
    val steve =
      User.nonPremium(
        UserUuid(UUID.randomUUID()),
        Username("Bob${UUID.randomUUID().toString().take(6)}"),
      )
    b.users.insert(steve)
    b.users.findByUserUuidCached(steve.uuid)
    assertTrue(b.users.findByUserUuidCached(steve.uuid).fromCache)
    assertEquals(Duration.ofMinutes(10), b.cache.stats().currentTtl)

    server.pause()
    try {
      waitUntil { !b.redis.subscribed }
      assertFalse(b.users.findByUserUuidCached(steve.uuid).fromCache)
      assertEquals(Duration.ofSeconds(5), b.cache.stats().currentTtl)
    } finally {
      server.unpause()
    }
    waitUntil(Duration.ofSeconds(30)) { b.redis.subscribed }
    assertFalse(b.users.findByUserUuidCached(steve.uuid).fromCache)
    assertTrue(b.users.findByUserUuidCached(steve.uuid).fromCache)
    assertEquals(Duration.ofMinutes(10), b.cache.stats().currentTtl)
  }
}
