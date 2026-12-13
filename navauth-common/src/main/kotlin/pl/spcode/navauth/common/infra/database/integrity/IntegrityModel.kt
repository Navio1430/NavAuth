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

package pl.spcode.navauth.common.infra.database.integrity

/**
 * Rows that break the rules the schema constraints enforce, counted cheaply (the tests use it).
 *
 * @property duplicateNames accounts that share their name (any letter case) with another account
 * @property duplicateMojangUuids accounts that share their Mojang UUID with another account
 * @property orphanCredentials credentials rows whose uuid no account has
 * @property invalidCredentials credentials rows of an account with a password but no hashing
 *   algorithm (or the reverse), or with neither a password nor a 2FA secret
 * @property crackedWithoutPassword cracked accounts without a password NavAuth can verify: they log
 *   in with a 2FA code alone, or nobody can log in to them. Only an admin resolves them (sets a
 *   password), so they are not part of [total], the rows a fix changes.
 */
data class IntegrityCounts(
  val duplicateNames: Long,
  val duplicateMojangUuids: Long,
  val orphanCredentials: Long,
  val invalidCredentials: Long,
  val crackedWithoutPassword: Long,
) {
  val total: Long
    get() = duplicateNames + duplicateMojangUuids + orphanCredentials + invalidCredentials
}

/** An account as the plan shows it: its uuid and name as stored. */
data class AccountRef(val uuid: String, val username: String)

/**
 * An account that leaves its name for a placeholder (`~` and its uuid, a name no Minecraft client
 * can join with) because [keeper], the account with the lowest uuid, keeps the name or the Mojang
 * UUID they share.
 *
 * @property uuid null for an account row without uuid (SQLite only), found by [rowId]
 * @property keeper the keeper's uuid, as shown
 * @property mojangUuid set when the account shared its Mojang UUID: it also becomes a cracked
 *   account (Mojang UUID cleared, credentials required)
 */
data class PlannedRename(
  val uuid: String?,
  val from: String,
  val to: String,
  val keeper: String,
  val mojangUuid: String?,
  val rowId: Long? = null,
) {
  val makesCracked: Boolean
    get() = mojangUuid != null

  fun describe(): String {
    val account = "account ${uuid ?: "without uuid (rowid $rowId)"}"
    return if (mojangUuid != null) {
      "$account '$from' -> '$to', now cracked: it shared Mojang UUID $mojangUuid with " +
        "account $keeper, which keeps it"
    } else {
      "$account '$from' -> '$to': account $keeper keeps the name"
    }
  }
}

/** Why a credentials row is taken out of `navauth_credentials`; [reason] goes to the backup row. */
enum class CredentialsProblem(val reason: String, val text: String) {
  ORPHAN("orphan", "no account has this uuid"),
  PASSWORD_WITHOUT_ALGORITHM("password_without_algorithm", "password without hashing algorithm"),
  ALGORITHM_WITHOUT_PASSWORD("algorithm_without_password", "hashing algorithm without password"),
  EMPTY("empty", "neither password nor 2FA"),
}

enum class CredentialsAction(val text: String) {
  /** The row is copied to the backup table and removed. */
  REMOVE("row moved to navauth_credentials_orphans"),
  /** The row is copied to the backup table, then its password is cleared; its 2FA stays. */
  CLEAR_PASSWORD("row copied to navauth_credentials_orphans, password cleared, 2FA kept"),
  /** The row is copied to the backup table, then its algorithm is cleared; its 2FA stays. */
  CLEAR_ALGORITHM("row copied to navauth_credentials_orphans, algorithm cleared, 2FA kept"),
}

/**
 * @property uuid the row's uuid; null for rows without one (possible on SQLite only)
 * @property owner the account the row belongs to; null for an orphan
 */
data class PlannedCredentialsChange(
  val uuid: String?,
  val owner: AccountRef?,
  val problem: CredentialsProblem,
  val action: CredentialsAction,
) {
  fun describe(): String {
    val whose =
      when {
        uuid == null -> "credentials rows without uuid"
        owner == null -> "credentials $uuid"
        else -> "credentials of account $uuid '${owner.username}'"
      }
    return "$whose: ${problem.text}; ${action.text}"
  }
}

/**
 * What the account cleanup found and what applying it changes, in the order it changes it. Never
 * holds a password hash or a 2FA secret.
 *
 * @property autoLogin premium accounts whose credentials row goes: they stop asking for credentials
 *   and log in automatically again (Mojang verifies them)
 * @property withoutLogin cracked accounts with neither a usable password nor 2FA once the plan is
 *   applied: nobody can log in to them until an admin sets a password (`/forcesetpassword`)
 * @property twoFactorOnly cracked accounts with 2FA but without a usable password once the plan is
 *   applied (a premium account with 2FA made cracked, a password cleared): they log in with a 2FA
 *   code alone until an admin sets a password (`/forcesetpassword`)
 * @property placeholderAccounts accounts that hold a placeholder name now
 * @property backupRows rows in `navauth_credentials_orphans` now
 */
data class IntegrityPlan(
  val renames: List<PlannedRename>,
  val credentials: List<PlannedCredentialsChange>,
  val autoLogin: List<AccountRef>,
  val withoutLogin: List<AccountRef>,
  val twoFactorOnly: List<AccountRef>,
  val placeholderAccounts: Long,
  val backupRows: Long,
) {
  /** Nothing to change (cracked accounts without a password are only reported). */
  val isEmpty: Boolean
    get() = renames.isEmpty() && credentials.isEmpty() && autoLogin.isEmpty()

  /** One line per change, in the order the fix applies them. */
  fun changes(): List<String> =
    renames.map { it.describe() } +
      credentials.map { it.describe() } +
      autoLogin.map {
        "account ${it.uuid} '${it.username}': premium without credentials now, logs in " +
          "automatically"
      }
}
