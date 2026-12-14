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

package pl.spcode.navauth.common.command.user

import com.google.inject.Inject
import java.util.UUID
import pl.spcode.navauth.common.application.user.UserService
import pl.spcode.navauth.common.application.validator.UsernameValidator
import pl.spcode.navauth.common.command.exception.UserResolveException
import pl.spcode.navauth.common.domain.user.User
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.shared.utils.UuidUtils

class UserArgumentResolver
@Inject
constructor(val userService: UserService, val usernameValidator: UsernameValidator) {

  /**
   * Resolves a user based on the provided username or UUID.
   *
   * @param usernameOrUuid the username or UUID string to resolve the user for
   * @param cached true: the proxy's read cache may answer (only for showing the account)
   * @return the resolved User object
   * @throws pl.spcode.navauth.common.command.exception.UserResolveException.UsernameNotFound if the
   *   username is not found
   * @throws pl.spcode.navauth.common.command.exception.UserResolveException.UuidNotFound if the
   *   UUID is not found
   * @throws pl.spcode.navauth.common.command.exception.UserResolveException.InvalidUuid if the
   *   input string is not a valid UUID
   */
  fun resolve(usernameOrUuid: UsernameOrUuidRaw, cached: Boolean = false): User {
    val raw = usernameOrUuid.value
    return when (usernameValidator.isValid(raw)) {
      true -> {
        val user =
          if (cached) userService.findUserByUsernameIgnoreCaseCached(raw).value
          else userService.findUserByUsernameIgnoreCase(raw)
        user ?: throw UserResolveException.UsernameNotFound(raw)
      }
      false -> {
        val uuid: UUID
        try {
          uuid = UuidUtils.fromString(raw)
        } catch (e: Exception) {
          throw UserResolveException.InvalidUuid(raw)
        }

        val user =
          if (cached) userService.findUserByUuidCached(UserUuid(uuid)).value
          else userService.findUserByUuid(UserUuid(uuid))
        user ?: throw UserResolveException.UuidNotFound(raw)
      }
    }
  }
}
