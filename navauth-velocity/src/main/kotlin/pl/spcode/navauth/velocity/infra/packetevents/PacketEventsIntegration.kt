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

package pl.spcode.navauth.velocity.infra.packetevents

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.google.inject.Injector

/**
 * Everything that touches PacketEvents classes at startup. Only called when the optional
 * PacketEvents plugin is loaded: without it these classes cannot be loaded at all.
 */
object PacketEventsIntegration {

  const val PLUGIN_ID = "packetevents"

  private var registered: PacketListenerCommon? = null

  fun register(injector: Injector) {
    val listener = injector.getInstance(PacketEventsTwoFactorQrMapSender::class.java)
    registered =
      PacketEvents.getAPI().eventManager.registerListener(listener, PacketListenerPriority.NORMAL)
  }

  fun unregister() {
    registered?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
    registered = null
  }
}
