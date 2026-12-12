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
package unit.offlineencryption.fake

import java.security.KeyPair
import java.security.SecureRandom
import javax.crypto.Cipher
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityKeyExchangeInternals
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityKeyExchangeInternals.SessionKeys

/** The 26.4 request NavAuth sends, as the fake internals build it. */
class SentKeyRequest(
  val serverId: String,
  val publicKey: ByteArray,
  val salt: Long,
  val authenticate: Boolean,
)

/** The client's 26.4 answer: its public key and its signature. */
class ReceivedKeyResponse(val publicKey: ByteArray, val signature: ByteArray)

/** Apply Options (encryption), as NavAuth sends it. */
data object SentApplyEncryption

/** The client's Options Applied. */
data object ReceivedOptionsApplied

/**
 * Velocity's 26.4 key exchange without Velocity: [KeyExchangeKeys] derives the keys as a client
 * told not to authenticate does, and the cipher it switches on is AES/CFB8 with a key and IV per
 * direction, on raw bytes in front of the pipeline.
 */
class FakeKeyExchangeInternals : VelocityKeyExchangeInternals {
  /** Keys switched on, per connection. */
  val enabled = mutableListOf<KeyExchangeKeys.Keys>()
  var failOnEnable: Throwable? = null
  var failOnRequest: Throwable? = null

  override fun newKeyPair(random: SecureRandom): KeyPair = KeyExchangeKeys.newKeyPair(random)

  override fun newKeyRequest(serverId: String, publicKey: ByteArray, salt: Long): Any {
    failOnRequest?.let { throw it }
    return SentKeyRequest(serverId, publicKey.copyOf(), salt, authenticate = false)
  }

  override fun clientKeyOf(response: Any) = (response as ReceivedKeyResponse).publicKey

  override fun signatureOf(response: Any) = (response as ReceivedKeyResponse).signature

  override fun sessionKeys(
    keyPair: KeyPair,
    serverId: String,
    clientKey: ByteArray,
    username: String,
    protocol: Int,
    salt: Long,
  ): SessionKeys {
    val keys =
      KeyExchangeKeys.derive(
        KeyExchangeKeys.sharedSecret(keyPair.private, KeyExchangeKeys.publicKey(clientKey)),
        serverId,
        keyPair.public.encoded,
        username,
        clientKey,
        protocol,
        salt,
        authenticate = false,
      )
    return SessionKeys(keys.signature, keys)
  }

  override fun newApplyEncryption(): Any = SentApplyEncryption

  override fun isOptionsApplied(packet: Any) = packet === ReceivedOptionsApplied

  override fun enableEncryption(connection: Any, keys: SessionKeys) {
    failOnEnable?.let { throw it }
    val sessionKeys = keys.velocityKeys as KeyExchangeKeys.Keys
    enabled += sessionKeys
    val pipeline = (connection as FakeConnection).channel.pipeline()
    pipeline.addFirst(
      "cipher-encoder",
      FakeLoginInternals.CipherEncoder(
        FakeLoginInternals.aes(
          Cipher.ENCRYPT_MODE,
          sessionKeys.serverToClient,
          sessionKeys.serverToClientIv,
        )
      ),
    )
    pipeline.addFirst(
      "cipher-decoder",
      FakeLoginInternals.CipherDecoder(
        FakeLoginInternals.aes(
          Cipher.DECRYPT_MODE,
          sessionKeys.clientToServer,
          sessionKeys.clientToServerIv,
        )
      ),
    )
  }
}
