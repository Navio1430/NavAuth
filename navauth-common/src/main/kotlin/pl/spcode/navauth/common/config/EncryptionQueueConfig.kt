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

/** `encryptionQueueConfig` of `config.yml`. */
class EncryptionQueueConfig : OkaeriConfig() {

  @Comment(
    "Number of threads the encryption pool starts first; they hash and verify passwords.",
    "Idle threads stop after 60 seconds.",
    "(Bcrypt and Argon2 are very memory-intensive. 2-4 is a safe range.)",
  )
  var encryptionQueueMinThreads: Int = 2

  @Comment(
    "Maximum number of passwords hashed or verified at the same time.",
    "When every thread is busy, the pool grows up to this number; further tasks wait in the queue.",
    "With ARGON2 each running hash uses passwordsConfig.argon2.memoryKb of memory.",
    "Set higher if you have a powerful server with many concurrent registrations/logins.",
  )
  var encryptionQueueMaxThreads: Int = 4
}
