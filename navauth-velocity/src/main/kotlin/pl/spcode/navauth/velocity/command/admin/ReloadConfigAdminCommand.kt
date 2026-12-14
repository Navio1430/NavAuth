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
import dev.rollczi.litecommands.annotations.command.Command
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import dev.rollczi.litecommands.annotations.permission.Permission
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.module.YamlConfigModule
import pl.spcode.navauth.velocity.command.Permissions
import pl.spcode.navauth.velocity.multification.VelocityMultification

@Command(name = "navauth")
class ReloadConfigAdminCommand
@Inject
constructor(val config: MessagesConfig, val multification: VelocityMultification) {

  private val logger: Logger = LoggerFactory.getLogger(ReloadConfigAdminCommand::class.java)

  @Execute(name = "reload")
  @Permission(Permissions.ADMIN_RELOAD)
  @Description("Reloads the messages config (`messages.yml`).")
  fun reload(@Context sender: CommandSource) {
    multification
      .create(sender) { it.multification.adminCmdReloadingConfig }
      .placeholder("%NAME%", "messages")
      .send()
    try {
      YamlConfigModule.reload(config)
    } catch (e: Exception) {
      logger.warn("Could not reload messages.yml; the previous messages stay in use", e)
      multification
        .create(sender) { it.multification.adminCmdConfigReloadError }
        .placeholder("%NAME%", "messages")
        .placeholder("%CAUSE%", describeCause(e))
        .send()
      return
    }
    multification
      .create(sender) { it.multification.adminCmdConfigReloadSuccess }
      .placeholder("%NAME%", "messages")
      .send()
  }

  /**
   * The innermost cause, on one line: the wrapper of the config library only says "failed #load".
   */
  private fun describeCause(e: Exception): String {
    var cause: Throwable = e
    while (cause.cause != null && cause.cause !== cause) cause = cause.cause!!
    val message = cause.message?.replace(Regex("\\s+"), " ")?.trim()
    return if (message.isNullOrEmpty()) cause.javaClass.simpleName else message
  }
}
