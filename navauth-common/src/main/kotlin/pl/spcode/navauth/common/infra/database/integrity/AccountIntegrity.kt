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

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Finds and resolves account rows that break the rules the schema constraints enforce: one account
 * per name and per Mojang UUID, credentials that belong to an account, and credentials that hold a
 * verifiable password or a 2FA secret. Used by the migration that adds the constraints (after the
 * admin approved the plan, [PendingDatabaseChanges]) and by the NavAuth database copy, so both
 * resolve the same rows the same way.
 *
 * Rules:
 * - Duplicates: the account with the lowest uuid keeps the name or Mojang UUID (the one the lookups
 *   return). The others move to a placeholder name; those that shared a Mojang UUID also become
 *   cracked accounts. Mojang UUIDs are resolved first, so a name stays with the account that keeps
 *   its Mojang UUID when both collide. An account row without a uuid (SQLite only: its primary key
 *   allows NULL) is told apart by its rowid and never keeps what an account with a uuid shares: no
 *   player can log in to it.
 * - Credentials rows are copied as they are to [BACKUP_TABLE] before they are removed or changed;
 *   no account and no credentials row is deleted without a copy.
 * - Equality and order are the database's (its collation), so the rows found are exactly those a
 *   unique index would refuse. Hashes and 2FA secrets never leave the database: the plan reads only
 *   whether they are set, and the backup copies them with `INSERT ... SELECT`.
 */
object AccountIntegrity {

  const val BACKUP_TABLE = "navauth_credentials_orphans"

  /** A character no Minecraft client can send in its name, so nobody joins as a placeholder. */
  const val PLACEHOLDER_PREFIX = "~"

  /** `~` and 15 hex digits: 16 characters, the length of a Minecraft name. */
  private const val PLACEHOLDER_HEX_DIGITS = 15

  private val logger: Logger = LoggerFactory.getLogger(AccountIntegrity::class.java)

  /** A credentials row (`c`) that breaks a CHECK constraint. */
  private const val INVALID_CREDENTIALS =
    "((c.`passwordHash` IS NOT NULL AND c.`algo` IS NULL) OR " +
      "(c.`passwordHash` IS NULL AND (c.`algo` IS NOT NULL OR c.`twoFactorSecret` IS NULL)))"

  /** The credentials row `c` holds a password NavAuth can verify. */
  private const val VERIFIABLE_PASSWORD = "(c.`passwordHash` IS NOT NULL AND c.`algo` IS NOT NULL)"

  /** The account `u` has a credentials row it can log in with: a password or a 2FA secret. */
  private const val USABLE_CREDENTIALS =
    "EXISTS (SELECT 1 FROM `navauth_credentials` c WHERE c.`uuid` = u.`uuid` AND " +
      "((c.`passwordHash` IS NOT NULL AND c.`algo` IS NOT NULL) OR c.`twoFactorSecret` IS NOT NULL))"

  /** Counts the rows that break a rule; cheap enough for every startup. */
  fun counts(jdbc: Jdbc): IntegrityCounts =
    IntegrityCounts(
      duplicateNames =
        jdbc.long("SELECT COUNT(*) - COUNT(DISTINCT `username_lowercase`) FROM `navauth_users`"),
      duplicateMojangUuids =
        jdbc.long(
          "SELECT COUNT(`mojang_uuid`) - COUNT(DISTINCT `mojang_uuid`) FROM `navauth_users`"
        ),
      orphanCredentials =
        jdbc.long(
          "SELECT COUNT(*) FROM `navauth_credentials` c WHERE NOT EXISTS " +
            "(SELECT 1 FROM `navauth_users` u WHERE u.`uuid` = c.`uuid`)"
        ),
      invalidCredentials =
        jdbc.long(
          "SELECT COUNT(*) FROM `navauth_credentials` c WHERE EXISTS " +
            "(SELECT 1 FROM `navauth_users` u WHERE u.`uuid` = c.`uuid`) AND $INVALID_CREDENTIALS"
        ),
      crackedWithoutPassword =
        jdbc.long(
          "SELECT COUNT(*) FROM `navauth_users` u WHERE u.`mojang_uuid` IS NULL AND " +
            "u.`uuid` IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `navauth_credentials` c " +
            "WHERE c.`uuid` = u.`uuid` AND $VERIFIABLE_PASSWORD)"
        ),
    )

