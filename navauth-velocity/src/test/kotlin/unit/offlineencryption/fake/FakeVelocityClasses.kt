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

import com.velocitypowered.api.network.ProtocolVersion
import com.velocitypowered.api.proxy.Player
import io.netty.buffer.ByteBuf
import io.netty.channel.Channel

// Classes shaped like Velocity's own (same member names and types), for the reflective lookup.

enum class FakeState {
  HANDSHAKE,
  LOGIN,
  PLAY,
}

enum class FakeDirection {
  SERVERBOUND,
  CLIENTBOUND,
}

object FakeConnections {
  const val HANDLER = "handler"
  const val CIPHER_DECODER = "cipher-decoder"
  const val COMPRESSION_DECODER = "compression-decoder"
}

enum class FakeLoginState {
  START,
  SUCCESS_SENT,
  ACKNOWLEDGED,
}

/**
 * Shaped like Velocity's login session handler: its private state says whether Login Success was
 * sent.
 */
class FakeAuthSessionHandler(@Suppress("unused") private val loginState: FakeLoginState)

class FakeMinecraftConnection(private val channel: Channel, var currentState: FakeState) {
  var secret: ByteArray? = null
  var sessionHandler: Any? = FakeAuthSessionHandler(FakeLoginState.START)

  fun getChannel(): Channel = channel

  fun getState(): FakeState = currentState

  fun getActiveSessionHandler(): Any? = sessionHandler

  fun enableEncryption(secret: ByteArray) {
    this.secret = secret.copyOf()
  }
}

abstract class FakeConnectedPlayer : Player {
  abstract fun getConnection(): FakeMinecraftConnection
}

/** Encodes the way Velocity's Encryption Request does from Minecraft 1.8 on. */
class FakeEncryptionRequestPacket {
  private var serverId = ""
  private var publicKey = ByteArray(0)
  private var verifyToken = ByteArray(0)
  private var shouldAuthenticate = true

  val authenticates: Boolean
    get() = shouldAuthenticate

  fun setPublicKey(publicKey: ByteArray) {
    this.publicKey = publicKey
  }

  fun setVerifyToken(verifyToken: ByteArray) {
    this.verifyToken = verifyToken
  }

  fun encode(buf: ByteBuf, direction: FakeDirection, version: ProtocolVersion) {
    buf.writeByte(serverId.length)
    buf.writeByte(publicKey.size).writeBytes(publicKey)
    buf.writeByte(verifyToken.size).writeBytes(verifyToken)
    if (version.noLessThan(ProtocolVersion.MINECRAFT_1_20_5)) {
      buf.writeBoolean(shouldAuthenticate)
    }
  }
}

class FakeEncryptionResponsePacket(
  private val sharedSecret: ByteArray,
  private val verifyToken: ByteArray,
) {
  fun getSharedSecret(): ByteArray = sharedSecret

  fun getVerifyToken(): ByteArray = verifyToken
}

// Variants a future Velocity could have: each must make the lookup fail, never throw.

class RequestWithoutAuthenticateField {
  fun setPublicKey(publicKey: ByteArray) {}

  fun setVerifyToken(verifyToken: ByteArray) {}

  fun encode(buf: ByteBuf, direction: FakeDirection, version: ProtocolVersion) {}
}

class RequestWithIntAuthenticateField {
  @Suppress("unused") private var shouldAuthenticate = 1

  fun setPublicKey(publicKey: ByteArray) {}

  fun setVerifyToken(verifyToken: ByteArray) {}

  fun encode(buf: ByteBuf, direction: FakeDirection, version: ProtocolVersion) {}
}

/** Has the field, but the encoded packet does not follow it (always "authenticate"). */
class RequestIgnoringAuthenticateField {
  @Suppress("unused") private var shouldAuthenticate = true

  fun setPublicKey(publicKey: ByteArray) {}

  fun setVerifyToken(verifyToken: ByteArray) {}

  fun encode(buf: ByteBuf, direction: FakeDirection, version: ProtocolVersion) {
    buf.writeBoolean(true)
  }
}

class RequestThrowingOnEncode {
  @Suppress("unused") private var shouldAuthenticate = true

  fun setPublicKey(publicKey: ByteArray) {}

  fun setVerifyToken(verifyToken: ByteArray) {}

  fun encode(buf: ByteBuf, direction: FakeDirection, version: ProtocolVersion) {
    throw IllegalStateException("encoder changed")
  }
}

class ConnectionWithoutEnableEncryption(private val channel: Channel) {
  fun getChannel(): Channel = channel

  fun getState(): FakeState = FakeState.LOGIN
}

abstract class PlayerOfConnectionWithoutEnableEncryption : Player {
  abstract fun getConnection(): ConnectionWithoutEnableEncryption
}

class AuthSessionHandlerWithoutState

class ResponseWithoutSecret {
  fun getVerifyToken(): ByteArray = ByteArray(0)
}
