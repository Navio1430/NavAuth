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
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import pl.spcode.navauth.loader.library.LibraryLoadException
import pl.spcode.navauth.loader.library.LibraryManifest
import pl.spcode.navauth.loader.library.LoaderSettings
import pl.spcode.navauth.loader.library.Repository

/** libraries.properties, repository addresses and the jar's library list (TESTING.md C, V). */
class LoaderSettingsTests :
  FunSpec({
    lateinit var scratch: Path
    lateinit var file: Path
    val log = TestJars.RecordingLog()

    beforeTest {
      scratch = Files.createTempDirectory("navauth-settings-test")
      file = scratch.resolve("libraries.properties")
    }
    afterTest { scratch.toFile().deleteRecursively() }

    fun load(system: Properties = Properties()) = LoaderSettings.load(file, system, log)

    test("the first start writes the default file: Maven Central, downloads on") {
      val settings = load()

      file.exists() shouldBe true
      file.readText() shouldContain "repositories=https://repo.maven.apache.org/maven2/"
      settings.repositories().map { it.display() } shouldBe listOf(Repository.MAVEN_CENTRAL)
      settings.download() shouldBe true
    }

    test("an existing file is read and never rewritten") {
      file.writeText(
        "repositories=https://mirror.example/maven2, https://repo.maven.apache.org/maven2/\ndownload=false\n"
      )

      val settings = load()

      settings.repositories().map { it.display() } shouldBe
        listOf("https://mirror.example/maven2/", Repository.MAVEN_CENTRAL)
      settings.download() shouldBe false
      file.readText() shouldNotContain "#"
    }

    test("a missing key keeps its default") {
      file.writeText("download=false\n")

      load().repositories().map { it.display() } shouldBe listOf(Repository.MAVEN_CENTRAL)
    }

    test("system properties override the file") {
      file.writeText("download=false\n")
      val system = Properties()
      system.setProperty("navauth.libraries.download", "true")
      system.setProperty("navauth.libraries.repositories", "https://mirror.example/m2/")

      val settings = load(system)

      settings.download() shouldBe true
      settings.repositories().map { it.display() } shouldBe listOf("https://mirror.example/m2/")
    }

    test("http addresses are refused") {
      file.writeText("repositories=http://mirror.example/maven2/\n")

      shouldThrow<LibraryLoadException> { load() }.message shouldContain
        "only https:// addresses are allowed"
    }

    test("credentials, queries and fragments are refused, credentials never shown") {
      for (address in
        listOf(
          "https://admin:hunter2@mirror.example/maven2/",
          "https://mirror.example/maven2/?token=hunter2",
          "https://mirror.example/maven2/#hunter2",
        )) {
        val error = shouldThrow<LibraryLoadException> { Repository.parse(address) }
        if (address.contains("@")) error.message shouldNotContain "hunter2"
      }
    }

    test("download must be true or false, an empty repository list is refused") {
      file.writeText("download=maybe\n")
      shouldThrow<LibraryLoadException> { load() }.message shouldContain "must be true or false"
      file.writeText("repositories= , \n")
      shouldThrow<LibraryLoadException> { load() }.message shouldContain "no repository"
    }

    test("a repository path resolves below the repository address") {
      Repository.parse("https://mirror.example/maven2")
        .resolve("org/x/x/1/x-1.jar")
        .toString() shouldBe "https://mirror.example/maven2/org/x/x/1/x-1.jar"
    }

    fun manifestJson(path: String, relocatedFile: String = "x-1-abc.jar", format: Int = 1) =
      """
      {"format":$format,"version":"1","main":"a.B",
       "rules":{"relocations":[],"drop":[],"multiRelease":true},
       "relocator":[],
       "libraries":[{"id":"x:x:1","path":"$path","size":5,"sha256":"${"a".repeat(64)}",
         "relocatedFile":"$relocatedFile","relocatedDigest":"${"b".repeat(64)}"}]}
      """
        .trimIndent()

    test("the library list is read") {
      val manifest = LibraryManifest.read(manifestJson("org/x/x/1/x-1.jar").byteInputStream())

      manifest.libraries().single().path() shouldBe "org/x/x/1/x-1.jar"
      manifest.rules()["multiRelease"] shouldBe true
    }

    test("library list entries that leave the library folder are refused") {
      for (path in listOf("../x-1.jar", "org/../../x-1.jar", "/org/x-1.jar", "org\\x-1.jar")) {
        shouldThrow<LibraryLoadException> {
          LibraryManifest.read(manifestJson(path).byteInputStream())
        }
      }
      shouldThrow<LibraryLoadException> {
        LibraryManifest.read(
          manifestJson("org/x/x/1/x-1.jar", relocatedFile = "../x.jar").byteInputStream()
        )
      }
    }

    test("a library list of another format is refused") {
      shouldThrow<LibraryLoadException> {
          LibraryManifest.read(manifestJson("org/x/x/1/x-1.jar", format = 2).byteInputStream())
        }
        .message shouldContain "format 2"
    }
  })
