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

package pl.spcode.navauth.common.infra.redis

import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisChannelHandler
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisConnectionStateListener
import io.lettuce.core.RedisURI
import io.lettuce.core.ScanArgs
import io.lettuce.core.ScanCursor
import io.lettuce.core.SetArgs
import io.lettuce.core.SocketOptions
import io.lettuce.core.TimeoutOptions
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.api.async.RedisAsyncCommands
import io.lettuce.core.codec.StringCodec
import io.lettuce.core.pubsub.RedisPubSubAdapter
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection
import io.lettuce.core.resource.ClientResources
import io.lettuce.core.resource.DefaultClientResources
import java.net.SocketAddress
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.config.RedisConfig

/**
 * [SharedRedis] over Lettuce: one connection for commands, one for the invalidation channel. It
 * connects in the background and retries until it succeeds, so NavAuth starts while Redis is down;
 * Lettuce reconnects on its own afterwards. Commands fail fast while disconnected, are bounded by
 * `commandTimeout`, and a [CircuitBreaker] stops asking after repeated failures.
 */
class LettuceRedis(private val config: RedisConfig) : SharedRedis {

  private val logger: Logger = LoggerFactory.getLogger(LettuceRedis::class.java)

  private val prefix: String =
    config.keyPrefix.ifBlank {
      logger.warn("redis.yml: keyPrefix is empty, using {}", DEFAULT_PREFIX)
      DEFAULT_PREFIX
    }
  private val channel = prefix + CHANNEL
  private val address = RedisAddress.masked(config.uri)
  private val secrets = listOf(config.password) + RedisAddress.userInfoSecrets(config.uri)
  private val commandTimeout: Duration =
    config.commandTimeout.takeIf { !it.isNegative && !it.isZero } ?: Duration.ofMillis(500)

  private val executor: ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor { task ->
      Thread(task, "NavAuth Redis").apply { isDaemon = true }
    }
  private val listeners = CopyOnWriteArrayList<SharedRedis.Listener>()
  private val breaker =
    CircuitBreaker(
      onOpen = {
        logger.warn(
          "Redis at {} is failing; NavAuth works without it and tries again in 30 s",
          address,
        )
      },
      onClose = { logger.info("Redis at {} answers again", address) },
    )

  @Volatile private var resources: ClientResources? = null
  @Volatile private var client: RedisClient? = null
  @Volatile private var connection: StatefulRedisConnection<String, String>? = null
  @Volatile private var pubSub: StatefulRedisPubSubConnection<String, String>? = null
  @Volatile private var subscribedFlag = false
  @Volatile private var closed = false
  private var connectAttempts = 0

  private val hits = AtomicLong()
  private val misses = AtomicLong()
  private val failures = AtomicLong()

  override val enabled = true

  override val subscribed: Boolean
    get() = subscribedFlag

  override fun start() {
    executor.execute { connect() }
  }

  private fun connect() {
    if (closed) return
    var commands: StatefulRedisConnection<String, String>? = null
    var subscriber: StatefulRedisPubSubConnection<String, String>? = null
    try {
      val redisUri = redisUri()
      val clientResources =
        resources
          ?: DefaultClientResources.builder()
            .ioThreadPoolSize(2)
            .computationThreadPoolSize(2)
            .build()
            .also { resources = it }
      val redisClient =
        client
          ?: RedisClient.create(clientResources, redisUri).also {
            it.options = clientOptions()
            it.addListener(connectionStateListener())
            client = it
          }
      commands = redisClient.connect(StringCodec.UTF8)
      subscriber = redisClient.connectPubSub(StringCodec.UTF8)
      subscriber.addListener(
        object : RedisPubSubAdapter<String, String>() {
          override fun message(channel: String, message: String) {
            if (channel == this@LettuceRedis.channel) dispatchMessage(message)
          }

          override fun subscribed(channel: String, count: Long) {
            if (channel == this@LettuceRedis.channel) setSubscribed(true)
          }
        }
      )
      connection = commands
      pubSub = subscriber
      subscriber.async().subscribe(channel)
      logger.info("Connected to Redis at {}", address)
      executor.scheduleWithFixedDelay({ healthCheck() }, 5, 5, TimeUnit.SECONDS)
    } catch (e: Exception) {
      runCatching { subscriber?.close() }
      runCatching { commands?.close() }
      connectAttempts++
      val delay = minOf(30L, 2L shl minOf(connectAttempts - 1, 4))
      if (connectAttempts == 1) {
        logger.warn(
          "Could not connect to Redis at {} ({}); NavAuth works without it and keeps trying",
          address,
          describe(e),
        )
      } else {
        logger.debug("Redis at {} still unreachable: {}", address, describe(e))
      }
      if (!closed) executor.schedule({ connect() }, delay, TimeUnit.SECONDS)
    }
  }

