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

import org.geysermc.floodgate.api.FloodgateApi

/** Only load this class when the Floodgate plugin is present. */
class FloodgateBedrockPlayerProvider : BedrockPlayerProvider {

  override fun findByLoginName(loginName: String): BedrockPlayer? {
    val player =
      FloodgateApi.getInstance().players.firstOrNull {
        it.username == loginName || it.javaUsername == loginName || it.correctUsername == loginName
      } ?: return null
    return BedrockPlayer(player.correctUniqueId, player.correctUsername)
  }
}
