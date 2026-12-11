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

package pl.spcode.navauth.common.application.auth.username

import com.google.inject.Inject
import pl.spcode.navauth.common.application.mojang.ProfileApiFetchException
import pl.spcode.navauth.common.application.mojang.ProfileService
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.user.UsernameAlreadyTakenException
import pl.spcode.navauth.common.domain.auth.handshake.EncryptionType
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.Username

class UsernameResolutionService
@Inject
constructor(private val userService: UserService, private val profileService: ProfileService) {

  fun resolveUsernameConflicts(
    connUsername: Username,
    existingUserIgnoreCase: User?,
  ): UsernameResResult {
    val lookup =
      try {
        profileService.lookupProfile(connUsername, useNotFoundCache = true)
      } catch (e: ProfileApiFetchException) {
        return failure(UsernameResFailureReason.ProfileAPIFailure)
      }
    resolve(connUsername, existingUserIgnoreCase, lookup.profile, lookup.trustedForRename)?.let {
      return it
    }

    // The answer would rename an account, but another proxy shared it through Redis: renames need
    // an answer this proxy got from a profile API itself, or one Mojang's session server confirmed.
    val trusted =
      try {
        profileService.lookupProfile(connUsername, useNotFoundCache = false, sharedAnswers = false)
      } catch (e: ProfileApiFetchException) {
        return failure(UsernameResFailureReason.ProfileAPIFailure)
      }
    return checkNotNull(resolve(connUsername, existingUserIgnoreCase, trusted.profile, true))
  }

  /** @return null when the answer would rename an account but [renameAllowed] is false */
  private fun resolve(
    connUsername: Username,
    existingUserIgnoreCase: User?,
    correspondingPremiumProfile: MojangProfile?,
    renameAllowed: Boolean,
  ): UsernameResResult? {
    val isPremiumNickname = correspondingPremiumProfile != null

    // A premium account belongs to its Mojang UUID, not to its name. When Mojang reports this name
    // under another UUID, the stored owner renamed and another account claimed the name. That
    // account must never get the stored identity (UUID, permissions, data), and the stored account
    // must not be renamed to its spelling either. The name is freed when the stored owner joins
    // with their new name (the Mojang UUID lookup below renames the stored account).
    if (
      existingUserIgnoreCase != null &&
        existingUserIgnoreCase.isPremium &&
        isPremiumNickname &&
        existingUserIgnoreCase.mojangUuid != correspondingPremiumProfile.uuid
    ) {
      return failure(
        UsernameResFailureReason.PremiumUsernameOwnedByAnotherAccount(
          existingUserIgnoreCase.username.value
        )
      )
    }

    // check if the user changed their nickname (does not check letter cases)
    if (existingUserIgnoreCase == null && isPremiumNickname) {
      val userByMojangUuid = userService.findUserByMojangUuid(correspondingPremiumProfile.uuid)
      if (userByMojangUuid != null) {
        if (!renameAllowed) return null
        // user with the same mojang uuid exists, but with different nickname
        try {
          userService.migrateUsername(userByMojangUuid, correspondingPremiumProfile.name)
          // The account's old name now belongs to someone else on Mojang, or to nobody: a cached
          // answer naming this account under it would rename the account back.
          if (
            !userByMojangUuid.username.value.equals(correspondingPremiumProfile.name.value, true)
          ) {
            profileService.forget(userByMojangUuid.username)
          }
        } catch (e: UsernameAlreadyTakenException) {
          return failure(
            UsernameResFailureReason.UsernameMigrationFailedUsernameAlreadyTaken(
              correspondingPremiumProfile.name.value
            )
          )
        }
        if (connUsername != correspondingPremiumProfile.name) {
          return failure(
            UsernameResFailureReason.PremiumUsernameNotIdentical(
              correspondingPremiumProfile.name.value
            )
          )
        }
        return success(
          EncryptionType.ENFORCE_PREMIUM,
          PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
        )
      }
    }

    if (existingUserIgnoreCase != null && existingUserIgnoreCase.isPremium && isPremiumNickname) {
      // check if the letter case changed
      if (
        correspondingPremiumProfile.name != existingUserIgnoreCase.username &&
          correspondingPremiumProfile.name.value.equals(existingUserIgnoreCase.username.value, true)
      ) {
        if (!renameAllowed) return null
        userService.migrateUsername(existingUserIgnoreCase, correspondingPremiumProfile.name)
        return success(
          EncryptionType.ENFORCE_PREMIUM,
          PostUsernameResolutionState.PREMIUM_USERNAME_MIGRATED,
        )
      }
    }

    if (existingUserIgnoreCase != null && !existingUserIgnoreCase.isPremium) {
      if (isPremiumNickname) {
        return if (existingUserIgnoreCase.username == correspondingPremiumProfile.name) {
          success(
            EncryptionType.NONE,
            PostUsernameResolutionState.NONPREMIUM_WITH_SAME_PREMIUM_NICKNAME,
          )
        } else {
          failure(
            UsernameResFailureReason.NonPremiumWithPremiumConflict(
              correspondingPremiumProfile.name.value
            )
          )
        }
      } else {
        if (connUsername.value != existingUserIgnoreCase.username.value) {
          return failure(
            UsernameResFailureReason.NonPremiumUsernameNotIdentical(
              existingUserIgnoreCase.username.value
            )
          )
        }
        return success(EncryptionType.NONE, PostUsernameResolutionState.NO_CHANGE)
      }
    }

    if (existingUserIgnoreCase != null && existingUserIgnoreCase.isPremium) {
      if (connUsername.value != existingUserIgnoreCase.username.value) {
        return failure(
          UsernameResFailureReason.PremiumUsernameNotIdentical(
            existingUserIgnoreCase.username.value
          )
        )
      }
      return success(EncryptionType.ENFORCE_PREMIUM, PostUsernameResolutionState.NO_CHANGE)
    }

    if (existingUserIgnoreCase == null) {
      if (isPremiumNickname) {
        if (connUsername != correspondingPremiumProfile.name) {
          return failure(
            UsernameResFailureReason.PremiumUsernameNotIdentical(
              correspondingPremiumProfile.name.value
            )
          )
        }
        return success(EncryptionType.ENFORCE_PREMIUM, PostUsernameResolutionState.NEW_ACCOUNT)
      } else {
        return success(EncryptionType.NONE, PostUsernameResolutionState.NEW_ACCOUNT)
      }
    }

    throw IllegalStateException(
      "Reached code that should not be reached. Please report this directly to NavAuth developers."
    )
  }

  private fun success(
    encryptionType: EncryptionType,
    postUsernameResolutionState: PostUsernameResolutionState,
  ): UsernameResResult.Success {
    return UsernameResResult.Success(encryptionType, postUsernameResolutionState)
  }

  private fun failure(reason: UsernameResFailureReason): UsernameResResult.Failure {
    return UsernameResResult.Failure(reason)
  }
}
