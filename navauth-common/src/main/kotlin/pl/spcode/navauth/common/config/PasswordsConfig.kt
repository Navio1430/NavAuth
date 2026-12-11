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

package pl.spcode.navauth.common.config

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import eu.okaeri.configs.annotation.Header
import pl.spcode.navauth.common.domain.credentials.HashingAlgorithm

@Header(
  "NavAuth passwords: rules for new passwords, hashing and the encryption queue.",
  "https://navio1430.github.io/NavAuth/docs/configuration/config-files.html",
)
class PasswordsConfig : OkaeriConfig() {

  @Comment(
    "Hashing algorithm to use for passwords. Available algorithms:",
    " - ARGON2",
    " - BCRYPT",
  )
  var hashingAlgorithm: HashingAlgorithm = HashingAlgorithm.BCRYPT

  @Comment(
    "Argon2 settings — used only when hashingAlgorithm is set to ARGON2.",
    "Leave these unchanged unless you know what you're doing.",
    "Changing any of these properties can significantly increase CPU usage or reduce security.",
    "Default Argon version: Argon2ID",
    "Default salt bytes: 16",
  )
  var argon2: Argon2Config = Argon2Config()

  class Argon2Config : OkaeriConfig() {
    @Comment("Hash length in bytes", "default: 16") var hashLength: Int = 16

    @Comment("Memory cost in KB", "default: 65536 = 64 MiB") var memoryKb: Int = 65536

    @Comment("Time cost (iterations)", "default: 3") var iterations: Int = 3

    @Comment("Parallelism (threads)", "default: 4") var parallelism: Int = 4
  }

  @Comment(
    "Hash a player's password again with hashingAlgorithm and the current settings when they log in",
    "with it and their stored hash uses another algorithm or weaker settings (e.g. BCRYPT hashes",
    "after switching to ARGON2, or ARGON2 hashes made before memoryKb or iterations were raised).",
    "Such a login costs about double the CPU of a normal one (the old hash is checked, then the new",
    "one is made), so after changing the algorithm the first logins are heavier. Each player pays",
    "it once. Rehashing waits behind every login and is skipped while the encryption queue is busy.",
  )
  var rehashOnLogin: Boolean = true

  @Comment("Minimum length") var minLength: Int = 5

  @Comment("Require uppercase letters?") var requireUppercase: Boolean = false

  @Comment("Require lowercase letters?") var requireLowercase: Boolean = true

  @Comment("Require digits?") var requireDigit: Boolean = true

  @Comment("Require special chars?", "e.g. !@#$%^&*") var requireSpecial: Boolean = false

  @Comment(
    "Encryption queue config - limits concurrent encryption operations (especially bcrypt/argon2) to prevent OOM"
  )
  var encryptionQueueConfig: EncryptionQueueConfig = EncryptionQueueConfig()
}
