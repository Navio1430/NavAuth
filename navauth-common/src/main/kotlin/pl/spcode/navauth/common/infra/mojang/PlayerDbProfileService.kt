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

/** `GET https://playerdb.co/api/player/minecraft/<name>`; answers are cached by PlayerDB. */
@Singleton
class PlayerDbProfileService
@Inject
constructor(val httpClient: HttpClient, val gson: Gson, val config: MojangAPIConfig) :
  ProfileService {

  private data class AnswerDto(val code: String?, val data: DataDto?)

  private data class DataDto(val player: PlayerDto?)

  private data class PlayerDto(val username: String?, @SerializedName("raw_id") val rawId: String?)

  override fun fetchProfileInfo(
    usernameCaseIgnored: Username,
    useNotFoundCache: Boolean,
  ): MojangProfile? {
    val requestUri =
      URI.create("https://playerdb.co/api/player/minecraft/${usernameCaseIgnored.value}")
    val response =
      httpClient.send(
        ProfileApiHttp.get(requestUri, config.apiTimeout),
        HttpResponse.BodyHandlers.ofString(),
      )
    ProfileApiHttp.throwIfRateLimited(MojangProfileApi.PLAYERDB, response)

    val statusCode = response.statusCode()
    if (
      statusCode == HttpStatusCodes.INTERNAL_SERVER_ERROR &&
        readCode(response.body()) == UPSTREAM_FAILURE_CODE
    ) {
      // PlayerDB works but could not ask Mojang about this name; it does so for many unknown names
      throw ProfileApiNoAnswerException(
        MojangProfileApi.PLAYERDB,
        "PlayerDB could not look the name up at Mojang ($UPSTREAM_FAILURE_CODE)",
      )
    }
    if (statusCode !in 200..299 && statusCode != HttpStatusCodes.BAD_REQUEST) {
      // Never treat an error answer as "not found": the caller fails closed on exceptions.
      throw IllegalStateException("PlayerDB profile lookup failed with HTTP status $statusCode")
    }

    val answer =
      try {
        gson.fromJson(response.body(), AnswerDto::class.java)
      } catch (e: JsonParseException) {
        throw IllegalStateException("PlayerDB profile lookup returned an unreadable answer", e)
      } ?: throw IllegalStateException("PlayerDB profile lookup returned an empty answer")

    // PlayerDB's "unknown name" answer: HTTP 400, code minecraft.invalid_username
    if (statusCode == HttpStatusCodes.BAD_REQUEST) {
      if (answer.code == NOT_FOUND_CODE) {
        return null
      }
      throw IllegalStateException(
        "PlayerDB profile lookup failed with HTTP status $statusCode (${answer.code})"
      )
    }

    val player = answer.data?.player
    val rawId = player?.rawId
    val name = player?.username
    if (answer.code != FOUND_CODE || rawId == null || name == null) {
      throw IllegalStateException("PlayerDB profile lookup returned an unexpected answer")
    }
    return MojangProfile(MojangId(UuidUtils.from32(rawId)), Username(name))
  }

  /** The `code` of an error answer, or null when the body is not PlayerDB's JSON. */
  private fun readCode(body: String?): String? =
    try {
      gson.fromJson(body, AnswerDto::class.java)?.code
    } catch (_: JsonParseException) {
      null
    }

  private companion object {
    const val FOUND_CODE = "player.found"
    const val NOT_FOUND_CODE = "minecraft.invalid_username"
    const val UPSTREAM_FAILURE_CODE = "minecraft.api_failure"
  }
}
