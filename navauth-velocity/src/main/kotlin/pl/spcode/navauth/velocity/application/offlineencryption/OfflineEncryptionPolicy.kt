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

  /**
   * Minecraft 26.3: the last version of the RSA exchange (26.4 replaced it with a key exchange).
   */
  const val LAST_PROTOCOL = 777

  /**
   * Minecraft 26.4: the only version of the key exchange NavAuth knows. Newer protocols (and
   * snapshots) may change the exchange again; they are added only by a release that supports them.
   */
  const val KEY_EXCHANGE_PROTOCOL = 778

  /** How a connection is asked. */
  enum class Exchange {
    /** Minecraft 1.20.5 to 26.3: RSA, one shared secret. */
    RSA,

    /** Minecraft 26.4: X25519 key exchange, then Apply Options. */
    KEY_EXCHANGE,
  }

  sealed interface Decision {
    data class Ask(val exchange: Exchange) : Decision

    data class Skip(val reason: String) : Decision
  }

  /**
   * @param onlineMode Velocity's online-mode flag of the player (authenticated by Mojang)
   * @param requestedEncryption the handshake session's decision at PreLogin, `null` when there is
   *   no handshake session
   * @param proxyProtocol the protocol Velocity talks with the client
   * @param keyExchangeAvailable whether this Velocity build has the 26.4 key exchange
   */
  fun decide(
    onlineMode: Boolean,
    requestedEncryption: EncryptionType?,
    proxyProtocol: Int,
    clientVersion: ClientVersion,
    keyExchangeAvailable: Boolean,
  ): Decision =
    when {
      onlineMode -> Decision.Skip("online mode (encrypted by Velocity)")
      requestedEncryption == null -> Decision.Skip("no handshake session")
      requestedEncryption != EncryptionType.NONE -> Decision.Skip("premium handshake")
      proxyProtocol == KEY_EXCHANGE_PROTOCOL && !keyExchangeAvailable ->
        Decision.Skip("this Velocity build has no 26.4 key exchange")
      proxyProtocol !in FIRST_PROTOCOL..KEY_EXCHANGE_PROTOCOL ->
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
      proxyProtocol == KEY_EXCHANGE_PROTOCOL -> Decision.Ask(Exchange.KEY_EXCHANGE)
      else -> Decision.Ask(Exchange.RSA)
    }
}
