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
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.util.UUID
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.mojang.CachedProfile
import pl.spcode.navauth.common.infra.mojang.ProfileSource
import pl.spcode.navauth.common.infra.redis.RedisProfileTier.Companion.decode
import pl.spcode.navauth.common.infra.redis.RedisProfileTier.Companion.encode

class RedisProfileTierTest :
  FunSpec({
    val uuid = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")
    val found =
      CachedProfile.Found(MojangProfile(MojangId(uuid), Username("Notch")), ProfileSource.VERIFIED)

    test("entries survive the round trip") {
      decode("notch", encode(found)) shouldBe found
      decode("anyone", encode(CachedProfile.NotFound)) shouldBe CachedProfile.NotFound
      for (source in ProfileSource.entries) {
        val entry = found.copy(source = source)
        decode("notch", encode(entry)) shouldBe entry
      }
    }

    test("a value that is not a valid entry for its key is a miss") {
      val valid = """{"s":"found","id":"$uuid","name":"Notch","src":"MOJANG","at":1}"""
      decode("notch", valid) shouldBe found.copy(source = ProfileSource.MOJANG)
      listOf(
          // another name than the key
          """{"s":"found","id":"$uuid","name":"Jeb_","src":"MOJANG","at":1}""",
          // not a Minecraft name
          """{"s":"found","id":"$uuid","name":"No tch","src":"MOJANG","at":1}""",
          """{"s":"found","id":"$uuid","name":"Notch","src":"SOMEONE","at":1}""",
          """{"s":"found","id":"1-1-1-1-1","name":"Notch","src":"MOJANG","at":1}""",
          """{"s":"found","id":"not-a-uuid","name":"Notch","src":"MOJANG","at":1}""",
          """{"s":"found","name":"Notch","src":"MOJANG","at":1}""",
          """{"s":"maybe","at":1}""",
          """{"at":1}""",
          """[1,2]""",
          "not json",
          "",
        )
        .forEach { decode("notch", it).shouldBeNull() }
    }
  })
