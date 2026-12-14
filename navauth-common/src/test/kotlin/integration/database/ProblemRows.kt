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

package integration.database

import integration.database.SchemaFixtures.BackupRow
import integration.database.SchemaFixtures.CredentialsRow
import integration.database.SchemaFixtures.UserRow
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import pl.spcode.navauth.common.infra.crypto.hasher.BCryptCredentialsHasher

/**
 * One set of rows with every problem the schema constraints refuse (names and Mojang UUIDs held by
 * several accounts, orphan and broken credentials) next to valid accounts, and what NavAuth makes
 * of them: the cleanup on its own, the constraints migration and the NAVAUTH copy all end the same.
 */
object ProblemRows {

  const val MOJANG_1 = "b0000000-0000-0000-0000-000000000001"
  const val MOJANG_P = "b0000000-0000-0000-0000-000000000002"

  /** Rows in the backup table once resolved. */
  const val BACKUP_ROWS = 6L

  /** The password of account 6-1, stored as a real BCrypt hash that must keep verifying. */
  const val REAL_PASSWORD = "correct horse battery"

  val REAL_HASH: String by lazy { BCryptCredentialsHasher().hash(REAL_PASSWORD).passwordHash.value }

  fun uuid(group: Int, n: Int) = "${group}0000000-0000-0000-0000-00000000000$n"

  fun hash(n: Int) =
    "\$2a\$10\$" + "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0".dropLast(1) + n

  fun secret(n: Int) = "JBSWY3DPEHPK3PX$n"

  /** Every kind of row the constraints refuse, next to valid accounts. */
  fun seed(fixtures: SchemaFixtures) {
    with(fixtures) {
      // one name in three letter cases; the lowest uuid keeps it
      insertUser(uuid(1, 1), null, "Twin", true)
      insertCredentials(uuid(1, 1), hash(11), "BCRYPT", null)
      insertUser(uuid(1, 2), null, "TWIN", true)
      insertCredentials(uuid(1, 2), hash(12), "BCRYPT", null)
      insertUser(uuid(1, 3), "a0000000-0000-0000-0000-000000000003", "twin", false)
      // one Mojang UUID on three accounts
      insertUser(uuid(2, 1), MOJANG_1, "Alpha", false)
      insertUser(uuid(2, 2), MOJANG_1, "Beta", true)
      insertCredentials(uuid(2, 2), hash(22), "BCRYPT", null)
      insertUser(uuid(2, 3), MOJANG_1, "Gamma", false)
      // a Mojang UUID and a name collide: the Mojang UUID is resolved first, then the name stays
      // with the account that is left
      insertUser(uuid(3, 1), MOJANG_P, "Other", false)
      insertUser(uuid(3, 2), MOJANG_P, "Clash", false)
      insertUser(uuid(3, 3), null, "clash", true)
      insertCredentials(uuid(3, 3), hash(33), "ARGON2", null)
      // credentials without an account
      insertCredentials(uuid(4, 1), hash(41), "BCRYPT", secret(1))
      // broken credentials
      insertUser(uuid(5, 1), null, "NoAlgoTwoFactor", true)
      insertCredentials(uuid(5, 1), hash(51), null, secret(2))
      insertUser(uuid(5, 2), null, "NoAlgo", true)
      insertCredentials(uuid(5, 2), hash(52), null, null)
      insertUser(uuid(5, 3), "a0000000-0000-0000-0000-000000000053", "AlgoOnly", true)
      insertCredentials(uuid(5, 3), null, "BCRYPT", secret(3))
      insertUser(uuid(5, 4), "a0000000-0000-0000-0000-000000000054", "EmptyPremium", true)
      insertCredentials(uuid(5, 4), null, null, null)
      insertUser(uuid(5, 5), null, "EmptyCracked", true)
      insertCredentials(uuid(5, 5), null, "ARGON2", null)
      // valid accounts
      insertUser(uuid(6, 1), null, "Valid", true)
      insertCredentials(uuid(6, 1), REAL_HASH, "BCRYPT", secret(4))
      insertUser(uuid(6, 2), "a0000000-0000-0000-0000-000000000062", "ValidPremium", false)
      insertUser(uuid(6, 3), null, "TwoFactorOnly", true)
      insertCredentials(uuid(6, 3), null, null, secret(5))
      // valid row, but nobody can log in to it
      insertUser(uuid(6, 4), null, "Locked", true)
    }
  }

