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
  "NavAuth two-factor authentication (2FA): what authenticator apps show.",
  "https://navio1430.github.io/NavAuth/docs/general/2fa.html",
)
class TwoFactorAuthConfig : OkaeriConfig() {

  @Comment(
    "Name of the server in the authenticator app. At most 64 characters (a longer one is cut):",
    "the QR code on the 128x128 map must stay large enough to scan. Letters, digits and - . _ ~",
    "keep the code smallest; a space or another character takes 3 characters in the code.",
  )
  var issuer: String = "NAVAUTH"

  @Comment(
    "Name of the account in the authenticator app; %USERNAME% is the player's name. At most 64",
    "characters (a longer one is cut). A ':' is written as is: \"%USERNAME%\" shows the issuer",
    "next to the name in most apps, \"MyServer:%USERNAME%\" puts it into the name itself.",
  )
  var accountName: String = "%USERNAME%"
}
