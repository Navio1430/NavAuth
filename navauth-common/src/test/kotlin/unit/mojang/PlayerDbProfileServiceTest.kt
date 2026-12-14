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

package unit.mojang

import com.google.gson.Gson
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandler
import java.util.UUID
import pl.spcode.navauth.common.config.MojangAPIConfig
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.domain.user.MojangId
import pl.spcode.navauth.common.domain.user.Username
import pl.spcode.navauth.common.infra.mojang.PlayerDbProfileService
import pl.spcode.navauth.common.infra.mojang.ProfileApiHttp
import pl.spcode.navauth.common.infra.mojang.ProfileApiNoAnswerException
import pl.spcode.navauth.common.infra.mojang.ProfileApiRateLimitedException

class PlayerDbProfileServiceTest :
  FunSpec({
    lateinit var httpClient: HttpClient
    lateinit var response: HttpResponse<String>
    lateinit var service: PlayerDbProfileService

    // shortened from a real answer
    val foundBody =
      """
      |{"code":"player.found","message":"Successfully found player by given ID.","data":
      |{"player":{"meta":{"cached_at":1795988044},"username":"Notch",
      |"id":"069a79f4-44e9-4726-a5be-fca90e38aaf5","raw_id":"069a79f444e94726a5befca90e38aaf5",
      |"avatar":"https://crafthead.net/avatar/069a79f444e94726a5befca90e38aaf5"}},"success":true}
      """
        .trimMargin()
    val notFoundBody =
      """
      |{"message":"No Minecraft user could be found.","code":"minecraft.invalid_username",
      |"data":{},"success":false,"error":false}
      """
        .trimMargin()

    beforeTest {
      httpClient = mockk()
      response = mockk()
      service = PlayerDbProfileService(httpClient, Gson(), MojangAPIConfig())
    }

    fun answer(status: Int, body: String) {
      every { response.statusCode() } returns status
      every { response.body() } returns body
      every { httpClient.send(any<HttpRequest>(), any<BodyHandler<String>>()) } returns response
    }

    test("returns the profile with Mojang's spelling on a found answer") {
      answer(200, foundBody)

      val profile = service.fetchProfileInfo(Username("nOtCh"))

      profile.shouldNotBeNull()
      profile.uuid shouldBe MojangId(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"))
      profile.name shouldBe Username("Notch")
    }

    test("returns null on the unknown-name answer (HTTP 400, minecraft.invalid_username)") {
      answer(400, notFoundBody)

      service.fetchProfileInfo(Username("unknown_name")).shouldBeNull()
    }

    test("throws on HTTP 400 with another code") {
      answer(400, """{"code":"api.unknown_error","success":false}""")

      val exception =
        shouldThrow<IllegalStateException> { service.fetchProfileInfo(Username("notch")) }
      exception.message.shouldNotBeNull() shouldContain "api.unknown_error"
    }

    listOf(404, 500, 502, 503).forEach { status ->
      test("throws on HTTP $status even with a not-found body") {
        answer(status, notFoundBody)

        val exception =
          shouldThrow<IllegalStateException> { service.fetchProfileInfo(Username("notch")) }
        exception.message.shouldNotBeNull() shouldContain "$status"
      }
    }

    test("HTTP 500 minecraft.api_failure is no answer, not a failure of PlayerDB") {
      // a real answer for an unknown name PlayerDB could not look up at Mojang
      answer(
        500,
        """
        |{"message":"Mojang API lookup failed.","code":"minecraft.api_failure","data":{},
        |"success":false,"error":true}
        """
          .trimMargin(),
      )

      val exception =
        shouldThrow<ProfileApiNoAnswerException> { service.fetchProfileInfo(Username("unknown")) }
      exception.api shouldBe MojangProfileApi.PLAYERDB
    }

    test("throws on a 2xx answer that is not player.found") {
      answer(200, notFoundBody)

      shouldThrow<IllegalStateException> { service.fetchProfileInfo(Username("notch")) }
    }

    test("throws on a found answer without raw_id") {
      answer(200, """{"code":"player.found","data":{"player":{"username":"Notch"}}}""")

      shouldThrow<IllegalStateException> { service.fetchProfileInfo(Username("notch")) }
    }

    test("throws on an unreadable answer") {
      answer(200, "<html>Bad Gateway</html>")

      shouldThrow<IllegalStateException> { service.fetchProfileInfo(Username("notch")) }
    }

    test("throws a rate limit with the Retry-After header on HTTP 429") {
      every { response.statusCode() } returns 429
      every { response.headers() } returns
        HttpHeaders.of(mapOf("Retry-After" to listOf("30"))) { _, _ -> true }
      every { httpClient.send(any<HttpRequest>(), any<BodyHandler<String>>()) } returns response

      val exception =
        shouldThrow<ProfileApiRateLimitedException> { service.fetchProfileInfo(Username("notch")) }
      exception.api shouldBe MojangProfileApi.PLAYERDB
      exception.retryAfter shouldBe "30"
    }

    test("asks PlayerDB's Minecraft endpoint with NavAuth's user agent") {
      val request = slot<HttpRequest>()
      every { response.statusCode() } returns 200
      every { response.body() } returns foundBody
      every { httpClient.send(capture(request), any<BodyHandler<String>>()) } returns response

      service.fetchProfileInfo(Username("Notch"))

      request.captured.uri().toString() shouldBe "https://playerdb.co/api/player/minecraft/Notch"
      request.captured.headers().firstValue("User-Agent").get() shouldBe ProfileApiHttp.USER_AGENT
    }
  })