  private fun redisUri(): RedisURI {
    val builder = RedisURI.builder(RedisURI.create(config.uri.trim()))
    if (config.username.isNotEmpty()) {
      builder.withAuthentication(config.username, config.password)
    } else if (config.password.isNotEmpty()) {
      builder.withPassword(config.password as CharSequence)
    }
    return builder
      .withDatabase(config.database)
      .withTimeout(commandTimeout)
      .withClientName("navauth")
      .build()
  }

  private fun clientOptions(): ClientOptions =
    ClientOptions.builder()
      .autoReconnect(true)
      .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
      .timeoutOptions(TimeoutOptions.enabled(commandTimeout))
      .socketOptions(
        SocketOptions.builder()
          .connectTimeout(config.connectTimeout)
          .keepAlive(
            SocketOptions.KeepAliveOptions.builder()
              .enable()
              .idle(Duration.ofSeconds(30))
              .interval(Duration.ofSeconds(10))
              .count(3)
              .build()
          )
          .build()
      )
      .build()

  private fun connectionStateListener() =
    object : RedisConnectionStateListener {
      override fun onRedisDisconnected(connection: RedisChannelHandler<*, *>) {
        if (connection === pubSub) setSubscribed(false)
      }

      override fun onRedisConnected(connection: RedisChannelHandler<*, *>, address: SocketAddress) {
        // Lettuce subscribes again after a reconnect; [subscribed] follows its confirmation
      }
    }

  /** Notices a subscription that was lost without a disconnect, and asks for it again. */
  private fun healthCheck() {
    val subscriber = pubSub ?: return
    try {
      subscriber
        .async()
        .ping()
        .toCompletableFuture()
        .get(commandTimeout.toMillis(), TimeUnit.MILLISECONDS)
      if (!subscribedFlag && subscriber.isOpen) subscriber.async().subscribe(channel)
    } catch (e: Exception) {
      if (subscribedFlag) {
        logger.debug("Redis health check failed: {}", describe(e))
      }
      setSubscribed(false)
    }
  }

  private fun setSubscribed(value: Boolean) {
    synchronized(this) {
      if (subscribedFlag == value) return
      subscribedFlag = value
    }
    if (value) {
      logger.info("Listening to cache invalidations of other proxies over Redis")
    } else if (!closed) {
      logger.warn("Lost the Redis subscription; caches keep entries only briefly until it is back")
    }
    listeners.forEach { listener ->
      runCatching { listener.onSubscriptionChange(value) }
        .onFailure { logger.warn("A Redis subscription listener failed", it) }
    }
  }

  private fun dispatchMessage(message: String) {
    listeners.forEach { listener ->
      runCatching { listener.onMessage(message) }
        .onFailure { logger.warn("A Redis message listener failed", it) }
    }
  }

