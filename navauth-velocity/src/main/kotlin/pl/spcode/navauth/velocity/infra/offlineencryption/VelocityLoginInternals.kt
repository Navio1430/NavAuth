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

import com.velocitypowered.api.proxy.Player
import io.netty.channel.Channel

/**
 * What offline encryption needs from Velocity's own classes, which are not part of its API.
 * [ReflectiveVelocityLoginInternals] finds them in the running proxy; tests use fakes. A connection
 * is Velocity's connection object, typed [Any] because NavAuth does not compile against it.
 */
interface VelocityLoginInternals {

  /** Name of Velocity's own packet handler in the pipeline; NavAuth's handler goes before it. */
  val handlerName: String

  /** Name of the decrypting handler Velocity adds when a connection is encrypted. */
  val cipherDecoderName: String

  /** Name of the decompressing handler Velocity adds once compression is on. */
  val compressionDecoderName: String

  /** Velocity's connection of [player], or `null` when [player] is not Velocity's own object. */
  fun connectionOf(player: Player): Any?

  fun channelOf(connection: Any): Channel

  /** Whether [connection]'s protocol state is LOGIN. */
  fun isInLoginState(connection: Any): Boolean

  /**
   * Whether Velocity's login of [connection] has not sent Login Success yet: its active session
   * handler is Velocity's login handler, in its first state. From 1.20.2 on, the protocol state
   * stays LOGIN until the client acknowledges Login Success, so [isInLoginState] alone cannot tell.
   */
  fun isBeforeLoginSuccess(connection: Any): Boolean

  /**
   * A new Encryption Request packet with [publicKey] (X.509) and [verifyToken] that tells the
   * client not to authenticate with Mojang (Minecraft 1.20.5+).
   */
  fun newEncryptionRequest(publicKey: ByteArray, verifyToken: ByteArray): Any

  fun isEncryptionResponse(packet: Any): Boolean

  /** The RSA-encrypted shared secret of an Encryption Response. */
  fun sharedSecretOf(response: Any): ByteArray

  /** The RSA-encrypted verify token of an Encryption Response. */
  fun verifyTokenOf(response: Any): ByteArray

  /**
   * Switches [connection] to AES/CFB8 with [sharedSecret] in both directions, with Velocity's own
   * cipher (the one premium connections get). Runs on the connection's event loop.
   */
  fun enableEncryption(connection: Any, sharedSecret: ByteArray)
}
