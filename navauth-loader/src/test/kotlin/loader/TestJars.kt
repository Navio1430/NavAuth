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

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import pl.spcode.navauth.loader.library.Digests
import pl.spcode.navauth.loader.library.Library
import pl.spcode.navauth.loader.library.LibraryManifest
import pl.spcode.navauth.loader.library.LoaderLog
import pl.spcode.navauth.loader.library.RelocationEngine
import pl.spcode.navauth.loader.library.Transport
import pl.spcode.navauth.loader.relocation.JarRelocator

/** Jars, a fake repository and a log for the loader tests. */
object TestJars {

  fun jar(vararg entries: Pair<String, ByteArray>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { out ->
      for ((name, content) in entries) {
        out.putNextEntry(ZipEntry(name))
        out.write(content)
        out.closeEntry()
      }
    }
    return bytes.toByteArray()
  }

  /** A class [name] (internal name) whose method returns the string constant [constant]. */
  fun classBytes(
    name: String,
    constant: String,
    superName: String = "java/lang/Object",
  ): ByteArray {
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, null)
    val method =
      writer.visitMethod(
        Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC,
        "value",
        "()Ljava/lang/String;",
        null,
        null,
      )
    method.visitCode()
    method.visitLdcInsn(constant)
    method.visitInsn(Opcodes.ARETURN)
    method.visitMaxs(0, 0)
    method.visitEnd()
    writer.visitEnd()
    return writer.toByteArray()
  }

  fun entries(jar: Path): Map<String, ByteArray> =
    ZipFile(jar.toFile()).use { zip ->
      zip
        .entries()
        .asSequence()
        .filterNot { it.isDirectory }
        .associate {
          it.name to zip.getInputStream(it).use { input -> input.readBytes() }
        }
    }

  fun sha256(bytes: ByteArray): String = Digests.hex(Digests.sha256().digest(bytes))

  fun rule(pattern: String, includes: List<String> = listOf(), excludes: List<String> = listOf()) =
    linkedMapOf(
      "pattern" to pattern,
      "pathPattern" to pattern.replace('.', '/'),
      "shadedPattern" to "pl.spcode.navauth.lib.$pattern",
      "shadedPathPattern" to "pl/spcode/navauth/lib/" + pattern.replace('.', '/'),
      "includes" to includes,
      "excludes" to excludes,
    )

  fun rules(vararg patterns: String, drop: List<String> = listOf(), multiRelease: Boolean = false) =
    linkedMapOf<String, Any>(
      "relocations" to patterns.map { rule(it) },
      "drop" to drop,
      "multiRelease" to multiRelease,
    )

  /** A library jar of the fake repository: its bytes and its pinned entry. */
  class TestLibrary(val library: Library, val bytes: ByteArray)

  /**
   * Builds a library with one class and one service file, pinned like the build does: the relocated
   * digest comes from relocating it once with [rules].
   */
  fun library(scratch: Path, name: String, rules: Map<String, Any>): TestLibrary {
    val bytes =
      jar(
        "com/example/$name/Api.class" to
          classBytes("com/example/$name/Api", "com.example.$name.Impl"),
        "META-INF/services/com.example.$name.Api" to "com.example.$name.Impl\n".toByteArray(),
        "com/example/$name/data.txt" to "data of $name".toByteArray(),
      )
    val original = Files.createTempFile(scratch, name, ".jar")
    Files.write(original, bytes)
    val relocated = Files.createTempFile(scratch, "$name-relocated", ".jar")
    JarRelocator.relocate(original, relocated, rules)
    val digest = Digests.jarContentDigest(relocated)
    val library =
      Library(
        "com.example:$name:1.0",
        "com/example/$name/1.0/$name-1.0.jar",
        bytes.size.toLong(),
        sha256(bytes),
        "com.example-$name-1.0-${digest.take(12)}.jar",
        digest,
      )
    return TestLibrary(library, bytes)
  }

  fun tool(name: String, bytes: ByteArray) =
    TestLibrary(
      Library(
        "org.example:$name:1.0",
        "org/example/$name/1.0/$name-1.0.jar",
        bytes.size.toLong(),
        sha256(bytes),
        null,
        null,
      ),
      bytes,
    )

  fun manifest(
    rules: Map<String, Any>,
    libraries: List<TestLibrary>,
    relocator: List<TestLibrary> = listOf(),
  ) =
    LibraryManifest(
      "1.0.0",
      "com.example.Main",
      rules,
      libraries.map { it.library },
      relocator.map { it.library },
    )

  /** Relocates in this class loader (ASM is on the test class path). */
  class DirectEngines(private val rules: Map<String, Any>) : RelocationEngine.Factory {
    var opened = 0
    var relocated = 0
    val toolJars = mutableListOf<List<Path>>()

    override fun open(relocatorJars: List<Path>): RelocationEngine {
      opened++
      toolJars += relocatorJars
      return object : RelocationEngine {
        override fun relocate(input: Path, output: Path) {
          synchronized(this@DirectEngines) { relocated++ }
          JarRelocator.relocate(input, output, rules)
        }

        override fun close() {}
      }
    }
  }

  /** A repository by address: each answer is bytes or an exception. */
  class FakeTransport : Transport {
    val answers = mutableMapOf<URI, () -> InputStream>()
    val requests = mutableListOf<URI>()

    fun serve(repository: String, library: TestLibrary, bytes: ByteArray = library.bytes) {
      answers[URI.create(repository + library.library.path())] = { bytes.inputStream() }
    }

    fun fail(repository: String, library: TestLibrary, message: String) {
      answers[URI.create(repository + library.library.path())] = { throw IOException(message) }
    }

    override fun open(uri: URI): InputStream {
      synchronized(requests) { requests += uri }
      val answer = answers[uri] ?: throw IOException("HTTP 404")
      return answer()
    }
  }

  class RecordingLog : LoaderLog {
    val lines = mutableListOf<String>()

    override fun info(message: String) {
      synchronized(lines) { lines += "INFO $message" }
    }

    override fun warn(message: String) {
      synchronized(lines) { lines += "WARN $message" }
    }
  }
}
