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

package pl.spcode.navauth.velocity.application.offlineencryption

import pl.spcode.navauth.common.domain.auth.handshake.EncryptionType
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion

/**
 * Which connections are asked to encrypt without Mojang. Only cracked connections whose real client
 * can answer: asking a client older than 1.20.5 sends it to Mojang (it fails there), asking a
 * premium connection a second time breaks it, and asking a client of a version NavAuth does not
 * know may break it too. Whenever in doubt the answer is [Decision.Skip]: the player joins
 * unencrypted, as without the feature.
 */
object OfflineEncryptionPolicy {

  /** Minecraft 1.20.5: the first version whose Encryption Request can skip Mojang. */
  const val FIRST_PROTOCOL = 766

  /** Minecraft 26.3: the last version of this exchange (26.4 replaced it with a key exchange). */
  const val LAST_PROTOCOL = 777

  sealed interface Decision {
    data object Ask : Decision

    data class Skip(val reason: String) : Decision
  }

  /**
   * @param onlineMode Velocity's online-mode flag of the player (authenticated by Mojang)
   * @param requestedEncryption the handshake session's decision at PreLogin, `null` when there is
   *   no handshake session
   * @param proxyProtocol the protocol Velocity talks with the client
   */
  fun decide(
    onlineMode: Boolean,
    requestedEncryption: EncryptionType?,
    proxyProtocol: Int,
    clientVersion: ClientVersion,
  ): Decision =
    when {
      onlineMode -> Decision.Skip("online mode (encrypted by Velocity)")
      requestedEncryption == null -> Decision.Skip("no handshake session")
      requestedEncryption != EncryptionType.NONE -> Decision.Skip("premium handshake")
      proxyProtocol !in FIRST_PROTOCOL..LAST_PROTOCOL ->
        Decision.Skip("protocol $proxyProtocol not supported")
      clientVersion is ClientVersion.Translated ->
        Decision.Skip(
          "client protocol ${clientVersion.clientProtocol} translated to " +
            "${clientVersion.proxyProtocol} by another plugin"
        )
      clientVersion is ClientVersion.Unknown ->
        Decision.Skip("client version unknown: ${clientVersion.reason}")
      clientVersion is ClientVersion.Native && clientVersion.protocol != proxyProtocol ->
        Decision.Skip("client protocol ${clientVersion.protocol} differs from $proxyProtocol")
      else -> Decision.Ask
    }
}
