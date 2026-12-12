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
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** How an [EncryptionExchange] ended. */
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
 * One offline encryption of one connection, without Mojang: the checks before the request, the
 * request, the timeout and the end. Subclasses build the request and read the client's packets:
 * [OfflineEncryptionExchange] (Minecraft 1.20.5 to 26.3, RSA) and [OfflineKeyExchange] (26.4, key
 * exchange). Runs on the connection's event loop ([start]); [result] completes exactly once.
 *
 * The handler sits before Velocity's own packet handler while the exchange runs: it takes the
 * packets of the exchange ([isExchangePacket]) and passes every other packet on unchanged.
 */
abstract class EncryptionExchange(
  protected val internals: VelocityLoginInternals,
  protected val connection: Any,
  protected val channel: Channel,
  private val timeout: Duration,
) : ChannelInboundHandlerAdapter() {

  val result = CompletableFuture<ExchangeResult>()

  private var timeoutTask: io.netty.util.concurrent.Future<*>? = null
  private var finished = false
  private var requestSent = false

  /** The Encryption Request. Called once, on the event loop, before anything is written. */
  protected abstract fun newRequest(): Any

  /** Whether [packet] belongs to the exchange; other packets go on to Velocity. */
  protected abstract fun isExchangePacket(packet: Any): Boolean

  /**
   * Reads a packet of the exchange: the exchange's result, or `null` when it waits for more. A
   * thrown error fails the exchange.
   */
  protected abstract fun read(packet: Any): ExchangeResult?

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
          pipeline.get(OfflineEncryptionExchange.HANDLER_NAME) != null -> "an exchange runs already"
          else -> null
        }
      if (notReady != null) {
        finish(ExchangeResult.NotSent(notReady))
        return
      }
      val request = newRequest()
      pipeline.addBefore(internals.handlerName, OfflineEncryptionExchange.HANDLER_NAME, this)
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
    if (finished || !isExchangePacket(msg)) {
      ctx.fireChannelRead(msg)
      return
    }
    try {
      read(msg)?.let(::finish)
    } catch (e: Throwable) {
      finish(ExchangeResult.Failed("unexpected error", e))
    } finally {
      ReferenceCountUtil.release(msg)
    }
  }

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

  /** Ends the exchange (once): cancels the timeout, removes the handler, completes [result]. */
  protected fun finish(outcome: ExchangeResult) {
    if (finished) return
    finished = true
    timeoutTask?.cancel(false)
    timeoutTask = null
    if (channel.pipeline().context(this) != null) {
      channel.pipeline().remove(this)
    }
    result.complete(outcome)
  }
}
