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

package unit.command

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.Player
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.time.Duration
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import pl.spcode.navauth.common.infra.cache.DatabaseCacheStats
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.mojang.ProfileCacheStats
import pl.spcode.navauth.common.infra.redis.RedisStats
import pl.spcode.navauth.common.infra.redis.SharedRedis
import pl.spcode.navauth.velocity.command.admin.CacheAdminCommand

/** `/navauth cache stats`: console only. */
class CacheAdminCommandTests :
  FunSpec({
    lateinit var profileCache: ProfileCache
    lateinit var readCache: DatabaseReadCache
    lateinit var redis: SharedRedis
    lateinit var command: CacheAdminCommand

    beforeTest {
      profileCache = mockk(relaxed = true)
      readCache = mockk(relaxed = true)
      redis = mockk(relaxed = true)
      command = CacheAdminCommand(profileCache, readCache, redis)
    }

    test("stats show every cache and only the masked Redis address") {
      val console = mockk<ConsoleCommandSource>(relaxed = true)
      every { profileCache.stats() } returns ProfileCacheStats(3, 10, 4, 2, true)
      every { readCache.stats() } returns
        DatabaseCacheStats(true, 7, 20, 5, true, Duration.ofMinutes(10))
      every { redis.stats() } returns
        RedisStats(true, true, false, true, false, 4, 1, 0, "redis://cache.internal:6379/0")
      val message = slot<Component>()
      every { console.sendMessage(capture(message)) } returns Unit

      command.stats(console)

      val text = PlainTextComponentSerializer.plainText().serialize(message.captured)
      text shouldContain "3 in memory"
      text shouldContain "7 entries"
      text shouldContain "kept 10 min"
      text shouldContain "redis://cache.internal:6379/0"
      text shouldContain "invalidations in no out yes"
      text shouldNotContain "@"
    }

    test("a player, even with the permission, gets only the console-only answer") {
      val player = mockk<Player>(relaxed = true)

      command.stats(player as CommandSource)

      verify(exactly = 1) {
        player.sendPlainMessage("This command can only be executed from console.")
      }
      verify(exactly = 0) { profileCache.stats() }
      verify(exactly = 0) { redis.stats() }
    }
  })
