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

package pl.spcode.navauth.velocity.application.totp

import com.velocitypowered.api.proxy.Player

/**
 * Shows the 2FA QR code on a map in the player's hand, for every client version. The map exists
 * only on the player's screen: the backend server keeps the real item of that slot, and the player
 * gets it back as soon as the map leaves their hand. Needs the optional PacketEvents plugin.
 */
interface TwoFactorQrMapSender {

  /** False without PacketEvents: the 2FA setup is not available then. */
  val available: Boolean

  /** Puts the map into the selected hotbar slot (replacing a map shown before). */
  fun show(player: Player, qrData: String)

  /** Gives the player their own item back, if the map is still shown. */
  fun hide(player: Player)
}

/** Used when PacketEvents is not installed. */
class UnavailableTwoFactorQrMapSender : TwoFactorQrMapSender {

  override val available: Boolean = false

  override fun show(player: Player, qrData: String) {}

  override fun hide(player: Player) {}
}