  override fun get(key: String): RedisValue? {
    if (TransactionManager.currentOrNull() != null) {
      // never hold a database connection while waiting for Redis
      logger.debug("Redis read of {} skipped inside a database transaction", key)
      return null
    }
    val commands = connection ?: return null
    if (!breaker.allowRequest()) return null
    return try {
      val async = commands.async()
      val fullKey = prefix + key
      val value = async.get(fullKey)
      val ttl = async.pttl(fullKey)
      // one deadline for both answers: the whole read takes at most commandTimeout
      val deadline = System.nanoTime() + commandTimeout.toNanos()
      val result = value.toCompletableFuture().get(nanosLeft(deadline), TimeUnit.NANOSECONDS)
      val remaining = ttl.toCompletableFuture().get(nanosLeft(deadline), TimeUnit.NANOSECONDS)
      breaker.recordSuccess()
      if (result == null || remaining == -2L) {
        misses.incrementAndGet()
        null
      } else {
        hits.incrementAndGet()
        RedisValue(result, if (remaining >= 0) Duration.ofMillis(remaining) else null)
      }
    } catch (e: Exception) {
      if (e is InterruptedException) Thread.currentThread().interrupt()
      onFailure("read", e)
      null
    }
  }

  private fun nanosLeft(deadline: Long): Long = (deadline - System.nanoTime()).coerceAtLeast(0)

  override fun set(key: String, value: String, ttl: Duration) {
    if (ttl.isZero || ttl.isNegative) return
    send("write") { it.set(prefix + key, value, SetArgs.Builder.px(ttl.toMillis())) }
  }

  override fun delete(key: String) {
    send("delete") { it.unlink(prefix + key) }
  }

  override fun publish(message: String) {
    send("publish") { it.publish(channel, message) }
  }

  override fun deleteByPrefix(keyPrefix: String) {
    val commands = connection ?: return
    executor.execute {
      try {
        val sync = commands.sync()
        val match = ScanArgs.Builder.matches(escapeGlob(prefix + keyPrefix) + "*").limit(500)
        var cursor = sync.scan(ScanCursor.INITIAL, match)
        while (true) {
          if (cursor.keys.isNotEmpty()) sync.unlink(*cursor.keys.toTypedArray())
          if (cursor.isFinished) break
          cursor = sync.scan(cursor, match)
        }
        breaker.recordSuccess()
      } catch (e: Exception) {
        onFailure("delete", e)
      }
    }
  }

  private fun <T> send(
    what: String,
    command: (RedisAsyncCommands<String, String>) -> CompletionStage<T>,
  ) {
    val commands = connection ?: return
    if (!breaker.allowRequest()) return
    try {
      command(commands.async()).whenComplete { _, error ->
        if (error == null) breaker.recordSuccess() else onFailure(what, error)
      }
    } catch (e: Exception) {
      onFailure(what, e)
    }
  }

  private fun onFailure(what: String, error: Throwable) {
    failures.incrementAndGet()
    breaker.recordFailure()
    logger.debug("Redis {} failed: {}", what, describe(error))
  }

  /** Class names and messages of [error] and its causes, without secrets; never a stack trace. */
  private fun describe(error: Throwable): String =
    generateSequence(error) { it.cause }
      .take(4)
      .joinToString(" <- ") {
        "${it.javaClass.simpleName}: ${RedisAddress.sanitize(it.message, secrets)}"
      }

  override fun addListener(listener: SharedRedis.Listener) {
    listeners += listener
  }

  override fun stats() =
    RedisStats(
      enabled = true,
      connected = connection?.isOpen == true,
      subscribed = subscribedFlag,
      circuitOpen = breaker.isOpen,
      hits = hits.get(),
      misses = misses.get(),
      failures = failures.get(),
      address = address,
    )

  override fun close() {
    closed = true
    executor.shutdownNow()
    runCatching { pubSub?.close() }
    runCatching { connection?.close() }
    runCatching { client?.shutdown(Duration.ZERO, Duration.ofSeconds(2)) }
    runCatching { resources?.shutdown(0, 2, TimeUnit.SECONDS) }
    subscribedFlag = false
  }

  companion object {
    const val DEFAULT_PREFIX = "navauth:"
    const val CHANNEL = "invalidate:v1"

    /** [text] with the glob characters of Redis' MATCH escaped. */
    fun escapeGlob(text: String): String = text.replace(Regex("([\\\\*?\\[\\]])"), "\\\\$1")
  }
}
