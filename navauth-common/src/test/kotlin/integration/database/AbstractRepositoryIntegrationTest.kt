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

package integration.database

import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.domain.credentials.UserCredentialsRepository
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.cache.CachingUserCredentialsRepository
import pl.spcode.navauth.common.infra.cache.CachingUserRepository
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.SchemaMigrations
import pl.spcode.navauth.common.infra.persistence.exposed.CredentialsTable
import pl.spcode.navauth.common.infra.persistence.exposed.UsersTable
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl
import pl.spcode.navauth.common.infra.redis.DisabledRedis

/**
 * Shared harness for repository integration tests. It owns the backend container/DataSource, runs
 * the real Flyway migrations ([SchemaMigrations]) and exposes the real Exposed repository
 * implementations. Repository-specific assertions live in subclasses (e.g. [UserRepositoryTests]).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractRepositoryIntegrationTest {

  protected abstract val backend: TestBackend

  private lateinit var testDatabase: TestDatabase
  protected lateinit var database: Database

  /** Writes past the repositories, on another connection of the pool (autocommit). */
  protected val fixtures: SchemaFixtures
    get() = SchemaFixtures(testDatabase.dataSource, backend.driverType)

  protected lateinit var users: UserRepository
  protected lateinit var credentials: UserCredentialsRepository

  /**
   * true: the repositories sit behind the database read cache and their finders answer from it
   * wherever one may ([CachedReadUserRepository]); every test runs a second time that way.
   */
  protected open val cached: Boolean = false
  private var readCache: DatabaseReadCache? = null

  /**
   * Runs before the migrations: an empty database by default. The `Upgraded…` classes build an
   * older release's schema with problem rows here, so every test runs on an upgraded database.
   */
  protected open fun prepareSchema(fixtures: SchemaFixtures) = Unit

  @BeforeAll
  fun setUp() {
    testDatabase = TestDatabase(backend)
    val dataSource = testDatabase.dataSource
    prepareSchema(SchemaFixtures(dataSource, backend.driverType))
    SchemaMigrations.migrate(dataSource, backend.driverType)

    database = DatabaseManager.connectExposed(dataSource)

    users = UserRepositoryImpl(database)
    credentials = UserCredentialsRepositoryImpl(database)
    if (cached) {
      // no Redis: entries live ttlWithoutRedis, long enough to outlive every test
      val config = DatabaseCacheConfig().apply { ttlWithoutRedis = ttl }
      val cache = DatabaseReadCache(config, CacheInvalidationBus(DisabledRedis))
      readCache = cache
      users =
        CachedReadUserRepository(
          CachingUserRepository(UserRepositoryImpl(database), database, cache)
        )
      credentials =
        CachedReadUserCredentialsRepository(
          CachingUserCredentialsRepository(UserCredentialsRepositoryImpl(database), database, cache)
        )
    }
  }

  @AfterAll
  fun tearDown() {
    testDatabase.close()
  }

  @BeforeEach
  fun clean() {
    transaction(database) {
      CredentialsTable.deleteAll()
      UsersTable.deleteAll()
    }
    // deleted past the cache
    readCache?.invalidateAll()
  }
}
