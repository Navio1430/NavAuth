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
import javax.crypto.Cipher

/**
 * One offline encryption of one connection, Minecraft 1.20.5 to 26.3: NavAuth sends an Encryption
 * Request that tells the client not to authenticate with Mojang, takes the client's Encryption
 * Response, checks the verify token and switches Velocity's cipher on with the client's secret. The
 * checks, the timeout and the end are [EncryptionExchange]'s.
 */
class OfflineEncryptionExchange(
  internals: VelocityLoginInternals,
  connection: Any,
  channel: Channel,
  private val keyPair: KeyPair,
  random: SecureRandom,
  timeout: Duration = TIMEOUT,
) : EncryptionExchange(internals, connection, channel, timeout) {

  private val verifyToken = ByteArray(VERIFY_TOKEN_LENGTH).also(random::nextBytes)

  override fun newRequest(): Any =
    internals.newEncryptionRequest(keyPair.public.encoded, verifyToken)

  override fun isExchangePacket(packet: Any): Boolean = internals.isEncryptionResponse(packet)

  override fun read(packet: Any): ExchangeResult = answer(packet)

  private fun answer(response: Any): ExchangeResult {
    val token: ByteArray
    val secret: ByteArray
    try {
      token = decrypt(internals.verifyTokenOf(response))
      secret = decrypt(internals.sharedSecretOf(response))
    } catch (e: GeneralSecurityException) {
      return ExchangeResult.Failed("the answer cannot be decrypted")
    }
    if (!MessageDigest.isEqual(token, verifyToken)) {
      return ExchangeResult.Failed("wrong verify token")
    }
    if (secret.size != SHARED_SECRET_LENGTH) {
      secret.fill(0)
      return ExchangeResult.Failed("shared secret of ${secret.size} bytes")
    }
    return try {
      internals.enableEncryption(connection, secret)
      ExchangeResult.Encrypted
    } catch (e: Throwable) {
      ExchangeResult.Failed("the cipher could not be switched on", e)
    } finally {
      // Velocity keeps its own copy in the cipher's key
      secret.fill(0)
    }
  }

  private fun decrypt(data: ByteArray): ByteArray =
    Cipher.getInstance("RSA/ECB/PKCS1Padding")
      .apply { init(Cipher.DECRYPT_MODE, keyPair.private) }
      .doFinal(data)

  companion object {
    /** Name of the exchange's handler in the connection's pipeline (both exchanges). */
    const val HANDLER_NAME = "navauth-offline-encryption"

    /**
     * How long the client has to answer (both exchanges, each as a whole). Below the 15 s lifetime
     * of the handshake session (PreLogin to PostLogin) and Velocity's default 30 s read timeout; a
     * client answers in one round trip (26.4: two).
     */
    val TIMEOUT: Duration = Duration.ofSeconds(10)

    /** Same length as Velocity's own verify token. */
    const val VERIFY_TOKEN_LENGTH = 4

    /** AES-128: the only key length the client uses. */
    const val SHARED_SECRET_LENGTH = 16
  }
}
