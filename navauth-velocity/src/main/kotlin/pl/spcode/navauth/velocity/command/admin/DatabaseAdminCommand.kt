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
import dev.rollczi.litecommands.annotations.async.Async
import dev.rollczi.litecommands.annotations.command.Command
import dev.rollczi.litecommands.annotations.context.Context
import dev.rollczi.litecommands.annotations.execute.Execute
import dev.rollczi.litecommands.annotations.flag.Flag
import dev.rollczi.litecommands.annotations.permission.Permission
import net.kyori.adventure.text.minimessage.MiniMessage
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.annotation.Description
import pl.spcode.navauth.common.application.database.DatabaseIntegrityService
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity
import pl.spcode.navauth.common.infra.database.integrity.IntegrityPlan
import pl.spcode.navauth.velocity.command.Permissions

@Command(name = "navauth")
class DatabaseAdminCommand @Inject constructor(private val integrity: DatabaseIntegrityService) {

  private val logger: Logger = LoggerFactory.getLogger(DatabaseAdminCommand::class.java)
  private val miniMessage = MiniMessage.miniMessage()

  @Async
  @Execute(name = "db check")
  @Permission(Permissions.ADMIN_DATABASE)
  @Description(
    "Checks the accounts in the database: names or Mojang UUIDs that several accounts hold,",
    "credentials without an account, with a password that cannot be verified or with neither",
    "password nor 2FA, and cracked accounts without a password (nobody can log in to them, or a",
    "2FA code alone logs in). Changes nothing.",
  )
  fun check(@Context sender: CommandSource) {
    val plan = runOrReport(sender) { integrity.plan() } ?: return
    send(sender, report("NavAuth database check", plan, Mode.CHECK))
  }

  @Async
  @Execute(name = "db fix")
  @Permission(Permissions.ADMIN_DATABASE)
  @Description(
    "Resolves what `/navauth db check` finds: the account with the lowest uuid keeps a shared name",
    "or Mojang UUID, the others move to a placeholder name (`~` and their uuid; those that shared",
    "a Mojang UUID also become cracked), and broken credentials rows move to the",
    "`navauth_credentials_orphans` table. With `--dry-run` it only lists the changes. Every change",
    "is logged in the console.",
  )
  fun fix(@Context sender: CommandSource, @Flag("--dry-run") dryRun: Boolean) {
    if (dryRun) {
      val plan = runOrReport(sender) { integrity.plan() } ?: return
      plan.changes().forEach { logger.info("Account fix (dry run) would change {}", it) }
      send(sender, report("NavAuth database fix (dry run)", plan, Mode.DRY_RUN))
      return
    }
    val plan = runOrReport(sender) { integrity.fix() } ?: return
    send(sender, report("NavAuth database fix", plan, Mode.FIX))
  }

  private enum class Mode {
    CHECK,
    DRY_RUN,
    FIX,
  }

  private fun <T> runOrReport(sender: CommandSource, block: () -> T): T? =
    try {
      block()
    } catch (e: Exception) {
      logger.error("The NavAuth database check failed", e)
      send(sender, "<red>The database check failed, see the console.</red>")
      null
    }

  private fun report(title: String, plan: IntegrityPlan, mode: Mode): String {
    val lines =
      mutableListOf("<gradient:#1e3a8a:#0f172a><bold><white>$title</white></bold></gradient>")
    val cracked = plan.renames.count { it.makesCracked }
    val verb = if (mode == Mode.FIX) "moved" else "to move"
    lines +=
      "• <white>Accounts $verb to a placeholder name:</white> ${number(plan.renames.size)}" +
        (if (cracked > 0) " <gray>($cracked of them made cracked: shared Mojang UUID)</gray>"
        else "")
    lines +=
      "• <white>Credentials rows $verb to ${AccountIntegrity.BACKUP_TABLE}:</white> " +
        number(plan.credentials.size)
    lines +=
      "• <white>Premium accounts that log in automatically again:</white> " +
        number(plan.autoLogin.size)
    lines +=
      "• <white>Cracked accounts without password or 2FA:</white> " +
        number(plan.withoutLogin.size) +
        (if (plan.withoutLogin.isNotEmpty()) " <gray>(nobody can log in; /forcesetpassword)</gray>"
        else "")
    lines +=
      "• <white>Cracked accounts with 2FA but no password:</white> " +
        number(plan.twoFactorOnly.size) +
        (if (plan.twoFactorOnly.isNotEmpty())
          " <gray>(a 2FA code alone logs in; /forcesetpassword)</gray>"
        else "")
    if (mode != Mode.FIX) {
      lines +=
        "• <white>Placeholder names now:</white> ${plan.placeholderAccounts}, " +
          "<white>rows in ${AccountIntegrity.BACKUP_TABLE}:</white> ${plan.backupRows}"
    }

    val changes = plan.changes()
    changes.take(SHOWN).forEach { lines += "<gray>- ${miniMessage.escapeTags(it)}</gray>" }
    if (changes.size > SHOWN) {
      lines +=
        "<gray>... and ${changes.size - SHOWN} more" +
          (if (mode == Mode.CHECK) ": /navauth db fix --dry-run logs every one"
          else " in the console") +
          "</gray>"
    }
    plan.withoutLogin.take(SHOWN).forEach {
      lines += "<gray>- no login: ${miniMessage.escapeTags("${it.username} (${it.uuid})")}</gray>"
    }
    if (plan.withoutLogin.size > SHOWN) {
      lines += "<gray>... and ${plan.withoutLogin.size - SHOWN} more without login</gray>"
    }
    plan.twoFactorOnly.take(SHOWN).forEach {
      lines += "<gray>- 2FA only: ${miniMessage.escapeTags("${it.username} (${it.uuid})")}</gray>"
    }
    if (plan.twoFactorOnly.size > SHOWN) {
      lines += "<gray>... and ${plan.twoFactorOnly.size - SHOWN} more with 2FA only</gray>"
    }

    lines +=
      when {
        mode == Mode.FIX && plan.isEmpty -> "<green>Nothing to fix.</green>"
        mode == Mode.FIX ->
          "<green>Done. Every change is logged in the console; cached accounts were dropped on " +
            "every proxy.</green>"
        plan.isEmpty -> "<green>Nothing to fix.</green>"
        mode == Mode.DRY_RUN ->
          "<yellow>Nothing was changed. </yellow><white>/navauth db fix</white><yellow> makes " +
            "these changes.</yellow>"
        else ->
          "<yellow>Nothing was changed. </yellow><white>/navauth db fix --dry-run</white>" +
            "<yellow> lists every change, </yellow><white>/navauth db fix</white><yellow> makes " +
            "them.</yellow>"
      }
    return lines.joinToString("\n")
  }

  private fun number(value: Int) = if (value == 0) "<green>0</green>" else "<yellow>$value</yellow>"

  private fun send(sender: CommandSource, template: String) {
    sender.sendMessage(miniMessage.deserialize(template))
  }

  private companion object {
    /** Changes and accounts listed in chat; the console log has all of them. */
    const val SHOWN = 10
  }
}
