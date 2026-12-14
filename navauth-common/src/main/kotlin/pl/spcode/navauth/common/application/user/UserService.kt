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

package pl.spcode.navauth.common.application.user

import com.google.inject.Inject
import com.google.inject.Singleton
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.api.event.NavAuthEventBus
import pl.spcode.navauth.api.event.user.UserNonPremiumMigrationEvent
import pl.spcode.navauth.api.event.user.UserPremiumMigrationEvent
import pl.spcode.navauth.api.event.user.UserUsernameMigrationEvent
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.application.mojang.ProfileService
import pl.spcode.navauth.common.domain.common.CachedRead
import pl.spcode.navauth.common.domain.common.TransactionService
import pl.spcode.navauth.common.domain.credentials.TOTPSecret
import pl.spcode.navauth.common.domain.credentials.UserCredentials
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserRepository
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal
import pl.spcode.navauth.common.infra.crypto.HashedPassword

@Singleton
class UserService
@Inject
constructor(
  val userRepository: UserRepository,
  val userCredentialsService: UserCredentialsService,
  val profileService: ProfileService,
  val txService: TransactionService,
  val eventBus: NavAuthEventBus,
) {

  private val logger: Logger = LoggerFactory.getLogger(UserService::class.java)

  fun findUserByExactUsername(username: String): User? {
    return userRepository.findByExactUsername(username)
  }

  fun findUserByUsernameIgnoreCase(username: String): User? {
    return userRepository.findByUsernameIgnoreCase(username)
  }

  fun findUserByUuid(uuid: UserUuid): User? {
    return userRepository.findByUserUuid(uuid)
  }

  fun findUserByMojangUuid(uuid: MojangId): User? {
    return userRepository.findByMojangUuid(uuid)
  }

  /**
   * Like [findUserByUsernameIgnoreCase], but may answer from the proxy's read cache: for reads no
   * security decision rests on, or whose decision is checked against the database later
   * ([CachedRead.fromCache]).
   */
  fun findUserByUsernameIgnoreCaseCached(username: String): CachedRead<User?> {
    return userRepository.findByUsernameIgnoreCaseCached(username)
  }

  /** Like [findUserByUuid], but may answer from the proxy's read cache (see above). */
  fun findUserByUuidCached(uuid: UserUuid): CachedRead<User?> {
    return userRepository.findByUserUuidCached(uuid)
  }

  /** Drops this proxy's cached copy of [user], which turned out to be outdated. */
  fun forgetCachedCopy(user: User) {
    userRepository.forgetCached(user)
  }

  /**
   * Stores a new non-premium user with its first credentials. Never changes an existing account.
   *
   * @throws UsernameAlreadyTakenException if an account already has the user's uuid or its username
   *   in any letter case
   */
  fun createAndStoreUserWithNewCredentials(user: User, password: HashedPassword) {
    require(user.credentialsRequired) { "cannot store user without credentials required property" }

    txService.inTransaction {
      if (userRepository.findByUserUuid(user.uuid) != null) {
        throw UsernameAlreadyTakenException("uuid ${user.uuid.value} already belongs to a user")
      }
      if (userRepository.findByUsernameIgnoreCase(user.username.value) != null) {
        throw UsernameAlreadyTakenException("username ${user.username.value} is already taken")
      }
      userRepository.insert(user)
      userCredentialsService.storeNewUserCredentials(
        user,
        UserCredentials.create(user, password, null),
      )
    }
  }

  /**
   * Stores a new premium user; fails when a user with the same uuid exists, which stays unchanged.
   */
  fun storePremiumUser(user: User) {
    require(user.isPremium) { "cannot store non-premium user" }

    userRepository.insert(user)
  }

  private fun deleteUserCredentialsUpdateUserNoTx(user: User): User {
    val user = user.withCredentialsRequired(false)
    userRepository.update(user)
    userCredentialsService.deleteUserCredentials(user)
    return user
  }

  /**
   * Migrates a non-premium user account to a premium account using the provided Mojang ID. This
   * updates the user's data and ensures proper handling of authentication credentials.
   *
   * @param user The non-premium user to be migrated to a premium account.
   * @param mojangId The Mojang ID associated with the premium account to link to the user.
   * @return The updated user with premium account status.
   */
  fun migrateToPremium(user: User, mojangId: MojangId): User {
    val user = txService.inTransaction {
      val credentials = userCredentialsService.findCredentials(user)!!
      // require credentials only if there's 2FA enabled
      val requireCredentials = credentials.isTwoFactorEnabled
      val premiumUser = User.premium(user.uuid, user.username, mojangId, requireCredentials)

      userRepository.update(premiumUser)
      if (requireCredentials) {
        val newCredentials = credentials.withoutPassword()
        userCredentialsService.storeUserCredentials(premiumUser, newCredentials)
      } else {
        userCredentialsService.deleteUserCredentials(premiumUser)
      }

      return@inTransaction premiumUser
    }

    eventBus as NavAuthEventBusInternal
    eventBus.post(UserPremiumMigrationEvent(user.toAuthUser()))

    return user
  }

  /**
   * Migrates a premium user to a non-premium user with updated credentials. This operation ensures
   * the user has the required credentials and updates the user's information in a transactional
   * context.
   *
   * @param user The user to be migrated, which must be a premium user.
   * @param newPassword The new hashed password to set for the user.
   * @return The updated user with non-premium status and required credentials.
   * @throws IllegalArgumentException if the user is already a premium user.
   */
  fun migrateToNonPremium(user: User, newPassword: HashedPassword): User {
    require(user.isPremium) { "cannot migrate non-premium user to non-premium" }

    val user = txService.inTransaction {
      // make sure the user has credentials required
      val nonPremiumUser = user.toNonPremium()
      userRepository.update(nonPremiumUser)

      val newCredentials =
        userCredentialsService.findCredentials(nonPremiumUser)?.withNewPassword(newPassword)
          ?: UserCredentials.create(nonPremiumUser, newPassword, null)
      userCredentialsService.storeUserCredentials(nonPremiumUser, newCredentials)

      return@inTransaction nonPremiumUser
    }

    eventBus as NavAuthEventBusInternal
    eventBus.post(UserNonPremiumMigrationEvent(user.toAuthUser()))

    return user
  }

  /**
   * Updates the username of a given user to a new username, ensuring the change is performed within
   * a transactional context and verifying that the new username is not already in use.
   *
   * @param user The user whose username is being updated.
   * @param newUsername The new username to be assigned to the user.
   * @return The updated user with the new username.
   * @throws UsernameAlreadyTakenException if another user already takes the new username.
   * @throws IllegalArgumentException if the new username is the same as the existing username.
   */
  fun migrateUsername(user: User, newUsername: Username): User {
    val oldUsername = user.username
    val user = txService.inTransaction {
      return@inTransaction migrateUsernameNoTx(user, newUsername)
    }

    eventBus as NavAuthEventBusInternal
    eventBus.post(UserUsernameMigrationEvent(user.toAuthUser(), oldUsername.value))

    return user
  }

  /**
   * Migrates a non-premium user's data to a new username. This operation is performed within a
   * transactional context and ensures that the new username is not associated with a premium user
   * and is available for use.
   *
   * @param user The non-premium user whose data will be migrated.
   * @param newUsername The new username to assign to the user.
   * @return The updated user with the new username.
   * @throws UsernameAlreadyTakenException if another user already takes the new username.
   * @throws IllegalArgumentException If the user is a premium user, or the new username belongs to
   *   a premium profile.
   */
  fun migrateData(user: User, newUsername: Username): User {
    require(!user.isPremium) { "cannot migrate premium user data" }

    profileService.fetchProfileInfo(newUsername)?.let {
      throw IllegalArgumentException("cannot migrate to premium username")
    }

    return txService.inTransaction {
      return@inTransaction migrateUsernameNoTx(user, newUsername)
    }
  }

  /**
   * Updates the username of the given user to a new username without a transactional context. This
   * method checks if the new username conflicts with other existing usernames and ensures it is
   * different from the user's current username.
   *
   * @param user The user whose username is being updated.
   * @param newUsername The new username to be assigned to the user.
   * @return The updated user with the new username.
   * @throws UsernameAlreadyTakenException if another user already takes the new username.
   * @throws IllegalArgumentException if the new username is the same as the existing username.
   * @throws UserChangedException if the account in the database is no longer [user] (an outdated
   *   copy); nothing is written
   */
  private fun migrateUsernameNoTx(user: User, newUsername: Username): User {
    if (user.username == newUsername) throw IllegalArgumentException("username cannot be the same")

    // [user] may be a cached copy: the rename was decided on its name and premium state
    val current = userRepository.findByUserUuid(user.uuid)
    if (current != user) {
      userRepository.forgetCached(user)
      throw UserChangedException("user ${user.uuid} changed since it was read")
    }

    val conflictingUser = userRepository.findByUsernameIgnoreCase(newUsername.value)
    if (conflictingUser != null && conflictingUser.uuid != user.uuid)
      throw UsernameAlreadyTakenException("username already taken")

    val newUser = user.withNewUsername(newUsername)
    userRepository.update(newUser)
    return newUser
  }

  fun enableTwoFactorAuth(user: User, totpSecret: TOTPSecret) {
    txService.inTransaction {
      val credentials =
        userCredentialsService.findCredentials(user)
          ?: UserCredentials.create(user, null, totpSecret)

      val userWithCredentials =
        if (!user.credentialsRequired) {
          val user = user.withCredentialsRequired()
          userRepository.update(user)
          user
        } else {
          user
        }

      val newCredentials = credentials.withTotpSecret(totpSecret)
      userCredentialsService.storeUserCredentials(userWithCredentials, newCredentials)
    }
  }

  /**
   * A premium account never keeps a password: `/premium` removes it, but imports from other login
   * plugins could leave one behind together with `credentialsRequired`, so the player was asked to
   * `/login`. Call it only after Mojang verified that the connection is the account's owner. The
   * password is dropped, a 2FA secret stays, and the account as it is now is returned.
   */
  fun removeLeftoverPremiumPassword(user: User): User {
    if (!user.isPremium || !user.credentialsRequired) return user

    return txService.inTransaction {
      val credentials = userCredentialsService.findCredentials(user)
      when {
        credentials == null -> {
          val repaired = user.withCredentialsRequired(false)
          userRepository.update(repaired)
          repaired
        }
        !credentials.isPasswordRequired -> user
        credentials.isTwoFactorEnabled -> {
          userCredentialsService.storeUserCredentials(user, credentials.withoutPassword())
          logger.info("Removed a leftover password from premium account {} (2FA kept)", user.uuid)
          user
        }
        else -> {
          logger.info("Removed a leftover password from premium account {}", user.uuid)
          deleteUserCredentialsUpdateUserNoTx(user)
        }
      }
    }
  }

  fun disableTwoFactorAuth(user: User) {
    txService.inTransaction {
      val credentials = userCredentialsService.findCredentials(user)!!
      if (credentials.isPasswordRequired) {
        val newCredentials = credentials.withoutTotpSecret()
        userCredentialsService.storeUserCredentials(user, newCredentials)
      } else {
        // a cracked account always needs credentials: deleting its only row would lock it out
        check(user.isPremium) { "cannot disable 2FA of a non-premium account without a password" }
        deleteUserCredentialsUpdateUserNoTx(user)
      }
    }
  }
}
