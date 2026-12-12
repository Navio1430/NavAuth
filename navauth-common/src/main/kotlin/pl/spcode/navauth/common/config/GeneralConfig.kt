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

package pl.spcode.navauth.common.config

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import java.time.Duration
import pl.spcode.navauth.common.config.migration.ConfigMigrations
import pl.spcode.navauth.common.infra.database.DatabaseConfig

/**
 * `config.yml`: every setting of NavAuth except the texts (`messages.yml`), commands
 * (`commands.yml`) and the data migration (`migration.yml`). Each section is a config class of its
 * own, bound in Guice by its class ([pl.spcode.navauth.common.module.ConfigModules]).
 */
open class GeneralConfig : OkaeriConfig() {

  @Comment(
    "Database connection config",
    "https://navio1430.github.io/NavAuth/docs/general/database.html",
  )
  var databaseConfig: DatabaseConfig = DatabaseConfig()
    protected set

  @Comment(
    "The backend servers players should be sent to after successful authentication.",
    "Players are LoadBalanced with 'least conn' by default.",
    "If no servers are defined, then we won't do anything on the initial server event.",
  )
  var initialServers: List<String> = listOf("paper")
    protected set

  @Comment(
    "The limbo server players should be sent to while waiting for an authentication.",
    "Players are LoadBalanced with 'least conn' by default.",
    "There must be at least 1 properly registered server available.",
  )
  var limboServers: List<String> = listOf("limbo")
    protected set

  @Comment("Maximum number of login attempts before kicking the player.")
  var maxLoginAttempts: Int = 3

  @Comment("Maximum time of registration.")
  var maxRegistrationDuration: Duration = Duration.ofSeconds(30)

  @Comment("Interval between each register instruction multification.")
  var intervalBetweenRegisterMultification: Duration = Duration.ofSeconds(3)

  @Comment("Maximum time of login.") var maxLoginDuration: Duration = Duration.ofSeconds(20)

  @Comment("Interval between each login instruction multification.")
  var intervalBetweenLoginMultification: Duration = Duration.ofSeconds(3)

  @Comment("Delay before sending multification on a successful premium authentication.")
  var premiumAuthMultificationDelay: Duration = Duration.ofSeconds(1)

  @Comment(
    "Longest time other plugins (e.g. an antibot check on the limbo) may hold a player",
    "through NavAuth's API before the login or registration starts, or before a premium",
    "player is marked as logged in. A player still held after this time is disconnected.",
  )
  var maxPreAuthHold: Duration = Duration.ofSeconds(60)

  @Comment("Usernames config: which names players may join with.")
  var usernamesConfig: UsernamesConfig = UsernamesConfig()

  @Comment(
    "Two-factor (2FA) TOTP authentication config: what authenticator apps show.",
    "https://navio1430.github.io/NavAuth/docs/general/2fa.html",
  )
  var twoFactorAuthConfig: TwoFactorAuthConfig = TwoFactorAuthConfig()

  @Comment(
    "Passwords config: rules for new passwords and hashing.",
    "https://navio1430.github.io/NavAuth/docs/configuration/passwords.html",
  )
  var passwordsConfig: PasswordsConfig = PasswordsConfig()

  @Comment(
    "Encryption queue config - limits concurrent encryption operations (especially bcrypt/argon2) to prevent OOM"
  )
  var encryptionQueueConfig: EncryptionQueueConfig = EncryptionQueueConfig()

  @Comment(
    "When a non-premium user tries to join with a premium nickname,",
    "an 'invalid session' error occurs. This is default Minecraft behavior.",
    "Should we cache premium connections and send a more descriptive message",
    "when they try to join again after getting disconnected right after the preLogin event?",
    "",
    "We cache player uuid, IP and protocol version.",
  )
  var descriptiveInvalidSessionEnabled = true

  @Comment(
    "Max time (milliseconds) to consider a reconnect as an invalid session connection.",
    "(You can set this a little higher than the reconnect throttle from other plugins.)",
  )
  var descriptiveInvalidSessionCacheTimeMs = 8000

  @Comment(
    "Mojang API and profile resolution config: the premium name lookups that tell whether a name",
    "is premium.",
    "https://navio1430.github.io/NavAuth/docs/configuration/premium-name-lookups.html",
  )
  var mojangAPIConfig: MojangAPIConfig = MojangAPIConfig()

  @Comment(
    "Redis config: optional. The premium name answers are kept in Redis, so they survive a proxy",
    "restart and fewer lookups are needed when a profile API is slow or down. With several proxies",
    "every proxy shares them, and an account change on one proxy reaches the caches of the others at",
    "once. Account data and passwords never go to Redis. Restart the proxy to apply a change.",
    "https://navio1430.github.io/NavAuth/docs/configuration/caching-and-redis.html",
  )
  var redisConfig: RedisConfig = RedisConfig()

  @Comment(
    "Database read cache config: accounts read during joins and by /lookup are kept in the proxy's",
    "memory. Passwords, 2FA, premium switches, registrations and commands that change accounts",
    "always read the database. Restart the proxy to apply a change.",
    "https://navio1430.github.io/NavAuth/docs/configuration/caching-and-redis.html",
  )
  var databaseCacheConfig: DatabaseCacheConfig = DatabaseCacheConfig()

  @Comment(
    "Offline encryption config: encrypted connections for cracked (offline-mode) players.",
    "https://navio1430.github.io/NavAuth/docs/general/offline-encryption.html",
  )
  var offlineEncryptionConfig: OfflineEncryptionConfig = OfflineEncryptionConfig()

  @Comment(
    "Layout version of this file. Do not change it: NavAuth updates older config files on start",
    "(it moves or renames settings) and then sets it.",
  )
  var configVersion: Int = ConfigMigrations.LATEST_VERSION
}