  /** Works out every change a fix makes; reads only. */
  fun plan(jdbc: Jdbc): IntegrityPlan {
    val renames = planRenames(jdbc)
    val credentials = planCredentials(jdbc)
    val renamed = renames.filter { it.uuid != null }.associateBy { it.uuid }
    val madeCracked = renames.filter { it.makesCracked }.mapNotNull { it.uuid }.toSet()

    val autoLogin =
      credentials
        .filter { (change, premiumAsking) ->
          premiumAsking && change.action == CredentialsAction.REMOVE && change.uuid !in madeCracked
        }
        .mapNotNull { (change, _) -> change.owner }

    val crackedWithoutLogin =
      jdbc.query(
        "SELECT u.`uuid`, u.`username` FROM `navauth_users` u WHERE u.`mojang_uuid` IS NULL " +
          "AND u.`uuid` IS NOT NULL AND NOT $USABLE_CREDENTIALS ORDER BY u.`uuid`"
      ) { rs ->
        val uuid = rs.getString(1)
        AccountRef(uuid, renamed[uuid]?.to ?: rs.getString(2))
      }
    val madeCrackedWithoutLogin =
      renames
        .filter { it.makesCracked && it.uuid != null }
        .filter {
          jdbc.long(
            "SELECT COUNT(*) FROM `navauth_users` u WHERE u.`uuid` = ? AND NOT $USABLE_CREDENTIALS",
            it.uuid,
          ) > 0
        }
        .map { AccountRef(it.uuid!!, it.to) }

    // a password the plan clears, or none (a premium account with 2FA made cracked)
    val twoFactorOnly = "c.`twoFactorSecret` IS NOT NULL AND NOT $VERIFIABLE_PASSWORD"
    val crackedTwoFactorOnly =
      jdbc.query(
        "SELECT u.`uuid`, u.`username` FROM `navauth_users` u JOIN `navauth_credentials` c " +
          "ON c.`uuid` = u.`uuid` WHERE u.`mojang_uuid` IS NULL AND $twoFactorOnly ORDER BY u.`uuid`"
      ) { rs ->
        val uuid = rs.getString(1)
        AccountRef(uuid, renamed[uuid]?.to ?: rs.getString(2))
      }
    val madeCrackedTwoFactorOnly =
      renames
        .filter { it.makesCracked && it.uuid != null }
        .filter {
          jdbc.long(
            "SELECT COUNT(*) FROM `navauth_credentials` c WHERE c.`uuid` = ? AND $twoFactorOnly",
            it.uuid,
          ) > 0
        }
        .map { AccountRef(it.uuid!!, it.to) }

    return IntegrityPlan(
      renames = renames,
      credentials = credentials.map { it.first },
      autoLogin = autoLogin,
      withoutLogin = crackedWithoutLogin + madeCrackedWithoutLogin,
      twoFactorOnly = crackedTwoFactorOnly + madeCrackedTwoFactorOnly,
      placeholderAccounts =
        jdbc.long(
          "SELECT COUNT(*) FROM `navauth_users` WHERE `username` LIKE '$PLACEHOLDER_PREFIX%'"
        ),
      // a NAVAUTH copy plans on a source from before the backup table
      backupRows =
        if (jdbc.tableExists(BACKUP_TABLE)) jdbc.long("SELECT COUNT(*) FROM `$BACKUP_TABLE`")
        else 0,
    )
  }

  /**
   * An account row as the plan reads it; [rowId] only for a row without uuid (SQLite).
   *
   * @property group the rows the database finds equal in the duplicated column have the same group
   */
  private class UserRow(
    val uuid: String?,
    val rowId: Long?,
    val username: String,
    val mojangUuid: String?,
    val group: String,
  ) {
    val key: String
      get() = uuid ?: "rowid:$rowId"

    val shown: String
      get() = uuid ?: "without uuid (rowid $rowId)"
  }

  /**
   * The accounts that share [column] with another account, grouped by the database (its collation),
   * accounts with a uuid first, in uuid order.
   */
  private fun duplicates(jdbc: Jdbc, column: String): List<UserRow> {
    // only SQLite has account rows without uuid; its rowid tells them apart
    val id = if (jdbc.family == SqlFamily.SQLITE) "rowid" else "`uuid`"
    return jdbc.query(
      "SELECT u.`uuid`, u.`username`, u.`mojang_uuid`, " +
        "(SELECT MIN(k.`uuid`) FROM `navauth_users` k WHERE k.`$column` = u.`$column`), " +
        "u.$id, u.`$column` FROM `navauth_users` u WHERE u.`$column` IS NOT NULL AND EXISTS " +
        "(SELECT 1 FROM `navauth_users` d WHERE d.`$column` = u.`$column` AND d.$id <> u.$id) " +
        "ORDER BY CASE WHEN u.`uuid` IS NULL THEN 1 ELSE 0 END, u.`uuid`, u.$id"
    ) { rs ->
      val uuid = rs.getString(1)
      UserRow(
        uuid = uuid,
        rowId = if (uuid == null) rs.getLong(5) else null,
        username = rs.getString(2),
        mojangUuid = rs.getString(3),
        // rows that all lack a uuid have no MIN(uuid): SQLite compares them binary, as Kotlin does
        group = rs.getString(4) ?: ("value:" + rs.getString(6)),
      )
    }
  }

