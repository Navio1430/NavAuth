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

package integration.redis

import java.time.Duration
import java.util.UUID
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import pl.spcode.navauth.common.config.RedisConfig

/** A throwaway Redis with a password, as recommended for production. */
class RedisTestServer : AutoCloseable {

  val container: GenericContainer<*> =
    GenericContainer(DockerImageName.parse("redis:7.4-alpine"))
      .withExposedPorts(6379)
      .withCommand("redis-server", "--requirepass", PASSWORD, "--save", "", "--appendonly", "no")
      .also { it.start() }

  /** A config of a proxy of a network of its own (unique key prefix). */
  fun config(
    keyPrefix: String = "navauth-test-${UUID.randomUUID()}:",
    username: String = "",
    password: String = PASSWORD,
  ) =
    RedisConfig().apply {
      enabled = true
      uri = "redis://${container.host}:${container.getMappedPort(6379)}"
      this.username = username
      this.password = password
      this.keyPrefix = keyPrefix
      commandTimeout = Duration.ofMillis(500)
    }

  /** Runs redis-cli as the admin; returns its output. */
  fun cli(vararg args: String): String =
    container.execInContainer("redis-cli", "-a", PASSWORD, "--no-auth-warning", *args).stdout.trim()

  /** Freezes Redis: connections stay open, nothing answers (a hung or unreachable server). */
  fun pause() {
    DockerClientFactory.instance().client().pauseContainerCmd(container.containerId).exec()
  }

  fun unpause() {
    DockerClientFactory.instance().client().unpauseContainerCmd(container.containerId).exec()
  }

  override fun close() {
    container.stop()
  }

  companion object {
    const val PASSWORD = "test-password-1"
  }
}

/** Polls [condition] until it holds or [timeout] passes. */
fun waitUntil(timeout: Duration = Duration.ofSeconds(15), condition: () -> Boolean) {
  val deadline = System.nanoTime() + timeout.toNanos()
  while (!condition()) {
    if (System.nanoTime() > deadline) throw AssertionError("condition not met within $timeout")
    Thread.sleep(50)
  }
}
