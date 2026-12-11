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

package module

import com.google.inject.AbstractModule
import config.InMemoryDatabaseConfig
import kotlin.io.path.Path
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.config.EncryptionQueueConfig
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.OfflineEncryptionConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.config.UsernamesConfig
import pl.spcode.navauth.common.infra.database.DatabaseConfig
import pl.spcode.navauth.common.module.PluginDirectoryModule

/** The config classes of every file, with their defaults (an in-memory H2 database). */
class TestsConfigModule : AbstractModule() {

  override fun configure() {
    bind(GeneralConfig::class.java).toInstance(GeneralConfig())
    bind(DatabaseConfig::class.java).toInstance(InMemoryDatabaseConfig())
    val passwordsConfig = PasswordsConfig()
    bind(PasswordsConfig::class.java).toInstance(passwordsConfig)
    bind(PasswordsConfig.Argon2Config::class.java).toInstance(passwordsConfig.argon2)
    bind(EncryptionQueueConfig::class.java).toInstance(passwordsConfig.encryptionQueueConfig)
    bind(TwoFactorAuthConfig::class.java).toInstance(TwoFactorAuthConfig())
    bind(UsernamesConfig::class.java).toInstance(UsernamesConfig())
    bind(MojangAPIConfig::class.java).toInstance(MojangAPIConfig())
    bind(RedisConfig::class.java).toInstance(RedisConfig())
    bind(DatabaseCacheConfig::class.java).toInstance(DatabaseCacheConfig())
    bind(OfflineEncryptionConfig::class.java).toInstance(OfflineEncryptionConfig())

    install(PluginDirectoryModule(Path("")))
  }
}
