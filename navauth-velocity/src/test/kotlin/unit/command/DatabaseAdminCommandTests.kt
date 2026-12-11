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
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import pl.spcode.navauth.common.application.database.DatabaseIntegrityService
import pl.spcode.navauth.common.infra.database.integrity.AccountRef
import pl.spcode.navauth.common.infra.database.integrity.CredentialsAction
import pl.spcode.navauth.common.infra.database.integrity.CredentialsProblem
import pl.spcode.navauth.common.infra.database.integrity.IntegrityPlan
import pl.spcode.navauth.common.infra.database.integrity.PlannedCredentialsChange
import pl.spcode.navauth.common.infra.database.integrity.PlannedRename
import pl.spcode.navauth.velocity.command.admin.DatabaseAdminCommand

/** `/navauth db check` and `/navauth db fix [--dry-run]`. */
class DatabaseAdminCommandTests :
  FunSpec({
    lateinit var integrity: DatabaseIntegrityService
    lateinit var command: DatabaseAdminCommand
    lateinit var sender: CommandSource
    val message = slot<Component>()

    val plan =
      IntegrityPlan(
        renames =
          listOf(
            PlannedRename("uuid-2", "TWIN", "~uuid2", "uuid-1", null),
            PlannedRename("uuid-4", "Beta", "~uuid4", "uuid-3", "mojang-1"),
          ),
        credentials =
          listOf(
            PlannedCredentialsChange(
              "uuid-9",
              null,
              CredentialsProblem.ORPHAN,
              CredentialsAction.REMOVE,
            )
          ),
        autoLogin = emptyList(),
        withoutLogin = listOf(AccountRef("uuid-4", "<red>~uuid4")),
        twoFactorOnly = listOf(AccountRef("uuid-5", "Gamma")),
        placeholderAccounts = 0,
        backupRows = 0,
      )
    val empty = IntegrityPlan(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 2, 3)

    fun shown() = PlainTextComponentSerializer.plainText().serialize(message.captured)

    beforeTest {
      integrity = mockk(relaxed = true)
      sender = mockk(relaxed = true)
      every { sender.sendMessage(capture(message)) } returns Unit
      command = DatabaseAdminCommand(integrity)
    }

    test("check lists what a fix would change and changes nothing") {
      every { integrity.plan() } returns plan

      command.check(sender)

      verify(exactly = 0) { integrity.fix() }
      shown() shouldContain "Accounts to move to a placeholder name: 2 (1 of them made cracked"
      shown() shouldContain "Credentials rows to move to navauth_credentials_orphans: 1"
      shown() shouldContain "account uuid-2 'TWIN' -> '~uuid2': account uuid-1 keeps the name"
      shown() shouldContain "credentials uuid-9: no account has this uuid"
      shown() shouldContain "Cracked accounts with 2FA but no password: 1 (a 2FA code alone logs in"
      shown() shouldContain "2FA only: Gamma (uuid-5)"
      shown() shouldContain "Nothing was changed."
    }

    test("a name from the database is shown as text, never as a tag") {
      every { integrity.plan() } returns plan

      command.check(sender)

      shown() shouldContain "no login: <red>~uuid4 (uuid-4)"
    }

    test("fix --dry-run plans and changes nothing") {
      every { integrity.plan() } returns plan

      command.fix(sender, dryRun = true)

      verify(exactly = 1) { integrity.plan() }
      verify(exactly = 0) { integrity.fix() }
      shown() shouldContain "dry run"
      shown() shouldContain "Nothing was changed."
    }

    test("fix applies the plan") {
      every { integrity.fix() } returns plan

      command.fix(sender, dryRun = false)

      verify(exactly = 1) { integrity.fix() }
      shown() shouldContain "Accounts moved to a placeholder name: 2"
      shown() shouldContain "Done."
      shown() shouldNotContain "Nothing was changed."
    }

    test("a clean database has nothing to fix") {
      every { integrity.plan() } returns empty

      command.check(sender)

      shown() shouldContain "Nothing to fix."
      shown() shouldContain "Placeholder names now: 2, rows in navauth_credentials_orphans: 3"
    }

    test("a database error is reported, not thrown") {
      every { integrity.fix() } throws IllegalStateException("connection refused")

      command.fix(sender, dryRun = false)

      shown() shouldContain "The database check failed, see the console."
    }
  })
