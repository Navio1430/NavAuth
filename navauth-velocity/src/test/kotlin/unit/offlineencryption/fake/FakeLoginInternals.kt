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

import com.velocitypowered.api.proxy.Player
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.embedded.EmbeddedChannel
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import pl.spcode.navauth.velocity.infra.offlineencryption.VelocityLoginInternals

/** The request NavAuth sends, as the fake internals build it. */
data class SentRequest(
  val publicKey: ByteArray,
  val verifyToken: ByteArray,
  val authenticate: Boolean,
)

/** The client's answer: both fields encrypted with the request's public key. */
class ReceivedResponse(val sharedSecret: ByteArray, val verifyToken: ByteArray)

/** A connection of [FakeLoginInternals]: an embedded channel with Velocity's handler names. */
class FakeConnection(
  val channel: EmbeddedChannel,
  var loginState: Boolean = true,
  var beforeLoginSuccess: Boolean = true,
) {
  /** Packets that reached Velocity's handler (`handler`). */
  val received = mutableListOf<Any>()

  init {
    channel
      .pipeline()
      .addLast(
        FakeLoginInternals.HANDLER,
        object : ChannelInboundHandlerAdapter() {
          override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
            received += msg
          }
        },
      )
  }
}

/**
 * Velocity's login internals without Velocity: the cipher it switches on is AES/CFB8 with the
 * secret as key and IV, as Velocity's and the client's, on raw bytes in front of the pipeline.
 */
class FakeLoginInternals : VelocityLoginInternals {
  override val handlerName = HANDLER
  override val cipherDecoderName = "cipher-decoder"
  override val compressionDecoderName = "compression-decoder"

  val connections = mutableMapOf<Player, FakeConnection>()
  var enabledSecrets = mutableListOf<ByteArray>()
  var failOnEnable: Throwable? = null
  var failOnRequest: Throwable? = null

  override fun connectionOf(player: Player): Any? = connections[player]

  override fun channelOf(connection: Any): Channel = (connection as FakeConnection).channel

  override fun isInLoginState(connection: Any) = (connection as FakeConnection).loginState

  override fun isBeforeLoginSuccess(connection: Any) =
    (connection as FakeConnection).beforeLoginSuccess

  override fun newEncryptionRequest(publicKey: ByteArray, verifyToken: ByteArray): Any {
    failOnRequest?.let { throw it }
    return SentRequest(publicKey.copyOf(), verifyToken.copyOf(), authenticate = false)
  }

  override fun isEncryptionResponse(packet: Any) =
    packet is ReceivedResponse || packet is ReceivedKeyResponse

  override fun sharedSecretOf(response: Any) = (response as ReceivedResponse).sharedSecret

  override fun verifyTokenOf(response: Any) = (response as ReceivedResponse).verifyToken

  override fun enableEncryption(connection: Any, sharedSecret: ByteArray) {
    failOnEnable?.let { throw it }
    enabledSecrets += sharedSecret.copyOf()
    val pipeline = (connection as FakeConnection).channel.pipeline()
    pipeline.addFirst("cipher-encoder", CipherEncoder(aes(Cipher.ENCRYPT_MODE, sharedSecret)))
    pipeline.addFirst(cipherDecoderName, CipherDecoder(aes(Cipher.DECRYPT_MODE, sharedSecret)))
  }

  companion object {
    const val HANDLER = "handler"

    fun transform(cipher: Cipher, buffer: ByteBuf): ByteBuf {
      val bytes = ByteArray(buffer.readableBytes()).also { buffer.readBytes(it) }
      buffer.release()
      return Unpooled.wrappedBuffer(cipher.update(bytes))
    }

    /** AES/CFB8 with the shared secret as key and IV, as Minecraft uses it. */
    fun aes(mode: Int, secret: ByteArray): Cipher = aes(mode, secret, secret)

    /** AES/CFB8 with [key] and [iv]. */
    fun aes(mode: Int, key: ByteArray, iv: ByteArray): Cipher =
      Cipher.getInstance("AES/CFB8/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
      }
  }

  class CipherDecoder(private val cipher: Cipher) : ChannelInboundHandlerAdapter() {
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
      ctx.fireChannelRead(if (msg is ByteBuf) transform(cipher, msg) else msg)
    }
  }

  class CipherEncoder(private val cipher: Cipher) : ChannelOutboundHandlerAdapter() {
    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
      ctx.write(if (msg is ByteBuf) transform(cipher, msg) else msg, promise)
    }
  }
}
