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
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityKeyExchangeInternals.SessionKeys

/**
 * One offline encryption of one Minecraft 26.4 connection: NavAuth sends a 26.4 Encryption Request
 * (a new X25519 key and salt) that tells the client not to authenticate with Mojang, checks the
 * signature of the client's Encryption Response, asks the client to switch encryption on (Apply
 * Options) and switches Velocity's cipher on when the client confirms (Options Applied). The
 * checks, the timeout and the end are [EncryptionExchange]'s.
 *
 * Nothing is written between Apply Options and Options Applied: the client switches its cipher
 * right after its confirmation, and the proxy's next packet must already be encrypted.
 */
class OfflineKeyExchange(
  internals: VelocityLoginInternals,
  private val keyExchange: VelocityKeyExchangeInternals,
  connection: Any,
  channel: Channel,
  /** The name of the client's Login Start packet: part of the keys. */
  private val username: String,
  /** The client's protocol number: part of the keys. */
  private val protocol: Int,
  private val random: SecureRandom,
  timeout: Duration = OfflineEncryptionExchange.TIMEOUT,
) : EncryptionExchange(internals, connection, channel, timeout) {

  private val salt = random.nextLong()
  private var keyPair: KeyPair? = null

  /** Set once the client's answer is checked, until it confirms Apply Options. */
  private var pendingKeys: SessionKeys? = null

  override fun newRequest(): Any {
    val pair = keyExchange.newKeyPair(random)
    keyPair = pair
    return keyExchange.newKeyRequest(SERVER_ID, pair.public.encoded, salt)
  }

  override fun isExchangePacket(packet: Any): Boolean =
    internals.isEncryptionResponse(packet) || keyExchange.isOptionsApplied(packet)

  override fun read(packet: Any): ExchangeResult? =
    if (internals.isEncryptionResponse(packet)) answer(packet) else optionsApplied()

  private fun answer(response: Any): ExchangeResult? {
    // the key pair is used once: a second answer finds none
    val pair = keyPair ?: return ExchangeResult.Failed("a second Encryption Response")
    keyPair = null
    val keys =
      try {
        keyExchange.sessionKeys(
          pair,
          SERVER_ID,
          keyExchange.clientKeyOf(response),
          username,
          protocol,
          salt,
        )
      } catch (e: GeneralSecurityException) {
        return ExchangeResult.Failed("the client's key is not valid")
      }
    if (!MessageDigest.isEqual(keys.expectedSignature, keyExchange.signatureOf(response))) {
      return ExchangeResult.Failed("wrong key exchange signature")
    }
    pendingKeys = keys
    channel.writeAndFlush(keyExchange.newApplyEncryption()).addListener { write ->
      if (!write.isSuccess && channel.isActive) {
        finish(ExchangeResult.Failed("Apply Options could not be sent", write.cause()))
      }
    }
    return null
  }

  private fun optionsApplied(): ExchangeResult {
    val keys = pendingKeys ?: return ExchangeResult.Failed("Options Applied before Apply Options")
    pendingKeys = null
    return try {
      // Options Applied was the client's last unencrypted packet, and the client sends nothing
      // else before the proxy's next packet: no encrypted bytes wait behind it
      keyExchange.enableEncryption(connection, keys)
      ExchangeResult.Encrypted
    } catch (e: Throwable) {
      ExchangeResult.Failed("the cipher could not be switched on", e)
    }
  }

  companion object {
    /**
     * The server id of the request, also the server's name in the key derivation; the one vanilla
     * and Velocity send. Mojang never sees it: the client is told not to authenticate.
     */
    const val SERVER_ID = "server"
  }
}
