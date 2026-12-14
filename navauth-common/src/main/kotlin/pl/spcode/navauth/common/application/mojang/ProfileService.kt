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

package pl.spcode.navauth.common.application.mojang

import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.user.Username

interface ProfileService {
  /**
   * The premium account named [usernameCaseIgnored], or null when there is none. Answers read from
   * Redis are never used, whatever their source: commands that link or check accounts rely on this
   * answer, and anyone who can write to Redis could have written it.
   *
   * @param useNotFoundCache true: a cached "not premium" answer is used too
   * @throws ProfileApiFetchException when the lookup cannot decide
   */
  fun fetchProfileInfo(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean = false,
  ): MojangProfile?

  /**
   * Like [fetchProfileInfo], and tells whether a found answer may rename an account at PreLogin
   * ([ProfileLookup.trustedForRename]).
   *
   * @param sharedAnswers false: an answer read from Redis is not used, whatever its source; only
   *   this proxy's own answers, else the profile APIs
   * @throws ProfileApiFetchException when the lookup cannot decide
   */
  fun lookupProfile(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean = false,
    sharedAnswers: Boolean = true,
  ): ProfileLookup = ProfileLookup(fetchProfileInfo(usernameCaseIgnored, useNotFoundCache), true)

  /** Drops the cached answer for [username] on every proxy (its owner may have changed). */
  fun forget(username: Username) {}

  /**
   * Remembers what Mojang's session server confirmed during a login: [profile] is the account with
   * that name. Later lookups of the name get this answer until it expires.
   */
  fun rememberVerified(profile: MojangProfile) {}
}

/**
 * @property profile the premium account with the name; null: no premium account has it
 * @property trustedForRename false when [profile] is an answer another proxy shared through Redis
 *   that Mojang's session server did not confirm: it may not rename an account on its own
 */
data class ProfileLookup(val profile: MojangProfile?, val trustedForRename: Boolean)
