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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import loader.TestJars.DirectEngines
import loader.TestJars.FakeTransport
import loader.TestJars.RecordingLog
import pl.spcode.navauth.loader.library.Digests
import pl.spcode.navauth.loader.library.LibraryLoadException
import pl.spcode.navauth.loader.library.LibraryLoader
import pl.spcode.navauth.loader.library.LibraryManifest
import pl.spcode.navauth.loader.library.LoaderSettings
import pl.spcode.navauth.loader.library.Repository

/** The standard jar's library loader (TESTING.md section V). */
class LibraryLoaderTests :
  FunSpec({
    val first = "https://first.example/maven2/"
    val second = "https://second.example/maven2/"
    val rules = TestJars.rules("com.example")

    lateinit var scratch: Path
    lateinit var directory: Path
    lateinit var transport: FakeTransport
    lateinit var engines: DirectEngines
    lateinit var log: RecordingLog
    lateinit var alpha: TestJars.TestLibrary
    lateinit var beta: TestJars.TestLibrary
    lateinit var asm: TestJars.TestLibrary
    lateinit var manifest: LibraryManifest

    beforeTest {
      scratch = Files.createTempDirectory("navauth-loader-test")
      directory = scratch.resolve("libraries")
      transport = FakeTransport()
      engines = DirectEngines(rules)
      log = RecordingLog()
      alpha = TestJars.library(scratch, "alpha", rules)
      beta = TestJars.library(scratch, "beta", rules)
      asm = TestJars.tool("asm", TestJars.jar("org/example/asm/A.txt" to "asm".toByteArray()))
      manifest = TestJars.manifest(rules, listOf(alpha, beta), listOf(asm))
    }

    afterTest { scratch.toFile().deleteRecursively() }

    fun settings(vararg repositories: String, download: Boolean = true) =
      LoaderSettings(repositories.map { Repository.parse(it) }, download)

    fun loader(settings: LoaderSettings = settings(first)) =
      LibraryLoader(manifest, directory, settings, transport, engines, log)

    fun serveAll(repository: String = first) {
      transport.serve(repository, alpha)
      transport.serve(repository, beta)
      transport.serve(repository, asm)
    }

    fun original(library: TestJars.TestLibrary): Path = directory.resolve(library.library.path())

    fun relocated(library: TestJars.TestLibrary): Path =
      directory.resolve("relocated").resolve(library.library.relocatedFile())

    test("first start downloads, relocates and returns the relocated jars in order") {
      serveAll()

      val classpath = loader().load()

      classpath shouldContainExactly listOf(relocated(alpha), relocated(beta))
      original(alpha).readBytes() shouldBe alpha.bytes
      Digests.jarContentDigest(relocated(beta)) shouldBe beta.library.relocatedDigest()
      engines.relocated shouldBe 2
      engines.toolJars.single() shouldContainExactly listOf(original(asm))
      TestJars.entries(relocated(alpha)).keys shouldContainExactlyInAnyOrder
        setOf(
          "META-INF/MANIFEST.MF",
          "pl/spcode/navauth/lib/com/example/alpha/Api.class",
          "pl/spcode/navauth/lib/com/example/alpha/data.txt",
          "META-INF/services/pl.spcode.navauth.lib.com.example.alpha.Api",
        )
    }

    test("a restart with matching files downloads and relocates nothing") {
      serveAll()
      loader().load()
      transport.requests.clear()
      engines = DirectEngines(rules)

      loader().load() shouldHaveSize 2

      transport.requests.shouldBeEmpty()
      engines.opened shouldBe 0
    }

    test("a library changed on disk is not used and is downloaded again") {
      serveAll()
      loader().load()
      val damaged = alpha.bytes.copyOf()
      damaged[damaged.size / 2] = (damaged[damaged.size / 2] + 1).toByte()
      original(alpha).writeBytes(damaged)
      transport.requests.clear()

      loader().load()

      original(alpha).readBytes() shouldBe alpha.bytes
      transport.requests.map { it.toString() } shouldContainExactly
        listOf(first + alpha.library.path())
      log.lines.any { it.startsWith("WARN") && it.contains("checksum mismatch on disk") } shouldBe
        true
    }

    test("a truncated library on disk is downloaded again") {
      serveAll()
      loader().load()
      original(beta).writeBytes(beta.bytes.copyOf(10))

      loader().load()

      original(beta).readBytes() shouldBe beta.bytes
      log.lines.any { it.contains("size 10 bytes instead of ${beta.bytes.size}") } shouldBe true
    }

    test("a download that does not match tries the next repository") {
      transport.serve(first, alpha, beta.bytes)
      transport.serve(first, beta)
      transport.serve(second, alpha)
      transport.serve(first, asm)

      loader(settings(first, second)).load()

      original(alpha).readBytes() shouldBe alpha.bytes
      log.lines.any {
        it.contains("from $first") && it.contains("trying the next repository")
      } shouldBe true
    }

    test("when no repository has a matching file the start fails and nothing is kept") {
      val tampered = alpha.bytes.copyOf().also { it[0] = (it[0] + 1).toByte() }
      transport.serve(first, alpha, tampered)
      transport.fail(second, alpha, "Read timed out")
      transport.serve(first, beta)

      val error = shouldThrow<LibraryLoadException> { loader(settings(first, second)).load() }

      error.message shouldContain "could not be downloaded"
      error.message shouldContain "$first: checksum mismatch"
      error.message shouldContain "$second: Read timed out"
      original(alpha).exists() shouldBe false
      Files.walk(directory).use { files ->
        files.filter { it.fileName.toString().endsWith(".navauth-tmp") }.count() shouldBe 0
      }
    }

    test("a download larger than pinned is refused") {
      transport.serve(first, alpha, alpha.bytes + ByteArray(100))
      transport.serve(first, beta)

      val error = shouldThrow<LibraryLoadException> { loader().load() }

      error.message shouldContain "larger than the expected ${alpha.bytes.size} bytes"
      original(alpha).exists() shouldBe false
    }

    test("an incomplete download is refused") {
      transport.serve(first, alpha, alpha.bytes.copyOf(alpha.bytes.size - 1))
      transport.serve(first, beta)

      val error = shouldThrow<LibraryLoadException> { loader().load() }

      error.message shouldContain "incomplete download"
    }

    test("with downloads off, missing libraries fail the start without network") {
      val error =
        shouldThrow<LibraryLoadException> { loader(settings(first, download = false)).load() }

      error.message shouldContain "download=false"
      error.message shouldContain alpha.library.path()
      transport.requests.shouldBeEmpty()
    }

    test("with downloads off, libraries already on disk are used") {
      serveAll()
      loader().load()
      transport.requests.clear()

      loader(settings(first, download = false)).load() shouldHaveSize 2

      transport.requests.shouldBeEmpty()
    }

    test("files put there by hand are used when they match") {
      original(alpha).parent.createDirectories()
      original(alpha).writeBytes(alpha.bytes)
      original(beta).parent.createDirectories()
      original(beta).writeBytes(beta.bytes)
      original(asm).parent.createDirectories()
      original(asm).writeBytes(asm.bytes)

      loader(settings(first, download = false)).load() shouldHaveSize 2

      transport.requests.shouldBeEmpty()
    }

    test("a changed relocated copy is prepared again from the verified library") {
      serveAll()
      loader().load()
      relocated(alpha).writeBytes(TestJars.jar("evil/Code.class" to ByteArray(4)))
      engines = DirectEngines(rules)
      transport.requests.clear()

      loader().load()

      engines.relocated shouldBe 1
      Digests.jarContentDigest(relocated(alpha)) shouldBe alpha.library.relocatedDigest()
      transport.requests.shouldBeEmpty()
    }

    test("a relocation that differs from the build fails the start") {
      serveAll()
      engines = DirectEngines(TestJars.rules("com.other"))

      val error = shouldThrow<LibraryLoadException> { loader().load() }

      error.message shouldContain "differs from the build"
      relocated(alpha).exists() shouldBe false
    }

    test("the relocator jars are downloaded only when something must be relocated") {
      serveAll()
      loader().load()
      Files.delete(original(asm))
      transport.requests.clear()

      loader().load()

      transport.requests.shouldBeEmpty()
      original(asm).exists() shouldBe false
    }

    test("files of other versions stay and are reported, temporary leftovers are deleted") {
      serveAll()
      loader().load()
      val old = directory.resolve("com/example/alpha/0.9/alpha-0.9.jar")
      old.parent.createDirectories()
      old.writeBytes(ByteArray(2_500_000))
      val leftover = directory.resolve("relocated/x.jar.1234abcd.navauth-tmp")
      leftover.writeText("partial")
      log.lines.clear()

      loader().load()

      old.exists() shouldBe true
      leftover.exists() shouldBe false
      log.lines.any { it.contains("1 file (2.5 MB)") && it.contains("not used") } shouldBe true
    }

    test("log lines never contain repository credentials") {
      Repository.mask("https://user:secret@mirror.example/maven2/") shouldBe
        "https://***@mirror.example/maven2/"
      val error =
        shouldThrow<LibraryLoadException> {
          LoaderSettings.load(
            scratch.resolve("libraries.properties").also {
              it.writeText("repositories=https://user:secret@mirror.example/maven2/\n")
            },
            java.util.Properties(),
            log,
          )
        }
      error.message shouldNotContain "secret"
      error.message shouldContain "credentials in repository addresses are not supported"
    }
  })
