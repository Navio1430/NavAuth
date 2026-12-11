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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.time.Duration
import java.util.Optional
import java.util.UUID
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.cache.DatabaseCacheStats
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.mojang.ProfileCacheStats
import pl.spcode.navauth.common.infra.redis.RedisStats
import pl.spcode.navauth.common.infra.redis.SharedRedis
import pl.spcode.navauth.velocity.command.admin.CacheAdminCommand
import pl.spcode.navauth.velocity.multification.VelocityMultification

/** `/navauth cache clear [name]` and `/navauth cache stats`. */
class CacheAdminCommandTests :
  FunSpec({
    lateinit var profileCache: ProfileCache
    lateinit var readCache: DatabaseReadCache
    lateinit var redis: SharedRedis
    lateinit var userService: UserService
    lateinit var command: CacheAdminCommand
    val sender = mockk<CommandSource>(relaxed = true)

    beforeTest {
      profileCache = mockk(relaxed = true)
      readCache = mockk(relaxed = true)
      redis = mockk(relaxed = true)
      userService = mockk(relaxed = true)
      command =
        CacheAdminCommand(
          profileCache,
          readCache,
          redis,
          userService,
          mockk<VelocityMultification>(relaxed = true),
        )
    }

    test("clear without a name drops every cached answer and account everywhere") {
      command.clear(sender, Optional.empty())

      verify(exactly = 1) { profileCache.invalidateAll() }
      verify(exactly = 1) { readCache.changedAll() }
    }

    test("clear with a name drops its premium answer and the account that holds it now") {
      val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Steve"))
      every { userService.findUserByUsernameIgnoreCase("steve") } returns user

      command.clear(sender, Optional.of("steve"))

      verify(exactly = 1) { profileCache.invalidate(Username("steve")) }
      verify(exactly = 1) { readCache.changedName("steve") }
      verify(exactly = 1) { readCache.changed(user.uuid, DatabaseReadCache.keysOf(user)) }
      verify(exactly = 0) { readCache.changedAll() }
    }

    test("clear with a name no account has drops its answer and whatever a proxy holds under it") {
      every { userService.findUserByUsernameIgnoreCase("nobody") } returns null

      command.clear(sender, Optional.of("nobody"))

      verify(exactly = 1) { profileCache.invalidate(Username("nobody")) }
      verify(exactly = 1) { readCache.changedName("nobody") }
      verify(exactly = 0) { readCache.changed(any(), any()) }
    }

    test("stats show every cache and only the masked Redis address") {
      every { profileCache.stats() } returns ProfileCacheStats(3, 10, 4, 2, true)
      every { readCache.stats() } returns
        DatabaseCacheStats(true, 7, 20, 5, true, Duration.ofMinutes(10))
      every { redis.stats() } returns
        RedisStats(true, true, false, true, false, 4, 1, 0, "redis://cache.internal:6379/0")
      val message = slot<Component>()
      every { sender.sendMessage(capture(message)) } returns Unit

      command.stats(sender)

      val text = PlainTextComponentSerializer.plainText().serialize(message.captured)
      text shouldContain "3 in memory"
      text shouldContain "7 entries"
      text shouldContain "kept 10 min"
      text shouldContain "redis://cache.internal:6379/0"
      text shouldContain "invalidations in no out yes"
      text shouldNotContain "@"
    }
  })
