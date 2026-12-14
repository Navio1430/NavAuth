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

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

/**
 * The startup stops: the database holds rows that version 4 of the schema would change, and the
 * admin has not approved those changes yet (or the database changed since they did). Its message
 * says what to do; it is logged without a stack trace.
 */
class DatabaseChangesNotApprovedException(message: String) : RuntimeException(message)

/**
 * The admin's approval of the changes version 4 makes to existing rows ([AccountIntegrity]), kept
 * in [FILE_NAME] in the plugin folder. Asked once, when version 4 is pending; never again after it.
 *
 * - No change needed: nothing is written, the migration runs.
 * - Changes needed: the file lists them with `approve: false` and the startup stops
 *   ([DatabaseChangesNotApprovedException]). Nothing in the database has changed.
 * - The admin sets `approve: true`: when the plan is still the same ([planId]), the migration runs
 *   and the file is renamed to `database-changes-applied-<time>.yml`. A different plan (the
 *   database changed meanwhile) writes the file again with `approve: false` and stops again.
 *
 * The file holds account uuids and names only, never a hash, a 2FA secret or an address.
 */
class PendingDatabaseChanges(private val dataDirectory: Path) {

  private val logger: Logger = LoggerFactory.getLogger(PendingDatabaseChanges::class.java)

  val file: Path = dataDirectory.resolve(FILE_NAME)

  /**
   * Returns when [plan] may be applied (nothing to change, or approved as it is); stops the startup
   * otherwise.
   *
   * @throws DatabaseChangesNotApprovedException when the admin has to approve [plan] first
   */
  fun requireApproval(plan: IntegrityPlan) {
    if (plan.isEmpty) {
      if (Files.exists(file)) {
        // approved earlier, but the rows were fixed by other means meanwhile
        Files.delete(file)
        logger.info("{} is no longer needed: the database needs no changes", FILE_NAME)
      }
      logAccountsToCheck(plan)
      return
    }
    val id = planId(plan)
    val approved = readApproval()
    if (approved != null && approved.first && approved.second == id) {
      logger.warn(
        "Applying the {} database change(s) approved in {}; each is logged below.",
        plan.changes().size,
        FILE_NAME,
      )
      logAccountsToCheck(plan)
      return
    }
    write(plan, id)
    val reason =
      when {
        approved == null -> "Nothing has been changed yet."
        approved.second != id ->
          "The database changed since the file was written: it lists the changes needed now, " +
            "with approve: false again. Nothing has been changed yet."
        else -> "They are not approved yet (approve: false). Nothing has been changed yet."
      }
    throw DatabaseChangesNotApprovedException(
      "NavAuth must change ${plan.changes().size} row(s) of its database before it can start " +
        "(one account per name and per Mojang UUID, no broken credentials rows). $reason " +
        "Read the changes in plugins/navauth/$FILE_NAME, back up the database, set approve: true " +
        "in that file and start the proxy again. $DOCS"
    )
  }

  /** After the approved migration ran: the file becomes a record of what was changed. */
  fun applied() {
    if (!Files.exists(file)) return
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    var target = dataDirectory.resolve("database-changes-applied-$stamp.yml")
    var n = 2
    while (Files.exists(target)) target =
      dataDirectory.resolve("database-changes-applied-$stamp-${n++}.yml")
    Files.move(file, target, StandardCopyOption.ATOMIC_MOVE)
    logger.info("The approved database changes are applied; {} keeps the list", target.fileName)
  }

  /** Version 4 was applied (by this or another proxy): a file left from before has no use. */
  fun discardStale() {
    if (Files.deleteIfExists(file)) {
      logger.info(
        "Deleted {}: the database already has its version 4 changes (applied by another proxy " +
          "using the same database, or by an earlier start)",
        FILE_NAME,
      )
    }
  }

