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

import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi
import pl.spcode.navauth.common.shared.http.HttpStatusCodes

/** What every profile API request shares. */
object ProfileApiHttp {

  /** Identifies NavAuth to the APIs; PlayerDB asks for an identifying user agent. */
  const val USER_AGENT = "NavAuth (+https://github.com/Navio1430/NavAuth)"

  fun get(uri: URI, timeout: Duration): HttpRequest =
    HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", USER_AGENT).GET().build()

  /** Throws [ProfileApiRateLimitedException] when [api] answered HTTP 429. */
  fun throwIfRateLimited(api: MojangProfileApi, response: HttpResponse<*>) {
    if (response.statusCode() == HttpStatusCodes.TOO_MANY_REQUESTS) {
      throw ProfileApiRateLimitedException(
        api,
        response.headers().firstValue("Retry-After").orElse(null),
      )
    }
  }
}

/**
 * [api] works but could not answer about this name: the lookup cannot say "not found", and the API
 * keeps its place in the order (no cooldown). Thrown without a stack trace.
 */
class ProfileApiNoAnswerException(val api: MojangProfileApi, message: String) :
  RuntimeException(message, null, false, false)

/**
 * [api] answered HTTP 429; [retryAfter] is its `Retry-After` header as sent, if any. Thrown without
 * a stack trace: a rate limit is an answer, not a bug.
 */
class ProfileApiRateLimitedException(val api: MojangProfileApi, val retryAfter: String?) :
  RuntimeException(
    "$api rate limited the lookup (HTTP 429" +
      (if (retryAfter != null) ", Retry-After: $retryAfter)" else ")"),
    null,
    false,
    false,
  )
