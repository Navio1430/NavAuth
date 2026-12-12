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

package pl.spcode.navauth.loader

import com.google.inject.Injector
import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.event.connection.PostLoginEvent
import com.velocitypowered.api.event.connection.PreLoginEvent
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.proxy.InboundConnection
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import org.slf4j.Logger
import pl.spcode.navauth.loader.library.LibraryLoadException

/** The standard jar fails closed when its libraries cannot be loaded (TESTING.md section V). */
class NavAuthLoaderTests :
  FunSpec({
    test("a failed start refuses every login and keeps the proxy running") {
      val eventManager = mockk<EventManager>(relaxed = true)
      val proxy = mockk<ProxyServer>(relaxed = true)
      every { proxy.eventManager } returns eventManager
      val logger = mockk<Logger>(relaxed = true)
      val dataDirectory = Files.createTempDirectory("navauth-loader")

      // the test class path has no library list: the start fails
      val loader = NavAuthLoader(proxy, logger, dataDirectory, mockk<Injector>())
      loader.onProxyInitialize(mockk<ProxyInitializeEvent>())

      verify { eventManager.register(loader, ofType(LoginRefusal::class)) }
      verify { logger.error(match<String> { it.contains("every login is refused") }) }
      verify(exactly = 0) { proxy.shutdown(any()) }
      verify(exactly = 0) { proxy.shutdown() }
      dataDirectory.toFile().deleteRecursively()
    }

    test("when logins cannot be refused the proxy shuts down") {
      val eventManager = mockk<EventManager>()
      every { eventManager.register(any(), any<Any>()) } throws IllegalStateException("no")
      val proxy = mockk<ProxyServer>(relaxed = true)
      every { proxy.eventManager } returns eventManager
      val dataDirectory = Files.createTempDirectory("navauth-loader")

      val loader = NavAuthLoader(proxy, mockk(relaxed = true), dataDirectory, mockk<Injector>())
      loader.onProxyInitialize(mockk<ProxyInitializeEvent>())

      verify { proxy.shutdown(any()) }
      dataDirectory.toFile().deleteRecursively()
    }

    test("the refusal denies every stage of a login") {
      val refusal = LoginRefusal()
      val connection = mockk<InboundConnection>(relaxed = true)
      val player = mockk<Player>(relaxed = true)

      val preLogin = PreLoginEvent(connection, "Steve")
      refusal.onPreLogin(preLogin)
      preLogin.result.isAllowed shouldBe false

      val login = LoginEvent(player)
      refusal.onLogin(login)
      login.result.isAllowed shouldBe false
      login.result.reasonComponent.get() shouldBe LoginRefusal.MESSAGE

      refusal.onPostLogin(PostLoginEvent(player))
      verify { player.disconnect(LoginRefusal.MESSAGE) }
    }

    test("the libraries are added through the plugin class loader's addPath") {
      val loader = RecordingClassLoader()
      val jars = listOf(Path.of("a.jar"), Path.of("b.jar"))

      PluginClasspath.addAll(loader, jars)

      loader.added shouldBe jars
    }

    test("a class loader without addPath fails with advice to use the fat jar") {
      shouldThrow<LibraryLoadException> {
          PluginClasspath.addAll(URLClassLoader(arrayOf<URL>()), listOf(Path.of("a.jar")))
        }
        .message shouldContain "use the fat NavAuth jar"
    }
  })

/** Like Velocity's plugin class loader: a URL class loader with a package-private addPath. */
class RecordingClassLoader : URLClassLoader(arrayOf<URL>()) {
  val added = mutableListOf<Path>()

  @Suppress("unused")
  private fun addPath(path: Path) {
    added.add(path)
  }
}
