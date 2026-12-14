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

import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * What a vanilla 1.20.5+ client does with an Encryption Request that does not ask it to
 * authenticate: it makes a 16-byte secret, encrypts the secret and the server's verify token with
 * the server's public key, and from then on encrypts and decrypts with AES/CFB8.
 */
class TestClient(val secret: ByteArray = ByteArray(16).also(SecureRandom()::nextBytes)) {

  private val encrypt by lazy { FakeLoginInternals.aes(Cipher.ENCRYPT_MODE, secret) }
  private val decrypt by lazy { FakeLoginInternals.aes(Cipher.DECRYPT_MODE, secret) }

  fun answer(
    publicKey: ByteArray,
    verifyToken: ByteArray,
    secret: ByteArray = this.secret,
  ): Pair<ByteArray, ByteArray> {
    val key = publicKey(publicKey)
    return rsa(key, secret) to rsa(key, verifyToken)
  }

  /** Bytes the client sends after it switched to encryption. */
  fun encrypt(plain: ByteArray): ByteArray = encrypt.update(plain)

  /** Bytes the client reads after it switched to encryption. */
  fun decrypt(received: ByteArray): ByteArray = decrypt.update(received)

  companion object {
    fun publicKey(encoded: ByteArray): PublicKey =
      KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))

    fun rsa(key: PublicKey, data: ByteArray): ByteArray =
      Cipher.getInstance("RSA/ECB/PKCS1Padding")
        .apply { init(Cipher.ENCRYPT_MODE, key) }
        .doFinal(data)
  }
}
