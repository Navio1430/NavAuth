/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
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

package unit.migrate

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.migrate.MigrationManager
import pl.spcode.navauth.common.migrate.MigrationOriginPluginType
import pl.spcode.navauth.common.migrate.MigratorFactory
import pl.spcode.navauth.common.migrate.migrator.MigrationChunkResult
import pl.spcode.navauth.common.migrate.migrator.Migrator
import pl.spcode.navauth.common.migrate.migrator.navauth.NavAuthDatabaseMigrator

/** The source database's connection pool is released when a migration ends. */
class MigrationManagerTests :
  FunSpec({
    fun pluginConfig() =
      MigrationConfig().apply { originPluginType = MigrationOriginPluginType.LIBRELOGIN }

    test("a plugin migration closes its migrator when it ends") {
      val migrator = mockk<Migrator>(relaxed = true)
      every { migrator.getSourceUsersCount() } returns 1
      every { migrator.migrateNext(0, any()) } returns MigrationChunkResult(1, 1, 0)
      every { migrator.migrateNext(1, any()) } returns MigrationChunkResult(0, 0, 0)
      val factory = mockk<MigratorFactory>()
      every { factory.getMigrator(MigrationOriginPluginType.LIBRELOGIN) } returns migrator

      MigrationManager(pluginConfig(), factory).startMigration()

      verify(exactly = 1) { migrator.close() }
    }

    test("a failed plugin migration still closes its migrator") {
      val migrator = mockk<Migrator>(relaxed = true)
      every { migrator.getSourceUsersCount() } returns 1
      every { migrator.migrateNext(any(), any()) } throws IllegalStateException("source gone")
      val factory = mockk<MigratorFactory>()
      every { factory.getMigrator(MigrationOriginPluginType.LIBRELOGIN) } returns migrator
      val manager = MigrationManager(pluginConfig(), factory)

      shouldThrow<IllegalStateException> { manager.startMigration() }

      verify(exactly = 1) { migrator.close() }
    }

    test("a database type migration closes its migrator, also after a failure") {
      val migrator = mockk<NavAuthDatabaseMigrator>(relaxed = true)
      every { migrator.migrateAll() } throws IllegalStateException("target gone")
      val factory = mockk<MigratorFactory>()
      every { factory.getNavAuthMigrator() } returns migrator
      val manager =
        MigrationManager(
          MigrationConfig().apply { originPluginType = MigrationOriginPluginType.NAVAUTH },
          factory,
        )

      shouldThrow<IllegalStateException> { manager.startMigration() }

      verify(exactly = 1) { migrator.close() }
    }

    test(
      "an import makes every proxy drop its cached accounts when it ends, also after a failure"
    ) {
      val migrator = mockk<Migrator>(relaxed = true)
      every { migrator.getSourceUsersCount() } returns 1
      every { migrator.migrateNext(0, any()) } returns MigrationChunkResult(1, 1, 0)
      every { migrator.migrateNext(1, any()) } throws IllegalStateException("source gone")
      val factory = mockk<MigratorFactory>()
      every { factory.getMigrator(MigrationOriginPluginType.LIBRELOGIN) } returns migrator
      val readCache = mockk<DatabaseReadCache>(relaxed = true)

      shouldThrow<IllegalStateException> {
        MigrationManager(pluginConfig(), factory, readCache).startMigration()
      }

      verify(exactly = 1) { readCache.changedAll() }
    }
  })
