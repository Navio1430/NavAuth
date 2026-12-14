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

package pl.spcode.navauth.velocity.infra.offlineencryption

import io.netty.channel.Channel

/** The client's real Minecraft version, as far as NavAuth can tell. */
sealed interface ClientVersion {

  /** Velocity talks to the client in its own version, [protocol]. */
  data class Native(val protocol: Int) : ClientVersion

  /** A plugin on the proxy translates between the client's version and the one Velocity sees. */
  data class Translated(val clientProtocol: Int, val proxyProtocol: Int) : ClientVersion

  /** The version could not be told; such a client is never asked to encrypt. */
  data class Unknown(val reason: String) : ClientVersion
}

/** Tells the real version of the client on [channel]; [proxyProtocol] is what Velocity sees. */
fun interface ClientVersionProbe {
  fun clientVersion(channel: Channel, proxyProtocol: Int): ClientVersion

  companion object {
    /** No version translation on the proxy: the client speaks Velocity's version. */
    val NO_TRANSLATION = ClientVersionProbe { _, protocol -> ClientVersion.Native(protocol) }
  }
}
