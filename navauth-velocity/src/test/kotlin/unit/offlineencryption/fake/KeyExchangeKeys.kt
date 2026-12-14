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

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.NamedParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Random
import javax.crypto.KDF
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.HKDFParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The Minecraft 26.4 login key exchange written down from its description with the JDK alone, for
 * the fake client and the fake proxy of the tests: X25519, HKDF-SHA256, a key and IV per direction,
 * an HMAC-SHA256 signature over the exchange. The server is side "a", the client side "b".
 * `KeyExchangeKeysTests` proves it against known answers of vanilla Minecraft.
 */
object KeyExchangeKeys {

  private val SALT =
    bytes(3195254534265565831L) + bytes(8302438179253405948L) + bytes(6794457759077931664L)
  private const val SEPARATOR = '+'.code
  private const val BASE32_HEX = "0123456789ABCDEFGHIJKLMNOPQRSTUV"

  /** The keys of one session; "server to client" is the proxy's sending direction. */
  class Keys(
    val serverToClient: ByteArray,
    val serverToClientIv: ByteArray,
    val clientToServer: ByteArray,
    val clientToServerIv: ByteArray,
    /** What the client sends as its signature. */
    val signature: ByteArray,
    /** What the client would send to Mojang when told to authenticate. */
    val serverId: String,
  )

  fun newKeyPair(random: SecureRandom = SecureRandom()): KeyPair =
    KeyPairGenerator.getInstance("XDH")
      .apply { initialize(NamedParameterSpec.X25519, random) }
      .generateKeyPair()

  /** An X.509 X25519 public key; other curves and garbage throw. */
  fun publicKey(encoded: ByteArray): PublicKey {
    val key = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(encoded))
    val params = key.params
    if (params !is NamedParameterSpec || params.name != NamedParameterSpec.X25519.name) {
      throw GeneralSecurityException("not an X25519 key")
    }
    return key
  }

  fun sharedSecret(own: PrivateKey, other: PublicKey): ByteArray =
    KeyAgreement.getInstance("XDH")
      .apply {
        init(own)
        doPhase(other, true)
      }
      .generateSecret()

  fun derive(
    sharedSecret: ByteArray,
    serverName: String,
    serverPublic: ByteArray,
    clientName: String,
    clientPublic: ByteArray,
    protocol: Int,
    salt: Long,
    authenticate: Boolean,
  ): Keys {
    val connection = "a=$serverName;b=$clientName;protocol=$protocol"
    val auth = "a=$serverName;b=$clientName"
    val kdf = KDF.getInstance("HKDF-SHA256")
    val extract =
      HKDFParameterSpec.ofExtract().addIKM(sharedSecret).addSalt(bytes(salt)).addSalt(SALT)
    fun expand(info: String, length: Int): ByteArray =
      kdf.deriveData(extract.thenExpand(info.toByteArray(Charsets.UTF_8), length))

    val serverToClient = expand("a_to_b;$connection", 16)
    val clientToServer = expand("b_to_a;$connection", 16)
    val authKey = expand("authenticate;$auth", 32)
    val integrityKey = expand("verify;$auth", 32)

    val signature =
      hmac(
        integrityKey,
        ByteBuffer.allocate(4).putInt(protocol).array(),
        bytes(salt),
        byteArrayOf(if (authenticate) 1 else 2),
        serverName.toByteArray(Charsets.UTF_8),
        serverPublic,
        clientName.toByteArray(Charsets.UTF_8),
        clientPublic,
      )
    val serverId = base32Hex(hmac(authKey, serverPublic, clientPublic).copyOf(25))

    // the IVs come from the signature: server to client first, then the other
    val ivs = Random(signature.contentHashCode().toLong())
    val serverToClientIv = ByteArray(16).also(ivs::nextBytes)
    val clientToServerIv = ByteArray(16).also(ivs::nextBytes)
    return Keys(
      serverToClient,
      serverToClientIv,
      clientToServer,
      clientToServerIv,
      signature,
      serverId,
    )
  }

  /** HMAC-SHA256 over [parts] joined by '+'. */
  private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val joined = ByteArrayOutputStream()
    parts.forEachIndexed { index, part ->
      if (index > 0) joined.write(SEPARATOR)
      joined.write(part)
    }
    return Mac.getInstance("HmacSHA256")
      .apply { init(SecretKeySpec(key, "HmacSHA256")) }
      .doFinal(joined.toByteArray())
  }

  /** RFC 4648 base32 with the extended hex alphabet, whole 5-byte groups only. */
  fun base32Hex(data: ByteArray): String {
    val out = StringBuilder()
    for (group in 0 until data.size / 5) {
      var bits = 0L
      for (i in 0 until 5) bits = (bits shl 8) or (data[group * 5 + i].toLong() and 0xFF)
      for (shift in 35 downTo 0 step 5) out.append(BASE32_HEX[((bits ushr shift) and 0x1F).toInt()])
    }
    return out.toString()
  }

  private fun bytes(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()
}
