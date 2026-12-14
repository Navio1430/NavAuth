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

import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.annotations.SerializedName
import com.google.inject.Inject
import com.google.inject.Singleton
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpResponse
import pl.spcode.navauth.common.application.mojang.ProfileService
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfile
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.shared.http.HttpStatusCodes
import pl.spcode.navauth.common.shared.utils.UuidUtils

@Singleton
class MojangProfileServiceImpl
@Inject
constructor(val httpClient: HttpClient, val gson: Gson, val config: MojangAPIConfig) :
  ProfileService {

  data class MojangProfileDto(
    @SerializedName(value = "id") val uuidWithoutDashes: String,
    val name: String,
  ) {

    fun toMojangProfile(): MojangProfile {
      return MojangProfile(MojangId(UuidUtils.from32(uuidWithoutDashes)), Username(name))
    }
  }

  override fun fetchProfileInfo(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean,
  ): MojangProfile? {
    val requestUri =
      URI.create(
        "https://api.minecraftservices.com/minecraft/profile/lookup/name/${usernameCaseIgnored.value}"
      )
    val request = ProfileApiHttp.get(requestUri, config.apiTimeout)

    val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
    // Mojang sends no Retry-After: ProfileApiCooldowns then waits rateLimitCooldown
    ProfileApiHttp.throwIfRateLimited(MojangProfileApi.MOJANG, response)

    val statusCode = response.statusCode()
    if (statusCode == HttpStatusCodes.NOT_FOUND) {
      return null
    }
    if (statusCode !in 200..299) {
      // Never treat an error answer as "not found": the caller fails closed on exceptions.
      throw IllegalStateException("Mojang profile lookup failed with HTTP status $statusCode")
    }

    val profileDto: MojangProfileDto? =
      try {
        gson.fromJson(response.body(), MojangProfileDto::class.java)
      } catch (e: JsonParseException) {
        throw IllegalStateException("Mojang profile lookup returned an unreadable answer", e)
      }
    // Gson does not enforce Kotlin's non-null types, so the fields are checked explicitly.
    val uuidWithoutDashes: String? = profileDto?.uuidWithoutDashes
    val name: String? = profileDto?.name
    if (profileDto == null || uuidWithoutDashes == null || name == null) {
      throw IllegalStateException("Mojang profile lookup returned an answer without id or name")
    }
    return profileDto.toMojangProfile()
  }
}
