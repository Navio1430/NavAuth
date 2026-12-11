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

package pl.spcode.navauth.common.config

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import eu.okaeri.configs.annotation.Header

@Header(
  "NavAuth offline encryption: encrypted connections for cracked (offline-mode) players.",
  "https://navio1430.github.io/NavAuth/docs/general/offline-encryption.html",
)
class OfflineEncryptionConfig : OkaeriConfig() {

  @Comment(
    "Ask the game of every cracked player on Minecraft 1.20.5 or newer to encrypt its connection,",
    "as the connections of premium players always are. It hides passwords, 2FA codes and chat",
    "from anyone who can read the network traffic. It does not prove who a player is (cracked",
    "players still log in with their password) and it does not stop someone who can change the",
    "traffic. Older games join unencrypted, as before. Restart the proxy to apply.",
  )
  var enabled = false
}