  private fun planRenames(jdbc: Jdbc): List<PlannedRename> {
    class Move(val row: UserRow, val keeper: UserRow, val cracked: Boolean)
    val moves = LinkedHashMap<String, Move>()
    duplicates(jdbc, "mojang_uuid")
      .groupBy { it.group }
      .values
      .forEach { rows ->
        rows.drop(1).forEach { moves[it.key] = Move(it, rows.first(), cracked = true) }
      }
    duplicates(jdbc, "username_lowercase")
      .groupBy { it.group }
      .values
      .forEach { rows ->
        val staying = rows.filterNot { it.key in moves }
        staying.drop(1).forEach { moves[it.key] = Move(it, staying.first(), cracked = false) }
      }

    val taken = HashSet<String>()
    return moves.values.map { move ->
      val placeholder =
        placeholderCandidates(move.row.uuid ?: "rowid${move.row.rowId}").first { candidate ->
          candidate !in taken &&
            jdbc.long(
              "SELECT COUNT(*) FROM `navauth_users` WHERE `username_lowercase` = ?",
              candidate,
            ) == 0L
        }
      taken += placeholder
      PlannedRename(
        uuid = move.row.uuid,
        from = move.row.username,
        to = placeholder,
        keeper = move.keeper.shown,
        mojangUuid = if (move.cracked) move.row.mojangUuid else null,
        rowId = move.row.rowId,
      )
    }
  }

  /** `~` + the first 15 hex digits of [uuid], then longer ones while a name is taken. */
  fun placeholderCandidates(uuid: String): Sequence<String> = sequence {
    val hex = uuid.lowercase().filter { it in '0'..'9' || it in 'a'..'z' }
    yield(PLACEHOLDER_PREFIX + hex.take(PLACEHOLDER_HEX_DIGITS))
    yield(PLACEHOLDER_PREFIX + hex)
    var n = 2
    while (true) yield("$PLACEHOLDER_PREFIX$hex$PLACEHOLDER_PREFIX${n++}")
  }

  /** Every credentials row to change, and whether its owner is premium and asks for credentials. */
  private fun planCredentials(jdbc: Jdbc): List<Pair<PlannedCredentialsChange, Boolean>> =
    jdbc
      .query(
        "SELECT c.`uuid`, u.`uuid`, u.`username`, " +
          "CASE WHEN c.`passwordHash` IS NULL THEN 0 ELSE 1 END, " +
          "CASE WHEN c.`algo` IS NULL THEN 0 ELSE 1 END, " +
          "CASE WHEN c.`twoFactorSecret` IS NULL THEN 0 ELSE 1 END, " +
          "CASE WHEN u.`mojang_uuid` IS NULL THEN 0 ELSE 1 END, u.`credentials_required` " +
          "FROM `navauth_credentials` c LEFT JOIN `navauth_users` u ON u.`uuid` = c.`uuid` " +
          "WHERE u.`uuid` IS NULL OR $INVALID_CREDENTIALS ORDER BY c.`uuid`"
      ) { rs ->
        val uuid = rs.getString(1)
        val owner = rs.getString(2)?.let { AccountRef(it, rs.getString(3)) }
        val hasPassword = rs.getInt(4) == 1
        val hasAlgorithm = rs.getInt(5) == 1
        val hasSecret = rs.getInt(6) == 1
        val premiumAsking = owner != null && rs.getInt(7) == 1 && rs.getBoolean(8)
        val (problem, action) =
          when {
            owner == null -> CredentialsProblem.ORPHAN to CredentialsAction.REMOVE
            hasPassword && !hasAlgorithm ->
              CredentialsProblem.PASSWORD_WITHOUT_ALGORITHM to
                (if (hasSecret) CredentialsAction.CLEAR_PASSWORD else CredentialsAction.REMOVE)
            !hasPassword && !hasSecret -> CredentialsProblem.EMPTY to CredentialsAction.REMOVE
            else ->
              CredentialsProblem.ALGORITHM_WITHOUT_PASSWORD to CredentialsAction.CLEAR_ALGORITHM
          }
        PlannedCredentialsChange(uuid, owner, problem, action) to premiumAsking
      }
      // rows without uuid (SQLite) are handled together
      .distinctBy { it.first.uuid }

