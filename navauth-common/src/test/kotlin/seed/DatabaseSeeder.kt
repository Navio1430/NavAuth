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

package seed

import integration.database.SchemaFixtures
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import pl.spcode.navauth.common.application.credentials.CredentialsHasherFactory
import pl.spcode.navauth.common.config.PasswordsConfig
import pl.spcode.navauth.common.infra.crypto.PasswordHash

/**
 * Writes [SeedAccount]s as rows of `navauth_users` and `navauth_credentials` (the tables of every
 * release since 0.3.0), and checks afterwards that an upgrade or an import kept every one of them.
 */
object DatabaseSeeder {

  /** Inserts [accounts] with plain SQL, as an older release stored them. */
  fun seed(fixtures: SchemaFixtures, accounts: List<SeedAccount>) {
    fixtures.connection { conn ->
      val q = conn.metaData.identifierQuoteString.trim()
      conn.autoCommit = false
      conn
        .prepareStatement(
          "INSERT INTO ${q}navauth_users$q (${q}uuid$q, ${q}mojang_uuid$q, ${q}username$q, " +
            "${q}username_lowercase$q, ${q}credentials_required$q) VALUES (?, ?, ?, ?, ?)"
        )
        .use { stmt ->
          accounts.forEach {
            stmt.setString(1, it.uuid.toString())
            stmt.setString(2, it.mojangUuid?.toString())
            stmt.setString(3, it.username)
            stmt.setString(4, it.username.lowercase())
            stmt.setBoolean(5, it.credentialsRequired)
            stmt.addBatch()
          }
          stmt.executeBatch()
        }
      conn
        .prepareStatement(
          "INSERT INTO ${q}navauth_credentials$q (${q}uuid$q, ${q}passwordHash$q, ${q}algo$q, " +
            "${q}twoFactorSecret$q) VALUES (?, ?, ?, ?)"
        )
        .use { stmt ->
          accounts
            .filter { it.hasCredentials }
            .forEach {
              stmt.setString(1, it.uuid.toString())
              stmt.setString(2, it.passwordHash)
              stmt.setString(3, it.algo?.name)
              stmt.setString(4, it.twoFactorSecret)
              stmt.addBatch()
            }
          stmt.executeBatch()
        }
      conn.commit()
      conn.autoCommit = true
    }
  }

  /**
   * Every account of [accounts] is still in [fixtures] as it was written: uuid, Mojang UUID, name,
   * `credentials_required` and a byte-identical credentials row, and each stored password still
   * verifies with NavAuth's own hashers. Other rows may exist next to them.
   */
  fun assertIntact(fixtures: SchemaFixtures, accounts: List<SeedAccount>) {
    val users = fixtures.users()
    val credentials = fixtures.credentials()
    accounts.forEach { account ->
      val uuid = account.uuid.toString()
      val user = users[uuid] ?: throw AssertionError("account ${account.username} is gone")
      assertEquals(account.username, user.username, "name of $uuid")
      assertEquals(account.username.lowercase(), user.usernameLowercase, "lower-case name of $uuid")
      assertEquals(account.mojangUuid?.toString(), user.mojangUuid, "Mojang UUID of $uuid")
      assertEquals(account.credentialsRequired, user.credentialsRequired, "login type of $uuid")
      val row = credentials[uuid]
      if (!account.hasCredentials) {
        assertEquals(null, row, "credentials of $uuid")
      } else {
        requireNotNull(row) { "credentials of ${account.username} are gone" }
        assertEquals(account.passwordHash, row.passwordHash, "hash of $uuid")
        assertEquals(account.algo?.name, row.algo, "algorithm of $uuid")
        assertEquals(account.twoFactorSecret, row.twoFactorSecret, "2FA secret of $uuid")
      }
    }
    assertPasswordsVerify(accounts)
  }

  /** One check per distinct hash: the stored hash of each account still accepts its password. */
  fun assertPasswordsVerify(accounts: List<SeedAccount>) {
    val factory = CredentialsHasherFactory(PasswordsConfig())
    accounts
      .filter { it.passwordHash != null }
      .distinctBy { it.passwordHash }
      .forEach {
        val hasher = factory.createHasher(requireNotNull(it.algo))
        assertTrue(
          hasher.verify(requireNotNull(it.password), PasswordHash(it.passwordHash!!)),
          "${it.algo} password of ${it.username} no longer verifies",
        )
      }
  }
}
