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
  "NavAuth Redis: optional, recommended for networks with several proxies. Every proxy then shares",
  "the premium name answers, and an account change on one proxy reaches the caches of the others",
  "at once. Account data and passwords never go to Redis. Changes need a restart.",
  "https://navio1430.github.io/NavAuth/docs/configuration/caching-and-redis.html",
)
class RedisConfig : OkaeriConfig() {

  @Comment("false: NavAuth never connects to Redis, every cache stays in the proxy's memory.")
  var enabled: Boolean = false

  @Comment(
    "redis://host:6379 or rediss://host:6380 (TLS; use it when Redis runs on another machine).",
    "Put the user name and password in the keys below, not in this address.",
  )
  var uri: String = "redis://127.0.0.1:6379"

  @Comment("ACL user (Redis 6+). Empty: the default user.") var username: String = ""

  @Comment("Password of the user (requirepass or ACL). Empty: none. Never logged.")
  var password: String = ""

  @Comment("Redis database number (0-15 by default).") var database: Int = 0

  @Comment(
    "Prefix of every key and channel NavAuth uses. Every proxy of one network needs the same prefix;",
    "networks sharing one Redis need different prefixes.",
  )
  var keyPrefix: String = "navauth:"

  @Comment("How long a connection attempt may take.")
  var connectTimeout: Duration = Duration.ofSeconds(2)

  @Comment(
    "How long NavAuth waits for one answer. A slower or unreachable Redis is skipped: lookups go",
    "to the profile APIs and the database instead.",
  )
  var commandTimeout: Duration = Duration.ofMillis(500)
}
