/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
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

package integration.auth

import com.google.inject.Inject
import extension.app.UsernameResolutionTestExtension
import fake.FakeProfileService
import java.util.UUID
import kotlin.test.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import pl.spcode.navauth.common.application.auth.username.PostUsernameResolutionState
import pl.spcode.navauth.common.application.auth.username.UsernameResFailureReason
import pl.spcode.navauth.common.application.auth.username.UsernameResResult
import pl.spcode.navauth.common.application.auth.username.UsernameResolutionService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.domain.auth.handshake.EncryptionType
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import utils.generateRandomString
import utils.invertCase

@ExtendWith(UsernameResolutionTestExtension::class)
class UsernameResolutionServiceIntegrationTests {

  @Inject private lateinit var fakeProfileService: FakeProfileService
  @Inject private lateinit var usernameResolutionService: UsernameResolutionService
  @Inject private lateinit var userService: UserService
  @Inject private lateinit var userRepository: UserRepository

  @BeforeEach
  fun setUp() {
    fakeProfileService.reset()
  }

  @Test
  fun `new premium user returns success premium encryption type`() {
    val username = Username(generateRandomString(10))
    fakeProfileService.addProfile(username, MojangProfile(MojangId(UUID.randomUUID()), username))

    val result = usernameResolutionService.resolveUsernameConflicts(username, null)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.NEW_ACCOUNT,
      ),
      result,
    )
  }

  @Test
  fun `new nonpremium user returns success none encryption type`() {
    val username = Username(generateRandomString(10))

    val result = usernameResolutionService.resolveUsernameConflicts(username, null)

    assertEquals(
      UsernameResResult.Success(EncryptionType.NONE, PostUsernameResolutionState.NEW_ACCOUNT),
      result,
    )
  }

  @Test
  fun `existing premium user same connection username returns success premium encryption`() {
    val username = Username(generateRandomString(10))
    val mojangId = MojangId(UUID.randomUUID())
    val userUuid = UserUuid(UUID.randomUUID())
    userRepository.insert(User.premium(userUuid, username, mojangId))
    fakeProfileService.addProfile(username, MojangProfile(mojangId, username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(username, existingUser)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.NO_CHANGE,
      ),
      result,
    )
  }

  @Test
  fun `existing nonpremium user same connection username returns success none encryption`() {
    val username = Username(generateRandomString(10))
    userRepository.insert(User.nonPremium(UserUuid(UUID.randomUUID()), username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(username, existingUser)

    assertEquals(
      UsernameResResult.Success(EncryptionType.NONE, PostUsernameResolutionState.NO_CHANGE),
      result,
    )
  }

  @Test
  fun `existing nonpremium user conflict with different case premium username returns failure`() {
    val username = Username(generateRandomString(10))
    val premiumUsername = Username(invertCase(username.value))
    val premiumProfile = MojangProfile(MojangId(UUID.randomUUID()), premiumUsername)
    fakeProfileService.addProfile(username, premiumProfile)
    userRepository.insert(User.nonPremium(UserUuid(UUID.randomUUID()), username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(username, existingUser)

    assertEquals(
      UsernameResResult.Failure(
        UsernameResFailureReason.NonPremiumWithPremiumConflict(premiumUsername.value)
      ),
      result,
    )
  }

  @Test
  fun `premium username with existing nonpremium user and same username returns success`() {
    val username = Username(generateRandomString(10))
    fakeProfileService.addProfile(username, MojangProfile(MojangId(UUID.randomUUID()), username))
    userRepository.insert(User.nonPremium(UserUuid(UUID.randomUUID()), username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(username, existingUser)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.NONE,
        PostUsernameResolutionState.NONPREMIUM_WITH_SAME_PREMIUM_NICKNAME,
      ),
      result,
    )
  }

  @Test
  fun `existing nonpremium user different connection username failure`() {
    val username = Username(generateRandomString(10))
    val connUsername = Username(generateRandomString(10))
    userRepository.insert(User.nonPremium(UserUuid(UUID.randomUUID()), username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(connUsername, existingUser)

    assertEquals(
      UsernameResResult.Failure(
        UsernameResFailureReason.NonPremiumUsernameNotIdentical(username.value)
      ),
      result,
    )
  }

  @Test
  fun `existing premium user different connection username failure`() {
    val username = Username(generateRandomString(10, withNumbers = false))
    val connUsername = Username(invertCase(username.value))
    val mojangId = MojangId(UUID.randomUUID())
    userRepository.insert(User.premium(UserUuid(UUID.randomUUID()), username, mojangId))
    fakeProfileService.addProfile(username, MojangProfile(mojangId, username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(connUsername, existingUser)

    assertEquals(
      UsernameResResult.Failure(
        UsernameResFailureReason.PremiumUsernameNotIdentical(username.value)
      ),
      result,
    )
  }

  @Test
  fun `migrates successfully with existing premium user and different mojang username`() {
    val mojangId = MojangId(UUID.randomUUID())
    val existingUsername = Username(generateRandomString(10))
    val newUsername = Username(generateRandomString(10))
    userRepository.insert(User.premium(UserUuid(UUID.randomUUID()), existingUsername, mojangId))
    fakeProfileService.addProfile(newUsername, MojangProfile(mojangId, newUsername))

    val result = usernameResolutionService.resolveUsernameConflicts(newUsername, null)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
      ),
      result,
    )
  }

  @Test
  fun `migrates successfully with existing premium user and different letter case mojang username`() {
    val mojangId = MojangId(UUID.randomUUID())
    val existingUsername = Username(generateRandomString(10))
    val newUsername = Username(invertCase(existingUsername.value))
    userRepository.insert(User.premium(UserUuid(UUID.randomUUID()), existingUsername, mojangId))
    fakeProfileService.addProfile(newUsername, MojangProfile(mojangId, newUsername))

    val result = usernameResolutionService.resolveUsernameConflicts(newUsername, null)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
      ),
      result,
    )
  }

  @Test
  fun `existing nonpremium user with premium player who renamed to same name`() {
    val nonPremiumUuid = UserUuid(UUID.randomUUID())
    val username = Username(generateRandomString(10))
    fakeProfileService.addProfile(username, MojangProfile(MojangId(UUID.randomUUID()), username))
    userRepository.insert(User.nonPremium(nonPremiumUuid, username))

    val existingUser = userService.findUserByUsernameIgnoreCase(username.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(username, existingUser)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.NONE,
        PostUsernameResolutionState.NONPREMIUM_WITH_SAME_PREMIUM_NICKNAME,
      ),
      result,
    )
  }

  @Test
  fun `existing premium user with different case mojang username found by case-insensitive lookup migrates successfully`() {
    val mojangId = MojangId(UUID.randomUUID())
    val existingUsername = Username(generateRandomString(10))
    val newUsername = Username(invertCase(existingUsername.value))
    userRepository.insert(User.premium(UserUuid(UUID.randomUUID()), existingUsername, mojangId))
    fakeProfileService.addProfile(newUsername, MojangProfile(mojangId, newUsername))

    val existingUser = userService.findUserByUsernameIgnoreCase(newUsername.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(newUsername, existingUser)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
      ),
      result,
    )
  }

  @Test
  fun `a shared answer never renames an account, the APIs are asked again first`() {
    // Another proxy cached "NewName is account A" in Redis; Mojang now says NewName is account B.
    val accountA = MojangId(UUID.randomUUID())
    val oldName = Username(generateRandomString(10))
    val newName = Username(generateRandomString(10))
    val stored = User.premium(UserUuid(UUID.randomUUID()), oldName, accountA)
    userRepository.insert(stored)
    fakeProfileService.addSharedAnswer(newName, MojangProfile(accountA, newName))
    val accountB = MojangProfile(MojangId(UUID.randomUUID()), newName)
    fakeProfileService.addProfile(accountB)

    val result = usernameResolutionService.resolveUsernameConflicts(newName, null)

    // account B is a new premium player; account A keeps its name
    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.NEW_ACCOUNT,
      ),
      result,
    )
    assertEquals(1, fakeProfileService.trustedLookups)
    assertEquals(oldName, userService.findUserByUuid(stored.uuid)!!.username)
  }

  @Test
  fun `a shared answer the APIs confirm renames the account and forgets its old name`() {
    val mojangId = MojangId(UUID.randomUUID())
    val oldName = Username(generateRandomString(10))
    val newName = Username(generateRandomString(10))
    val stored = User.premium(UserUuid(UUID.randomUUID()), oldName, mojangId)
    userRepository.insert(stored)
    fakeProfileService.addSharedAnswer(newName, MojangProfile(mojangId, newName))
    fakeProfileService.addProfile(MojangProfile(mojangId, newName))

    val result = usernameResolutionService.resolveUsernameConflicts(newName, null)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
      ),
      result,
    )
    assertEquals(1, fakeProfileService.trustedLookups)
    assertEquals(newName, userService.findUserByUuid(stored.uuid)!!.username)
    assertEquals(listOf(oldName), fakeProfileService.forgotten)
  }

  @Test
  fun `a shared answer that renames nothing needs no second lookup`() {
    val username = Username(generateRandomString(10))
    fakeProfileService.addSharedAnswer(
      username,
      MojangProfile(MojangId(UUID.randomUUID()), username),
    )

    val result = usernameResolutionService.resolveUsernameConflicts(username, null)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.NEW_ACCOUNT,
      ),
      result,
    )
    assertEquals(0, fakeProfileService.trustedLookups)
  }

  @Test
  fun `a shared answer of a letter case change is confirmed before the rename`() {
    val mojangId = MojangId(UUID.randomUUID())
    val storedName = Username(generateRandomString(10))
    val newCase = Username(invertCase(storedName.value))
    userRepository.insert(User.premium(UserUuid(UUID.randomUUID()), storedName, mojangId))
    fakeProfileService.addSharedAnswer(newCase, MojangProfile(mojangId, newCase))
    // the APIs still know the stored spelling
    fakeProfileService.addProfile(MojangProfile(mojangId, storedName))

    val existing = userService.findUserByUsernameIgnoreCase(newCase.value)!!
    val result = usernameResolutionService.resolveUsernameConflicts(storedName, existing)

    assertEquals(
      UsernameResResult.Success(
        EncryptionType.ENFORCE_PREMIUM,
        PostUsernameResolutionState.NO_CHANGE,
      ),
      result,
    )
    assertEquals(storedName, userService.findUserByUuid(existing.uuid)!!.username)
  }

  @Test
  fun `the APIs failing on the confirming lookup deny the join and rename nothing`() {
    val mojangId = MojangId(UUID.randomUUID())
    val oldName = Username(generateRandomString(10))
    val newName = Username(generateRandomString(10))
    val stored = User.premium(UserUuid(UUID.randomUUID()), oldName, mojangId)
    userRepository.insert(stored)
    fakeProfileService.addSharedAnswer(newName, MojangProfile(mojangId, newName))
    fakeProfileService.failing = true

    val result = usernameResolutionService.resolveUsernameConflicts(newName, null)

    assertEquals(UsernameResResult.Failure(UsernameResFailureReason.ProfileAPIFailure), result)
    assertEquals(oldName, userService.findUserByUuid(stored.uuid)!!.username)
  }
}
