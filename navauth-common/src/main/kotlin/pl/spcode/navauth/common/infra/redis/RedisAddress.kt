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

package pl.spcode.navauth.common.infra.redis

import java.net.URI

/** Turns Redis addresses and errors into text that is safe to log: no user name, no password. */
object RedisAddress {

  /** [uri] as `scheme://host:port/db`, without user info, query or fragment. */
  fun masked(uri: String): String =
    try {
      val parsed = URI(uri.trim())
      val scheme = parsed.scheme ?: return "<invalid address>"
      val host = parsed.host ?: return "<invalid address>"
      val port = if (parsed.port >= 0) ":${parsed.port}" else ""
      val path = parsed.path?.takeIf { it.isNotEmpty() && it != "/" } ?: ""
      "$scheme://$host$port$path"
    } catch (_: Exception) {
      "<invalid address>"
    }

  /**
   * [message] with every [secrets] value and every `//user:password@` replaced: exception messages
   * of the client may contain the address it was given.
   */
  fun sanitize(message: String?, secrets: Collection<String>): String {
    var text = message ?: return ""
    for (secret in secrets) {
      if (secret.isNotEmpty()) text = text.replace(secret, "***")
    }
    return text.replace(Regex("//[^/\\s@]*@"), "//***@")
  }

  /** The user info of [uri] (`user:password` or `:password`), so that it can be masked. */
  fun userInfoSecrets(uri: String): List<String> =
    try {
      val parsed = URI(uri.trim())
      listOfNotNull(parsed.rawUserInfo, parsed.userInfo)
        .flatMap { info -> listOf(info) + info.split(':') }
        .filter { it.isNotEmpty() }
        .distinct()
    } catch (_: Exception) {
      emptyList()
    }
}
