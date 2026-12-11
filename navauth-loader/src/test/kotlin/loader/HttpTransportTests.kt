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

package loader

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import pl.spcode.navauth.loader.library.HttpTransport

/** Downloads give up on silent repositories (TESTING.md section V). */
class HttpTransportTests :
  FunSpec({
    lateinit var server: HttpServer
    lateinit var base: String
    val release = CountDownLatch(1)
    var userAgent: String? = null

    beforeSpec {
      server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
      server.createContext("/ok") { exchange ->
        userAgent = exchange.requestHeaders.getFirst("User-Agent")
        val body = "library".toByteArray()
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
      server.createContext("/stall") { exchange ->
        exchange.sendResponseHeaders(200, 100)
        exchange.responseBody.write(ByteArray(10))
        exchange.responseBody.flush()
        release.await(10, TimeUnit.SECONDS)
        exchange.close()
      }
      server.executor = java.util.concurrent.Executors.newCachedThreadPool()
      server.start()
      base = "http://127.0.0.1:${server.address.port}"
    }

    afterSpec {
      release.countDown()
      server.stop(0)
    }

    val transport = HttpTransport("NavAuth/test", Duration.ofSeconds(2), Duration.ofMillis(500))

    test("a file is read and the user agent names NavAuth") {
      transport.open(URI.create("$base/ok")).use { String(it.readAllBytes()) } shouldBe "library"
      userAgent shouldBe "NavAuth/test"
    }

    test("a missing file is an error with the HTTP status") {
      shouldThrow<IOException> { transport.open(URI.create("$base/missing")) }.message shouldContain
        "HTTP 404"
    }

    test("a repository that stops sending is given up after the read timeout") {
      val start = System.nanoTime()
      shouldThrow<IOException> {
        transport.open(URI.create("$base/stall")).use { it.readAllBytes() }
      }
      Duration.ofNanos(System.nanoTime() - start).toMillis() shouldBeLessThan 5_000L
    }
  })
