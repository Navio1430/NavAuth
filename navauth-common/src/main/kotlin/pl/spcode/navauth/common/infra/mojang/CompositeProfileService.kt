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

package pl.spcode.navauth.common.infra.mojang

import com.google.inject.Inject
import com.google.inject.Singleton
import pl.spcode.navauth.common.application.mojang.ProfileApiFetchException
import pl.spcode.navauth.common.application.mojang.ProfileLookup
import pl.spcode.navauth.common.application.mojang.ProfileService
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.Username

@Singleton
class CompositeProfileService
@Inject
constructor(
  private val config: MojangAPIConfig,
  private val mojangProfileService: MojangProfileServiceImpl,
  private val mineToolsProfileService: MineToolsProfileService,
  private val playerDbProfileService: PlayerDbProfileService,
  private val profileCache: ProfileCache,
  private val cooldowns: ProfileApiCooldowns,
) : ProfileService {

  override fun fetchProfileInfo(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean,
  ): MojangProfile? =
    lookupProfile(usernameCaseIgnored, useNotFoundCache, sharedAnswers = false).profile

  override fun forget(username: Username) {
    profileCache.invalidate(username)
  }

  override fun rememberVerified(profile: MojangProfile) {
    profileCache.putVerified(profile)
  }

  override fun lookupProfile(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean,
    sharedAnswers: Boolean,
  ): ProfileLookup {
    val username = Username(usernameCaseIgnored.value.lowercase())
    when (val cached = profileCache.get(username, sharedAnswers)) {
      is CachedProfile.Found -> return ProfileLookup(cached.profile, cached.trustedForRename)
      is CachedProfile.NotFound ->
        if (useNotFoundCache) {
          return ProfileLookup(null, true)
        }
      null -> {}
    }

    val exceptions: MutableList<Exception> = mutableListOf()
    // what each API answered, for the error when the lookup fails
    val outcomes: MutableList<String> = mutableListOf()
    // Mojang's own "not found" is the authoritative answer; another API's failure cannot override
    // it
    var mojangNotFound = false
    // an API that failed or was skipped for a rate limit: the lookup cannot say "not found"
    var undecided = false
    val plan = cooldowns.plan(config.apiOrder)
    for (api in plan.ask) {
      try {
        val profile =
          when (api) {
            MojangProfileApi.PLAYERDB ->
              playerDbProfileService.fetchProfileInfo(usernameCaseIgnored)
            MojangProfileApi.MINETOOLS ->
              mineToolsProfileService.fetchProfileInfo(usernameCaseIgnored)
            MojangProfileApi.MOJANG -> mojangProfileService.fetchProfileInfo(usernameCaseIgnored)
          }
        cooldowns.onAnswer(api)
        if (profile != null) {
          profileCache.putFound(username, profile, ProfileSource.of(api))
          return ProfileLookup(profile, true)
        }
        if (api == MojangProfileApi.MOJANG) {
          mojangNotFound = true
        }
        outcomes.add("$api: not found")
      } catch (ex: ProfileApiNoAnswerException) {
        // the API works: no cooldown, but its missing answer is not "not found"
        cooldowns.onAnswer(api)
        exceptions.add(ex)
        undecided = true
        outcomes.add("$api: no answer")
      } catch (ex: ProfileApiRateLimitedException) {
        cooldowns.onRateLimited(api, ex.retryAfter)
        exceptions.add(ex)
        undecided = true
        outcomes.add("$api: rate limited")
      } catch (ex: Exception) {
        cooldowns.onFailure(api, ex)
        exceptions.add(ex)
        undecided = true
        outcomes.add("$api: failed")
      }
    }
    for ((api, left) in plan.rateLimited) {
      undecided = true
      outcomes.add("$api: rate limited, not asked for ${left.toSeconds()} s")
    }

    if (undecided && !mojangNotFound) {
      throw ProfileApiFetchException(usernameCaseIgnored, exceptions, outcomes.joinToString(", "))
    }
    if (useNotFoundCache) {
      profileCache.putNotFound(username)
    }
    return ProfileLookup(null, true)
  }
}
