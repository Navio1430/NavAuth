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

import fake.FakeRedisNetwork
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.util.UUID
import pl.spcode.navauth.common.infra.cache.CacheInvalidationBus
import pl.spcode.navauth.common.infra.cache.Invalidation
import pl.spcode.navauth.common.infra.redis.DisabledRedis

class CacheInvalidationBusTest :
  FunSpec({
    val proxyA = CacheInvalidationBus(DisabledRedis)
    val proxyB = CacheInvalidationBus(DisabledRedis)

    test("another proxy reads every kind of message") {
      val uuid = UUID.randomUUID()
      listOf(
          Invalidation.Profiles("notch"),
          Invalidation.Profiles(null),
          Invalidation.Users(uuid, listOf("name:steve", "mojang:$uuid")),
          Invalidation.Users(null),
          Invalidation.UserName("steve"),
        )
        .forEach { proxyB.decode(proxyA.encode(it)) shouldBe it }
    }

    test("a proxy ignores its own messages") {
      proxyA.decode(proxyA.encode(Invalidation.Profiles(null))).shouldBeNull()
    }

    test("messages carry keys and UUIDs only") {
      val uuid = UUID.randomUUID()
      proxyA.encode(Invalidation.Users(uuid, listOf("name:steve"))) shouldBe
        proxyA.encode(Invalidation.Users(uuid, listOf("name:steve")))
      val json = proxyA.encode(Invalidation.Users(uuid, listOf("name:steve")))
      json.contains("\"kind\":\"user\"") shouldBe true
      json.contains("\"keys\":[\"name:steve\"]") shouldBe true
    }

    test("other versions and malformed messages are ignored") {
      listOf(
          """{"v":2,"proxy":"x","kind":"users"}""",
          """{"v":1,"proxy":"x","kind":"everything"}""",
          """{"v":1,"proxy":"x","kind":"user","uuid":"nope"}""",
          """{"v":1,"proxy":"x","kind":"profile"}""",
          "garbage",
        )
        .forEach { proxyB.decode(it).shouldBeNull() }
    }

    test("without Redis nothing is sent and the caches are not coherent") {
      proxyA.publish(Invalidation.Users(null))
      proxyA.coherent shouldBe false
    }

    test("a proxy whose messages Redis does not take is not coherent, and makes up for them") {
      val network = FakeRedisNetwork()
      val aRedis = network.proxy()
      val a = CacheInvalidationBus(aRedis)
      val b = CacheInvalidationBus(network.proxy())
      val changes = mutableListOf<Boolean>()
      a.onCoherenceChange { changes += it }
      val received = mutableListOf<Invalidation>()
      b.onInvalidation { received += it }
      a.coherent shouldBe true

      aRedis.setReachable(false)
      a.publish(Invalidation.Users(UUID.randomUUID()))
      a.coherent shouldBe false
      received shouldBe emptyList()

      aRedis.setReachable(true)
      a.coherent shouldBe true
      received shouldBe listOf(Invalidation.Users(null), Invalidation.Profiles(null))
      changes shouldBe listOf(false, true)
    }
  })