  /**
   * Applies [plan] on [jdbc]'s connection; the caller owns the transaction. Every statement also
   * checks that the row is still as planned, so a row a player changed in the meantime is skipped
   * (and logged) instead of changed. Every change is logged, without hashes or secrets.
   *
   * @return the number of changes made
   */
  fun apply(jdbc: Jdbc, plan: IntegrityPlan): Int {
    var applied = 0
    fun done(changed: Boolean, line: String) {
      if (changed) {
        applied++
        logger.info("Account fix: {}", line)
      } else {
        logger.warn("Account fix skipped, the row changed meanwhile: {}", line)
      }
    }

    plan.renames.forEach { rename ->
      // a row without uuid (SQLite) by its rowid
      val row = if (rename.uuid != null) "`uuid` = ?" else "rowid = ? AND `uuid` IS NULL"
      val id: Any? = rename.uuid ?: rename.rowId
      val changed =
        if (rename.mojangUuid != null) {
          jdbc.update(
            "UPDATE `navauth_users` SET `username` = ?, `username_lowercase` = ?, " +
              "`mojang_uuid` = NULL, `credentials_required` = ? " +
              "WHERE $row AND `username` = ? AND `mojang_uuid` = ?",
            rename.to,
            rename.to.lowercase(),
            true,
            id,
            rename.from,
            rename.mojangUuid,
          )
        } else {
          jdbc.update(
            "UPDATE `navauth_users` SET `username` = ?, `username_lowercase` = ? " +
              "WHERE $row AND `username` = ?",
            rename.to,
            rename.to.lowercase(),
            id,
            rename.from,
          )
        }
      done(changed > 0, rename.describe())
    }

    val now = System.currentTimeMillis()
    plan.credentials.forEach { change ->
      val row = if (change.uuid == null) "`uuid` IS NULL" else "`uuid` = ?"
      val params = listOfNotNull(change.uuid).toTypedArray()
      val where = "$row AND ${stillAsPlanned(change)}"
      val copied =
        jdbc.update(
          "INSERT INTO `$BACKUP_TABLE` (`uuid`, `passwordHash`, `algo`, `twoFactorSecret`, " +
            "`reason`, `moved_at`) SELECT `uuid`, `passwordHash`, `algo`, `twoFactorSecret`, " +
            "'${change.problem.reason}', $now FROM `navauth_credentials` WHERE $where",
          *params,
        )
      val changed =
        copied > 0 &&
          when (change.action) {
            CredentialsAction.REMOVE ->
              jdbc.update("DELETE FROM `navauth_credentials` WHERE $where", *params)
            CredentialsAction.CLEAR_PASSWORD ->
              jdbc.update(
                "UPDATE `navauth_credentials` SET `passwordHash` = NULL WHERE $where",
                *params,
              )
            CredentialsAction.CLEAR_ALGORITHM ->
              jdbc.update("UPDATE `navauth_credentials` SET `algo` = NULL WHERE $where", *params)
          } > 0
      done(changed, change.describe())
    }

    plan.autoLogin.forEach { account ->
      val changed =
        jdbc.update(
          "UPDATE `navauth_users` SET `credentials_required` = ? WHERE `uuid` = ? " +
            "AND `mojang_uuid` IS NOT NULL AND NOT EXISTS (SELECT 1 FROM `navauth_credentials` c " +
            "WHERE c.`uuid` = `navauth_users`.`uuid`)",
          false,
          account.uuid,
        )
      done(
        changed > 0,
        "account ${account.uuid} '${account.username}': premium without credentials now, logs " +
          "in automatically",
      )
    }
    return applied
  }

  /** The planned problem still holds for the row (`navauth_credentials`, no alias). */
  private fun stillAsPlanned(change: PlannedCredentialsChange): String =
    when (change.problem) {
      CredentialsProblem.ORPHAN ->
        "NOT EXISTS (SELECT 1 FROM `navauth_users` u " +
          "WHERE u.`uuid` = `navauth_credentials`.`uuid`)"
      CredentialsProblem.PASSWORD_WITHOUT_ALGORITHM ->
        "`passwordHash` IS NOT NULL AND `algo` IS NULL AND `twoFactorSecret` IS " +
          (if (change.action == CredentialsAction.REMOVE) "NULL" else "NOT NULL")
      CredentialsProblem.ALGORITHM_WITHOUT_PASSWORD ->
        "`passwordHash` IS NULL AND `algo` IS NOT NULL AND `twoFactorSecret` IS NOT NULL"
      CredentialsProblem.EMPTY -> "`passwordHash` IS NULL AND `twoFactorSecret` IS NULL"
    }
}