  /** `approve` and `planId` of the file; null when there is none or it cannot be read. */
  private fun readApproval(): Pair<Boolean, String?>? {
    if (!Files.exists(file)) return null
    return try {
      val data =
        Files.newBufferedReader(file).use {
          Yaml(SafeConstructor(LoaderOptions())).load<Any?>(it)
        } as? Map<*, *> ?: return Pair(false, null)
      Pair(data["approve"] == true, data["planId"]?.toString())
    } catch (e: Exception) {
      logger.warn("Could not read {} ({}); it is written again", FILE_NAME, e.toString())
      Pair(false, null)
    }
  }

  private fun write(plan: IntegrityPlan, id: String) {
    val toCheck =
      plan.withoutLogin.map { "account ${it.uuid} '${it.username}': nobody can log in to it" } +
        plan.twoFactorOnly.map {
          "account ${it.uuid} '${it.username}': logs in with a 2FA code alone"
        }
    val text = buildString {
      append(HEADER)
      append("planId: \"").append(id).append("\"\n")
      append("approve: false\n")
      appendList("changes", plan.changes())
      if (toCheck.isNotEmpty()) appendList("accountsToCheck", toCheck)
    }
    val temporary = dataDirectory.resolve("$FILE_NAME.tmp")
    Files.createDirectories(dataDirectory)
    Files.writeString(temporary, text)
    runCatching {
      Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
    }
    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
  }

  /** One double-quoted line per item: names in single quotes stay as they are. */
  private fun StringBuilder.appendList(key: String, items: List<String>) {
    append(key).append(":\n")
    items.forEach { append("- ").append(quote(it)).append('\n') }
  }

  private fun logAccountsToCheck(plan: IntegrityPlan) {
    if (plan.withoutLogin.isEmpty() && plan.twoFactorOnly.isEmpty()) return
    logger.warn(
      "The NavAuth database has {} cracked account(s) nobody can log in to and {} that log in " +
        "with a 2FA code alone (no password NavAuth can verify). Set a password with " +
        "/forcesetpassword: {}",
      plan.withoutLogin.size,
      plan.twoFactorOnly.size,
      (plan.withoutLogin + plan.twoFactorOnly).joinToString { "'${it.username}'" },
    )
  }

  companion object {
    const val FILE_NAME = "pending-database-changes.yml"

    private const val DOCS =
      "https://navio1430.github.io/NavAuth/docs/general/database.html#approving-database-changes"

    /** A YAML double-quoted scalar (JSON string rules), whatever a stored name holds. */
    internal fun quote(value: String): String = buildString {
      append('"')
      value.forEach { c ->
        when {
          c == '"' -> append("\\\"")
          c == '\\' -> append("\\\\")
          c < ' ' || c == '\u007f' || c in '\u0080'..'\u009f' || c == '\u2028' || c == '\u2029' ->
            append("\\u%04x".format(c.code))
          else -> append(c)
        }
      }
      append('"')
    }

    /** Identifies [plan]: the same rows to change give the same id. */
    fun planId(plan: IntegrityPlan): String {
      val lines =
        plan.changes() +
          plan.withoutLogin.map { "without-login ${it.uuid} ${it.username}" } +
          plan.twoFactorOnly.map { "2fa-only ${it.uuid} ${it.username}" }
      val digest =
        MessageDigest.getInstance("SHA-256").digest(lines.joinToString("\n").toByteArray())
      return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private val HEADER =
      """
      |# NavAuth must change rows of its database before it can start.
      |#
      |# This version of NavAuth makes the database allow only one account per name and one per
      |# Mojang UUID, and no broken credentials rows. Your database has rows that break these rules.
      |# NavAuth has changed nothing yet, and the proxy does not start until you approve the
      |# changes listed below.
      |#
      |# 1. Read the changes. A credentials row is never deleted without a copy: every row touched is
      |#    first copied, byte for byte, to the table navauth_credentials_orphans.
      |# 2. Back up the database.
      |# 3. Set approve: true, save the file and start the proxy. NavAuth makes exactly these changes
      |#    and renames this file to database-changes-applied-<date>.yml.
      |# If the database changes before that, NavAuth writes this file again with approve: false.
      |# accountsToCheck (if present) lists accounts that need a password set with /forcesetpassword
      |# afterwards; NavAuth does not change them.
      |# $DOCS
      |
      """
        .trimMargin()
  }
}
