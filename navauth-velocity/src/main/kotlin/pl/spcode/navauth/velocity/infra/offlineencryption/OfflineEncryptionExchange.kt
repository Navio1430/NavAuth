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
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.util.ReferenceCountUtil
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

/** How an [OfflineEncryptionExchange] ended. */
sealed interface ExchangeResult {

  /** The connection is encrypted. */
  data object Encrypted : ExchangeResult

  /**
   * Nothing was sent to the client (the connection was not in the expected state, or NavAuth failed
   * before sending): the player continues unencrypted, as without the feature.
   */
  data class NotSent(val reason: String, val cause: Throwable? = null) : ExchangeResult

  /**
   * The request was sent but the exchange failed. The client has switched, or is switching, to
   * encryption, so the connection cannot continue: the caller disconnects the player.
   */
  data class Failed(val reason: String, val cause: Throwable? = null) : ExchangeResult

  /** The client left during the exchange. */
  data object Closed : ExchangeResult
}

/**
 * One offline encryption of one connection, Minecraft 1.20.5 to 26.3: NavAuth sends an Encryption
 * Request that tells the client not to authenticate with Mojang, takes the client's Encryption
 * Response, checks the verify token and switches Velocity's cipher on with the client's secret.
 * Runs on the connection's event loop ([start]); [result] completes exactly once.
 *
 * The handler sits before Velocity's own packet handler while the exchange runs: it takes the
 * Encryption Response and passes every other packet on unchanged.
 */
class OfflineEncryptionExchange(
  private val internals: VelocityLoginInternals,
  private val connection: Any,
  private val channel: Channel,
  private val keyPair: KeyPair,
  random: SecureRandom,
  private val timeout: Duration = TIMEOUT,
) : ChannelInboundHandlerAdapter() {

  val result = CompletableFuture<ExchangeResult>()

  private val verifyToken = ByteArray(VERIFY_TOKEN_LENGTH).also(random::nextBytes)
  private var timeoutTask: io.netty.util.concurrent.Future<*>? = null
  private var finished = false
  private var requestSent = false

  /** Checks the connection, then sends the request. Call on the connection's event loop. */
  fun start() {
    try {
      if (!channel.isActive) {
        finish(ExchangeResult.Closed)
        return
      }
      val pipeline = channel.pipeline()
      val notReady =
        when {
          !internals.isInLoginState(connection) -> "the connection is not in the login state"
          !internals.isBeforeLoginSuccess(connection) ->
            "Velocity's login is past its start (Login Success may be sent already)"
          pipeline.get(internals.cipherDecoderName) != null -> "the connection is encrypted already"
          pipeline.get(internals.compressionDecoderName) != null ->
            "compression is on already (Velocity's login order changed)"
          pipeline.get(internals.handlerName) == null -> "Velocity's packet handler is missing"
          pipeline.get(HANDLER_NAME) != null -> "an exchange runs already"
          else -> null
        }
      if (notReady != null) {
        finish(ExchangeResult.NotSent(notReady))
        return
      }
      val request = internals.newEncryptionRequest(keyPair.public.encoded, verifyToken)
      pipeline.addBefore(internals.handlerName, HANDLER_NAME, this)
      timeoutTask =
        channel
          .eventLoop()
          .schedule(
            { finish(ExchangeResult.Failed("no answer within ${timeout.toSeconds()} s")) },
            timeout.toMillis(),
            TimeUnit.MILLISECONDS,
          )
      requestSent = true
      channel.writeAndFlush(request).addListener { write ->
        // the encoder refused it: nothing reached the client (a broken connection closes instead)
        if (!write.isSuccess && channel.isActive) {
          finish(ExchangeResult.NotSent("the request could not be encoded", write.cause()))
        }
      }
    } catch (e: Throwable) {
      finish(
        if (requestSent) ExchangeResult.Failed("unexpected error", e)
        else ExchangeResult.NotSent("unexpected error", e)
      )
    }
  }

  override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
    if (finished || !internals.isEncryptionResponse(msg)) {
      ctx.fireChannelRead(msg)
      return
    }
    try {
      finish(answer(msg))
    } finally {
      ReferenceCountUtil.release(msg)
    }
  }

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

  override fun channelInactive(ctx: ChannelHandlerContext) {
    finish(ExchangeResult.Closed)
    ctx.fireChannelInactive()
  }

  override fun handlerRemoved(ctx: ChannelHandlerContext) {
    when {
      // the pipeline is torn down: the connection closed before the exchange ended
      !channel.isActive -> finish(ExchangeResult.Closed)
      // something else removed the handler: Velocity would get the answer it cannot read
      requestSent -> finish(ExchangeResult.Failed("the exchange's handler was removed"))
      else -> finish(ExchangeResult.NotSent("the exchange's handler was removed"))
    }
  }

  private fun finish(outcome: ExchangeResult) {
    if (finished) return
    finished = true
    timeoutTask?.cancel(false)
    timeoutTask = null
    if (channel.pipeline().context(this) != null) {
      channel.pipeline().remove(this)
    }
    result.complete(outcome)
  }

  companion object {
    /** Name of the exchange's handler in the connection's pipeline. */
    const val HANDLER_NAME = "navauth-offline-encryption"

    /**
     * How long the client has to answer. Below the 15 s lifetime of the handshake session (PreLogin
     * to PostLogin) and Velocity's default 30 s read timeout; a client answers in one round trip.
     */
    val TIMEOUT: Duration = Duration.ofSeconds(10)

    /** Same length as Velocity's own verify token. */
    const val VERIFY_TOKEN_LENGTH = 4

    /** AES-128: the only key length the client uses. */
    const val SHARED_SECRET_LENGTH = 16
  }
}
