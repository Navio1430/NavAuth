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

package pl.spcode.navauth.common.module

import com.google.inject.Module
import java.nio.file.Path
import pl.spcode.navauth.common.config.CommandsConfig
import pl.spcode.navauth.common.config.DatabaseCacheConfig
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.config.MigrationConfig
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.config.OfflineEncryptionConfig
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.config.RedisConfig
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.config.UsernamesConfig
import pl.spcode.navauth.common.config.migration.ConfigMigrator
import pl.spcode.navauth.common.infra.database.DatabaseConfig

/** The config files NavAuth reads from its plugin folder, one module each. */
object ConfigModules {

  const val GENERAL = "general.yml"
  const val DATABASE = "database.yml"
  const val PASSWORDS = "passwords.yml"
  const val TWO_FACTOR = "two-factor.yml"
  const val USERNAMES = "usernames.yml"
  const val PREMIUM_LOOKUPS = "premium-lookups.yml"
  const val OFFLINE_ENCRYPTION = "offline-encryption.yml"
  const val MESSAGES = "messages.yml"
  const val COMMANDS = "commands.yml"
  const val MIGRATION = "migration.yml"
  const val REDIS = "redis.yml"
  const val DATABASE_CACHE = "database-cache.yml"

  /**
   * Brings the files of [dataDirectory] to the current layout ([ConfigMigrator]), then returns one
   * [YamlConfigModule] per file; each loads its file when the injector is created and binds its
   * class (`passwords.yml` also binds `Argon2Config` and `EncryptionQueueConfig`).
   *
   * @throws pl.spcode.navauth.common.config.migration.ConfigMigrationException when a file must be
   *   fixed by the admin first
   */
  fun create(dataDirectory: Path): List<Module> {
    ConfigMigrator(dataDirectory).migrate()
    fun file(name: String) = dataDirectory.resolve(name).toFile()
    return listOf(
      YamlConfigModule(GeneralConfig::class, file(GENERAL)),
      YamlConfigModule(DatabaseConfig::class, file(DATABASE)),
      YamlConfigModule(PasswordsConfig::class, file(PASSWORDS), autoBindSubconfigs = true),
      YamlConfigModule(TwoFactorAuthConfig::class, file(TWO_FACTOR)),
      YamlConfigModule(UsernamesConfig::class, file(USERNAMES)),
      YamlConfigModule(MojangAPIConfig::class, file(PREMIUM_LOOKUPS)),
      YamlConfigModule(OfflineEncryptionConfig::class, file(OFFLINE_ENCRYPTION)),
      YamlConfigModule(MessagesConfig::class, file(MESSAGES)),
      YamlConfigModule(MigrationConfig::class, file(MIGRATION)),
      YamlConfigModule(CommandsConfig::class, file(COMMANDS)),
      YamlConfigModule(RedisConfig::class, file(REDIS)),
      YamlConfigModule(DatabaseCacheConfig::class, file(DATABASE_CACHE)),
    )
  }
}