  /**
   * The rows in [after] are [usersBefore] and [credentialsBefore] resolved: placeholders, cracked
   * accounts, removed and cleared credentials, and a byte-identical copy of every credentials row
   * that was touched. Accounts whose uuid is in [other] (seeded next to them) are left out.
   */
  fun assertResolved(
    after: SchemaFixtures,
    usersBefore: Map<String, UserRow>,
    credentialsBefore: Map<String?, CredentialsRow>,
    other: Set<String> = emptySet(),
  ) {
    val fixtures = after
    val users = fixtures.users() - other
    assertEquals(usersBefore.keys, users.keys)
    // the lowest uuid keeps the name, the others hold placeholders and keep their Mojang UUID
    assertEquals("Twin", users.getValue(uuid(1, 1)).username)
    assertEquals("~100000000000000", users.getValue(uuid(1, 2)).username)
    assertEquals("~100000000000000", users.getValue(uuid(1, 2)).usernameLowercase)
    assertEquals("~10000000000000000000000000000003", users.getValue(uuid(1, 3)).username)
    assertEquals("a0000000-0000-0000-0000-000000000003", users.getValue(uuid(1, 3)).mojangUuid)
    // the lowest uuid keeps the Mojang UUID, the others are cracked accounts with placeholders
    assertEquals(MOJANG_1, users.getValue(uuid(2, 1)).mojangUuid)
    assertEquals("Alpha", users.getValue(uuid(2, 1)).username)
    listOf(uuid(2, 2), uuid(2, 3), uuid(3, 2)).forEach {
      assertEquals(null, users.getValue(it).mojangUuid)
      assertTrue(users.getValue(it).credentialsRequired)
      assertTrue(users.getValue(it).username.startsWith("~"))
    }
    assertEquals("clash", users.getValue(uuid(3, 3)).username)
    assertEquals(MOJANG_P, users.getValue(uuid(3, 1)).mojangUuid)
    // a premium account whose credentials went logs in automatically
    assertFalse(users.getValue(uuid(5, 4)).credentialsRequired)
    // nothing else changed
    val changedUsers = setOf(uuid(1, 2), uuid(1, 3), uuid(2, 2), uuid(2, 3), uuid(3, 2), uuid(5, 4))
    usersBefore
      .filterKeys { it !in changedUsers }
      .forEach { (uuid, row) -> assertEquals(row, users[uuid]) }

    val credentials = fixtures.credentials() - other
    assertEquals(
      setOf(
        uuid(1, 1),
        uuid(1, 2),
        uuid(2, 2),
        uuid(3, 3),
        uuid(5, 1),
        uuid(5, 3),
        uuid(6, 1),
        uuid(6, 3),
      ),
      credentials.keys,
    )
    assertEquals(CredentialsRow(uuid(5, 1), null, null, secret(2)), credentials[uuid(5, 1)])
    assertEquals(CredentialsRow(uuid(5, 3), null, null, secret(3)), credentials[uuid(5, 3)])
    credentialsBefore
      .filterKeys {
        it !in setOf(uuid(4, 1), uuid(5, 1), uuid(5, 2), uuid(5, 3), uuid(5, 4), uuid(5, 5))
      }
      .forEach { (uuid, row) -> assertEquals(row, credentials[uuid]) }
    // every touched row, byte for byte as it was
    assertEquals(
      listOf(
        BackupRow(credentialsBefore.getValue(uuid(4, 1)), "orphan"),
        BackupRow(credentialsBefore.getValue(uuid(5, 1)), "password_without_algorithm"),
        BackupRow(credentialsBefore.getValue(uuid(5, 2)), "password_without_algorithm"),
        BackupRow(credentialsBefore.getValue(uuid(5, 3)), "algorithm_without_password"),
        BackupRow(credentialsBefore.getValue(uuid(5, 4)), "empty"),
        BackupRow(credentialsBefore.getValue(uuid(5, 5)), "empty"),
      ),
      fixtures.backupRows(),
    )
  }
}
