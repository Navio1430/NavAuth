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
import javax.crypto.Cipher

/**
 * What a vanilla Minecraft 26.4 client does with a 26.4 Encryption Request: it makes its own X25519
 * key pair, derives the session keys from both keys, the salt, the server id, its name and its
 * protocol, and answers with its public key and the signature over the exchange. After it confirms
 * Apply Options it encrypts with the client-to-server key and decrypts with the other.
 */
class KeyExchangeClient(
  val username: String = "Steve",
  val protocol: Int = 778,
  val keyPair: KeyPair = KeyExchangeKeys.newKeyPair(),
) {
  lateinit var keys: KeyExchangeKeys.Keys
    private set

  private val encrypt by lazy {
    FakeLoginInternals.aes(Cipher.ENCRYPT_MODE, keys.clientToServer, keys.clientToServerIv)
  }
  private val decrypt by lazy {
    FakeLoginInternals.aes(Cipher.DECRYPT_MODE, keys.serverToClient, keys.serverToClientIv)
  }

  /** The public key (X.509) and the signature of the client's Encryption Response. */
  fun answer(
    serverKey: ByteArray,
    serverId: String,
    salt: Long,
    authenticate: Boolean = false,
    username: String = this.username,
    protocol: Int = this.protocol,
  ): Pair<ByteArray, ByteArray> {
    val publicKey = keyPair.public.encoded
    keys =
      KeyExchangeKeys.derive(
        KeyExchangeKeys.sharedSecret(keyPair.private, KeyExchangeKeys.publicKey(serverKey)),
        serverId,
        serverKey,
        username,
        publicKey,
        protocol,
        salt,
        authenticate,
      )
    return publicKey to keys.signature
  }

  /** Bytes the client sends after it switched to encryption. */
  fun encrypt(plain: ByteArray): ByteArray = encrypt.update(plain)

  /** Bytes the client reads after it switched to encryption. */
  fun decrypt(received: ByteArray): ByteArray = decrypt.update(received)
}
