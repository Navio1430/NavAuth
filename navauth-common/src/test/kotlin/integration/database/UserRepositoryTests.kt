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

import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import pl.spcode.navauth.common.application.user.MojangAccountAlreadyLinkedException
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.database.DatabaseDriverType

abstract class UserRepositoryTests : AbstractRepositoryIntegrationTest() {

  @Test
  fun `insert then find user by uuid`() {
    val user =
      User.premium(
        id = UserUuid(UUID.randomUUID()),
        username = Username("Alice"),
        mojangUuid = MojangId(UUID.randomUUID()),
        requiresCredentials = true,
      )

    users.insert(user)

    val found = users.findByUserUuid(user.uuid)
    assertNotNull(found)
    assertEquals(user, found)
  }

  @Test
  fun `find user by case-insensitive username`() {
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("MixedCase"))

    users.insert(user)

    val found = users.findByUsernameIgnoreCase("mixedcase")
    assertNotNull(found)
    assertEquals(user.uuid, found.uuid)
  }

  @Test
  fun `find non-existent user by username returns null`() {
    assertNull(users.findByExactUsername("nobody"))
  }

  @Test
  fun `find premium user by mojang uuid`() {
    val mojangId = MojangId(UUID.randomUUID())
    val user =
      User.premium(
        UserUuid(UUID.randomUUID()),
        Username("Notch"),
        mojangId,
        requiresCredentials = false,
      )

    users.insert(user)

    val found = users.findByMojangUuid(mojangId)
    assertNotNull(found)
    assertEquals(user.uuid, found.uuid)
  }

  @Test
  fun `update changes the account with the same uuid and nothing else`() {
    val id = UserUuid(UUID.randomUUID())
    val other = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Other"))
    users.insert(User.nonPremium(id, Username("First")))
    users.insert(other)

    users.update(User.premium(id, Username("Second"), MojangId(UUID.randomUUID())))

    val found = users.findByUserUuid(id)
    assertNotNull(found)
    assertEquals(Username("Second"), found.username)
    assertEquals(true, found.isPremium)
    assertNull(users.findByUsernameIgnoreCase("first"))
    assertEquals(other, users.findByUserUuid(other.uuid))
  }

  @Test
  fun `update with unchanged values succeeds`() {
    // MySQL/MariaDB report changed rows unless the driver counts matched ones
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Same"))
    users.insert(user)

    users.update(user)

    assertEquals(user, users.findByUserUuid(user.uuid))
  }

  @Test
  fun `update of an account that does not exist fails and creates nothing`() {
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Ghost"))

    assertFailsWith<IllegalStateException> { users.update(user) }

    assertNull(users.findByUserUuid(user.uuid))
    assertNull(users.findByUsernameIgnoreCase("ghost"))
  }

  @Test
  fun `a second account for a name in another letter case is refused, the first stays`() {
    val first = User.nonPremium(UserUuid(UUID.randomUUID()), Username("Twin"))
    users.insert(first)

    assertFailsWith<UsernameAlreadyTakenException> {
      users.insert(User.nonPremium(UserUuid(UUID.randomUUID()), Username("TWIN")))
    }

    assertEquals(first, users.findByUsernameIgnoreCase("twin"))
    assertEquals(first, users.findByExactUsername("Twin"))
    assertNull(users.findByExactUsername("TWIN"))
  }

  @Test
  fun `a second account for a Mojang UUID is refused, the first stays`() {
    val mojangId = MojangId(UUID.randomUUID())
    val first = User.premium(UserUuid(UUID.randomUUID()), Username("First"), mojangId)
    users.insert(first)

    assertFailsWith<MojangAccountAlreadyLinkedException> {
      users.insert(User.premium(UserUuid(UUID.randomUUID()), Username("Second"), mojangId))
    }

    assertEquals(first, users.findByMojangUuid(mojangId))
    assertNull(users.findByUsernameIgnoreCase("second"))
  }

  @Test
  fun `a name another connection takes after the check is refused as taken, in a transaction`() {
    // SQLite has one writer: no other connection commits while this transaction reads
    assumeTrue(backend.driverType != DatabaseDriverType.SQLITE)
    val winner = UUID.randomUUID()
    val mojangId = MojangId(UUID.randomUUID())

    assertFailsWith<UsernameAlreadyTakenException> {
      transaction(database) {
        // the check; on MySQL/MariaDB it also fixes this transaction's snapshot
        assertNull(users.findByUsernameIgnoreCase("racer"))
        fixtures.insertUser(winner, null, "racer", true)
        users.insert(User.nonPremium(UserUuid(UUID.randomUUID()), Username("Racer")))
      }
    }
    assertFailsWith<MojangAccountAlreadyLinkedException> {
      transaction(database) {
        assertNull(users.findByMojangUuid(mojangId))
        fixtures.insertUser(UUID.randomUUID(), mojangId.value, "Winner", false)
        users.insert(User.premium(UserUuid(UUID.randomUUID()), Username("Loser"), mojangId))
      }
    }

    assertEquals(winner, users.findByUsernameIgnoreCase("racer")?.uuid?.value)
    assertEquals("Winner", users.findByMojangUuid(mojangId)?.username?.value)
    assertNull(users.findByUsernameIgnoreCase("loser"))
  }

  @Test
  fun `cracked accounts keep a null mojang uuid`() {
    val user = User.nonPremium(UserUuid(UUID.randomUUID()), Username("NoMojang"))
    users.insert(user)

    assertNull(users.findByUserUuid(user.uuid)?.mojangUuid)
  }
}
