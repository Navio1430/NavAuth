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
import java.time.Duration

@Header(
  "NavAuth database cache: accounts read during joins and by /lookup are kept in the proxy's memory.",
  "Passwords, 2FA, premium switches, registrations and commands that change accounts always read",
  "the database.",
  "Changes need a restart.",
  "https://navio1430.github.io/NavAuth/docs/configuration/caching-and-redis.html",
)
class DatabaseCacheConfig : OkaeriConfig() {

  @Comment("false: every read goes to the database.") var enabled: Boolean = true

  @Comment(
    "How long an account is kept while Redis (redis.yml) is connected: every proxy then hears of",
    "each change at once.",
  )
  var ttl: Duration = Duration.ofMinutes(10)

  @Comment(
    "How long an account is kept without Redis, or while it is unreachable: a change made on",
    "another proxy shows up after at most this long. With a single proxy you can set it to ttl.",
  )
  var ttlWithoutRedis: Duration = Duration.ofSeconds(5)

  @Comment(
    "How long \"no account with this name\" is kept (never longer than the TTL above). 0s: never."
  )
  var negativeTtl: Duration = Duration.ZERO

  @Comment("Most accounts kept; the least recently used go first.") var maxSize: Long = 10_000
}
