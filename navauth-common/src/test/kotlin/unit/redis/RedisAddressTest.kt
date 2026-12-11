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

package unit.redis

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import pl.spcode.navauth.common.infra.redis.LettuceRedis
import pl.spcode.navauth.common.infra.redis.RedisAddress

class RedisAddressTest :
  FunSpec({
    test("the logged address has no user name or password") {
      RedisAddress.masked("redis://user:s3cret@cache.example:6380/2") shouldBe
        "redis://cache.example:6380/2"
      RedisAddress.masked("rediss://:s3cret@cache.example") shouldBe "rediss://cache.example"
      RedisAddress.masked("redis://127.0.0.1:6379") shouldBe "redis://127.0.0.1:6379"
      RedisAddress.masked("not a uri ::") shouldBe "<invalid address>"
    }

    test("error messages lose the password and every user info") {
      val uri = "redis://admin:p%40ss@cache.example:6379"
      val secrets = listOf("hunter2") + RedisAddress.userInfoSecrets(uri)
      val message =
        "Unable to connect to redis://admin:p%40ss@cache.example:6379, AUTH hunter2 failed, p@ss"
      val sanitized = RedisAddress.sanitize(message, secrets)
      sanitized shouldNotContain "hunter2"
      sanitized shouldNotContain "p%40ss"
      sanitized shouldNotContain "p@ss"
      RedisAddress.sanitize("see redis://x:y@host", emptyList()) shouldBe "see redis://***@host"
    }

    test("glob characters of the key prefix are escaped for SCAN") {
      LettuceRedis.escapeGlob("nav*auth?[1]\\:") shouldBe "nav\\*auth\\?\\[1\\]\\\\:"
    }
  })
