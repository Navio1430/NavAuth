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

import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.SecureRandom

/**
 * What the Minecraft 26.4 key exchange needs from Velocity's own classes, on top of
 * [VelocityLoginInternals]: Velocity's X25519 key exchange, its 26.4 packets and its cipher with a
 * key and IV per direction. [ReflectiveVelocityKeyExchangeInternals] finds them in a Velocity build
 * that supports 26.4; tests use fakes.
 */
interface VelocityKeyExchangeInternals {

  /** A new X25519 key pair (Velocity's). */
  fun newKeyPair(random: SecureRandom): KeyPair

  /**
   * A new 26.4 Encryption Request with [serverId], [publicKey] (X.509) and [salt] that tells the
   * client not to authenticate with Mojang.
   */
  fun newKeyRequest(serverId: String, publicKey: ByteArray, salt: Long): Any

  /** The client's X25519 public key (X.509) of a 26.4 Encryption Response. */
  fun clientKeyOf(response: Any): ByteArray

  /** The client's signature over the key exchange of a 26.4 Encryption Response. */
  fun signatureOf(response: Any): ByteArray

  /**
   * The keys of the session, derived as Velocity derives them for a client that was told not to
   * authenticate. [username] is the name of the client's Login Start packet, [protocol] its
   * protocol number.
   *
   * @throws GeneralSecurityException when [clientKey] is not a valid X25519 key
   */
  fun sessionKeys(
    keyPair: KeyPair,
    serverId: String,
    clientKey: ByteArray,
    username: String,
    protocol: Int,
    salt: Long,
  ): SessionKeys

  /** A new Apply Options packet that tells the client to switch encryption on. */
  fun newApplyEncryption(): Any

  fun isOptionsApplied(packet: Any): Boolean

  /**
   * Switches [connection] to AES/CFB8 with the [keys] of each direction, with Velocity's own cipher
   * (the one premium 26.4 connections get). Runs on the connection's event loop.
   */
  fun enableEncryption(connection: Any, keys: SessionKeys)

  /**
   * Keys of one session: [expectedSignature] is what the client must have signed; [velocityKeys] is
   * Velocity's own object, handed back to [enableEncryption].
   */
  class SessionKeys(val expectedSignature: ByteArray, val velocityKeys: Any)
}
