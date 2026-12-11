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

package pl.spcode.navauth.velocity.command.admin

import com.google.inject.Inject
import com.velocitypowered.api.command.CommandSource
import dev.rollczi.litecommands.annotations.argument.Arg
import dev.rollczi.litecommands.annotations.async.Async
import dev.rollczi.litecommands.annotations.command.Command
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import dev.rollczi.litecommands.annotations.permission.Permission
import java.time.Duration
import java.util.Optional
import net.kyori.adventure.text.minimessage.MiniMessage
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.cache.DatabaseReadCache
import pl.spcode.navauth.common.infra.mojang.ProfileCache
import pl.spcode.navauth.common.infra.redis.SharedRedis
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.multification.VelocityMultification

@Command(name = "navauth")
class CacheAdminCommand
@Inject
constructor(
  private val profileCache: ProfileCache,
  private val readCache: DatabaseReadCache,
  private val redis: SharedRedis,
  private val userService: UserService,
  private val multification: VelocityMultification,
) {

  @Async
  @Execute(name = "cache clear")
  @Permission(Permissions.ADMIN_CACHE)
  @Description(
    "Clears the cached premium name answers and accounts, or only those of one name, on this proxy",
    "and (with Redis) on every other one. Use it after editing the database by hand.",
  )
  fun clear(@Context sender: CommandSource, @Arg(value = "username") username: Optional<String>) {
    if (username.isEmpty) {
      profileCache.invalidateAll()
      readCache.changedAll()
      multification.send(sender) { it.multification.adminCmdCacheCleared }
      return
    }
    val name = username.get()
    profileCache.invalidate(Username(name))
    // whatever account a proxy holds under the name, also one the database no longer has
    readCache.changedName(name)
    // and the account that has the name in the database now, also under its uuid
    userService.findUserByUsernameIgnoreCase(name)?.let {
      readCache.changed(it.uuid, DatabaseReadCache.keysOf(it))
    }
    multification
      .create(sender) { it.multification.adminCmdCacheClearedName }
      .placeholder("%USERNAME%", name)
      .send()
  }

  @Execute(name = "cache stats")
  @Permission(Permissions.ADMIN_CACHE)
  @Description("Shows the caches of this proxy: entries, hits and misses, and the Redis state.")
  fun stats(@Context sender: CommandSource) {
    val profiles = profileCache.stats()
    val accounts = readCache.stats()
    val redisStats = redis.stats()
    val redisLine =
      if (!redisStats.enabled) {
        "<white>Redis:</white> <gray>off</gray>"
      } else {
        "<white>Redis:</white> <blue>${redisStats.address}</blue>, " +
          "connected ${yesNo(redisStats.connected)}, " +
          "invalidations in ${yesNo(redisStats.subscribed)} out ${yesNo(redisStats.publishing)}, " +
          (if (redisStats.circuitOpen) "<red>paused after failures</red>, " else "") +
          "${redisStats.hits} hits, ${redisStats.misses} misses, ${redisStats.failures} failures"
      }
    val accountsLine =
      if (!accounts.enabled) {
        "<white>Accounts:</white> <gray>off</gray>"
      } else {
        "<white>Accounts:</white> ${accounts.entries} entries, ${accounts.hits} hits, " +
          "${accounts.misses} misses, kept ${format(accounts.currentTtl)}"
      }
    val template =
      listOf(
          "<gradient:#1e3a8a:#0f172a><bold><white>NavAuth caches</white></bold></gradient>",
          "• <white>Premium answers:</white> ${profiles.memoryEntries} in memory, " +
            "${profiles.memoryHits} memory hits, ${profiles.sharedHits} Redis hits, " +
            "${profiles.misses} misses",
          "• $accountsLine",
          "• $redisLine",
        )
        .joinToString("\n")
    sender.sendMessage(MiniMessage.miniMessage().deserialize(template))
  }

  private fun yesNo(value: Boolean) = if (value) "<green>yes</green>" else "<red>no</red>"

  private fun format(duration: Duration): String =
    when {
      duration.toMinutes() >= 1 && duration.toSecondsPart() == 0 -> "${duration.toMinutes()} min"
      else -> "${duration.toSeconds()} s"
    }
}
