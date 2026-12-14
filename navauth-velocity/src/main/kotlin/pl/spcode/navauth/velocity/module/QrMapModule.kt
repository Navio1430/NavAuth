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

package pl.spcode.navauth.velocity.module

import com.google.inject.AbstractModule
import com.google.inject.Singleton
import pl.spcode.navauth.velocity.application.totp.TwoFactorQrMapSender
import pl.spcode.navauth.velocity.application.totp.UnavailableTwoFactorQrMapSender
import pl.spcode.navauth.velocity.infra.packetevents.PacketEventsTwoFactorQrMapSender

/** The 2FA QR map needs the optional PacketEvents plugin; without it the setup is unavailable. */
class QrMapModule(private val packetEventsLoaded: Boolean) : AbstractModule() {

  override fun configure() {
    if (packetEventsLoaded) {
      // the class is only loaded on this branch: it references PacketEvents classes
      bind(TwoFactorQrMapSender::class.java)
        .to(PacketEventsTwoFactorQrMapSender::class.java)
        .`in`(Singleton::class.java)
    } else {
      bind(TwoFactorQrMapSender::class.java).toInstance(UnavailableTwoFactorQrMapSender())
    }
  }
}
