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

package integration.cache

import com.google.inject.Inject
import extension.app.UsernameResolutionTestExtension
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.user.UserChangedException
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.command.exception.UserResolveException
import pl.spcode.navauth.common.command.user.UserArgumentResolver
import pl.spcode.navauth.common.command.user.UsernameOrUuidRaw
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.crypto.TOTP2FA
import pl.spcode.navauth.common.infra.persistence.impl.credentials.UserCredentialsRepositoryImpl
import pl.spcode.navauth.common.infra.persistence.impl.user.UserRepositoryImpl
import utils.generateRandomString

/**
 * With a cached copy that the database no longer matches (changed behind the cache, as another
 * proxy without Redis does), every read a security decision rests on still gets the database row.
 */
@ExtendWith(UsernameResolutionTestExtension::class)
class CacheSecurityBypassTests {

  @Inject private lateinit var userService: UserService
  @Inject private lateinit var credentialsService: UserCredentialsService
  @Inject private lateinit var resolver: UserArgumentResolver
  @Inject private lateinit var usersBehindTheCache: UserRepositoryImpl
  @Inject private lateinit var credentialsBehindTheCache: UserCredentialsRepositoryImpl

  private fun cracked(): User {
    val user =
      User.nonPremium(UserUuid(UUID.randomUUID()), Username("P" + generateRandomString(10)))
    usersBehindTheCache.insert(user)
    return user
  }

  private fun hash(user: User, password: String) =
    credentialsService.enqueueHashPassword(password, user.uuid.value).get(30, TimeUnit.SECONDS)

  private fun verify(user: User, password: String): Boolean {
    val credentials = assertNotNull(credentialsService.findCredentials(user))
    return credentialsService
      .enqueueVerifyPassword(credentials, password, user.uuid.value)
      .get(30, TimeUnit.SECONDS)
  }

  @Test
  fun `the login password check uses the password changed elsewhere`() {
    val user = cracked()
    credentialsBehindTheCache.insert(UserCredentials.create(user, hash(user, "oldpassword1"), null))
    assertNotNull(credentialsService.findCredentialsSummaryCached(user))
    credentialsBehindTheCache.save(UserCredentials.create(user, hash(user, "newpassword1"), null))

    assertFalse(verify(user, "oldpassword1"))
    assertTrue(verify(user, "newpassword1"))
  }

  @Test
  fun `2FA disabled elsewhere is not asked, enabled elsewhere is`() {
    val user = cracked()
    val secret: TOTPSecret = TOTP2FA().generateSecret()
    credentialsBehindTheCache.insert(UserCredentials.create(user, hash(user, "password1"), secret))
    assertTrue(credentialsService.findCredentialsSummaryCached(user)!!.isTwoFactorEnabled)

    credentialsBehindTheCache.save(UserCredentials.create(user, hash(user, "password1"), null))
    // the cached copy still has 2FA; the login reads the database
    assertTrue(credentialsService.findCredentialsSummaryCached(user)!!.isTwoFactorEnabled)
    assertFalse(credentialsService.findCredentials(user)!!.isTwoFactorEnabled)

    val other = cracked()
    credentialsBehindTheCache.insert(UserCredentials.create(other, hash(other, "password1"), null))
    assertFalse(credentialsService.findCredentialsSummaryCached(other)!!.isTwoFactorEnabled)
    credentialsBehindTheCache.save(UserCredentials.create(other, hash(other, "password1"), secret))
    assertTrue(credentialsService.findCredentials(other)!!.isTwoFactorEnabled)
  }

  @Test
  fun `account commands and switches see the premium state set elsewhere`() {
    val user = cracked()
    userService.findUserByUsernameIgnoreCaseCached(user.username.value)
    userService.findUserByUuidCached(user.uuid)
    val premium = User.premium(user.uuid, user.username, MojangId(UUID.randomUUID()))
    usersBehindTheCache.update(premium)

    assertEquals(premium, userService.findUserByUsernameIgnoreCase(user.username.value))
    assertEquals(premium, userService.findUserByUuid(user.uuid))
    assertEquals(premium, resolver.resolve(UsernameOrUuidRaw(user.username.value)))
    assertEquals(premium, resolver.resolve(UsernameOrUuidRaw(user.uuid.toString())))
  }

  @Test
  fun `a name freed or taken elsewhere is seen by registration and renames`() {
    val user = cracked()
    val oldName = user.username.value
    userService.findUserByUsernameIgnoreCaseCached(oldName)
    val renamed = user.withNewUsername(Username("P" + generateRandomString(10)))
    usersBehindTheCache.update(renamed)

    assertNull(userService.findUserByUsernameIgnoreCase(oldName))
    assertFailsWith<UserResolveException.UsernameNotFound> {
      resolver.resolve(UsernameOrUuidRaw(oldName))
    }
    assertEquals(renamed, userService.findUserByUsernameIgnoreCase(renamed.username.value))
  }

  @Test
  fun `a PreLogin rename on an outdated copy writes nothing`() {
    val user = cracked()
    val copy =
      assertNotNull(userService.findUserByUsernameIgnoreCaseCached(user.username.value).value)
    val switched = User.premium(user.uuid, user.username, MojangId(UUID.randomUUID()))
    usersBehindTheCache.update(switched)

    assertFailsWith<UserChangedException> {
      userService.migrateUsername(copy, Username("P" + generateRandomString(10)))
    }
    assertEquals(switched, usersBehindTheCache.findByUserUuid(user.uuid))
  }
}
