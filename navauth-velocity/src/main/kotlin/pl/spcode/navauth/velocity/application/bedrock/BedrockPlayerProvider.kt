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

package pl.spcode.navauth.velocity.application.bedrock

import java.util.UUID

/**
 * Identity a Bedrock bridge assigned to a connection: the name and UUID it joins the proxy with.
 */
data class BedrockPlayer(val uuid: UUID, val username: String)

fun interface BedrockPlayerProvider {

  /**
   * Bedrock players whose connection logs in as [loginName]. A name proves nothing on its own: the
   * caller must also check that the connection was forced into offline mode before NavAuth saw it,
   * and that its game profile has the returned UUID.
   */
  fun findByLoginName(loginName: String): BedrockPlayer?
}

/** Used when no Bedrock bridge is installed. */
object NoBedrockPlayers : BedrockPlayerProvider {
  override fun findByLoginName(loginName: String): BedrockPlayer? = null
}
