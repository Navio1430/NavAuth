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
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeBytes
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.LdcInsnNode
import pl.spcode.navauth.loader.library.Digests
import pl.spcode.navauth.loader.relocation.JarRelocator

/**
 * The runtime relocation follows the build's shading rules (TESTING.md section V); the build
 * compares every class of the real libraries with the full jar byte for byte.
 */
class JarRelocatorTests :
  FunSpec({
    lateinit var scratch: Path

    beforeTest { scratch = Files.createTempDirectory("navauth-relocator-test") }
    afterTest { scratch.toFile().deleteRecursively() }

    fun relocate(
      rules: Map<String, Any>,
      vararg entries: Pair<String, ByteArray>,
    ): Map<String, ByteArray> {
      val input = scratch.resolve("in-${System.nanoTime()}.jar")
      input.writeBytes(TestJars.jar(*entries))
      val output = scratch.resolve("out-${System.nanoTime()}.jar")
      JarRelocator.relocate(input, output, rules)
      return TestJars.entries(output)
    }

    fun constants(bytes: ByteArray): List<Any> {
      val node = ClassNode()
      ClassReader(bytes).accept(node, 0)
      return node.methods.flatMap { method ->
        method.instructions.toArray().filterIsInstance<LdcInsnNode>().map { it.cst }
      }
    }

    test("class names, string constants and resource paths are relocated") {
      val out =
        relocate(
          TestJars.rules("com.example"),
          "com/example/Api.class" to TestJars.classBytes("com/example/Api", "com.example.Impl"),
          "com/example/messages.properties" to "x".toByteArray(),
        )

      out shouldContainKey "pl/spcode/navauth/lib/com/example/Api.class"
      out shouldContainKey "pl/spcode/navauth/lib/com/example/messages.properties"
      ClassReader(out["pl/spcode/navauth/lib/com/example/Api.class"]).className shouldBe
        "pl/spcode/navauth/lib/com/example/Api"
      constants(out["pl/spcode/navauth/lib/com/example/Api.class"]!!) shouldContain
        "pl.spcode.navauth.lib.com.example.Impl"
    }

    test("a pattern is a plain prefix: kotlin also covers kotlinx") {
      val out =
        relocate(
          TestJars.rules("kotlin"),
          "kotlinx/coroutines/Job.class" to TestJars.classBytes("kotlinx/coroutines/Job", "x"),
        )

      out shouldContainKey "pl/spcode/navauth/lib/kotlinx/coroutines/Job.class"
    }

    test("a class nobody relocates keeps its original bytes") {
      val bytes = TestJars.classBytes("org/other/Plain", "org.other.Value")

      val out = relocate(TestJars.rules("com.example"), "org/other/Plain.class" to bytes)

      out["org/other/Plain.class"] shouldBe bytes
    }

    test("excluded classes stay where they are") {
      val rules =
        linkedMapOf<String, Any>(
          "relocations" to
            listOf(TestJars.rule("com.example", excludes = listOf("com/example/keep/**"))),
          "drop" to listOf<String>(),
          "multiRelease" to false,
        )

      val out =
        relocate(
          rules,
          "com/example/keep/Kept.class" to TestJars.classBytes("com/example/keep/Kept", "x"),
          "com/example/Moved.class" to TestJars.classBytes("com/example/Moved", "x"),
        )

      out shouldContainKey "com/example/keep/Kept.class"
      out shouldContainKey "pl/spcode/navauth/lib/com/example/Moved.class"
    }

    test("service files are relocated and merged, the first copy of other entries wins") {
      val out =
        relocate(
          TestJars.rules("com.example"),
          "META-INF/services/com.example.Api" to "com.example.A\ncom.example.B\n".toByteArray(),
          // already relocated names: both land on the same entry
          "META-INF/services/pl.spcode.navauth.lib.com.example.Api" to
            "pl.spcode.navauth.lib.com.example.B\ncom.example.C".toByteArray(),
          "com/example/data.txt" to "first".toByteArray(),
          "pl/spcode/navauth/lib/com/example/data.txt" to "second".toByteArray(),
        )

      String(out["META-INF/services/pl.spcode.navauth.lib.com.example.Api"]!!) shouldBe
        "pl.spcode.navauth.lib.com.example.A\npl.spcode.navauth.lib.com.example.B\n" +
          "pl.spcode.navauth.lib.com.example.C"
      String(out["pl/spcode/navauth/lib/com/example/data.txt"]!!) shouldBe "first"
    }

    test("dropped entries, module descriptors and signatures follow the rules") {
      val out =
        relocate(
          TestJars.rules(
            "com.example",
            drop =
              listOf(
                "module-info\\.class",
                "META-INF/[^/]*\\.SF",
                "(?:[^/]+/)*[^/]*\\.kotlin_module",
              ),
            multiRelease = true,
          ),
          "module-info.class" to ByteArray(3),
          "META-INF/SIGNER.SF" to ByteArray(3),
          "META-INF/main.kotlin_module" to ByteArray(3),
          "META-INF/versions/11/com/example/Api.class" to
            TestJars.classBytes("com/example/Api", "x"),
        )

      out shouldNotContainKey "module-info.class"
      out shouldNotContainKey "META-INF/SIGNER.SF"
      out shouldNotContainKey "META-INF/main.kotlin_module"
      out shouldContainKey "META-INF/versions/11/pl/spcode/navauth/lib/com/example/Api.class"
      String(out["META-INF/MANIFEST.MF"]!!) shouldContain "Multi-Release: true"
    }

    test("an entry name that leaves the jar's folder is refused") {
      for (name in
        listOf("../evil.class", "a/../../evil.txt", "/abs.txt", "C:/x.txt", "a\\b.txt")) {
        val input = scratch.resolve("unsafe.jar")
        input.writeBytes(TestJars.jar(name to ByteArray(1)))
        val error =
          shouldThrow<IOException> {
            JarRelocator.relocate(
              input,
              scratch.resolve("unsafe-out.jar"),
              TestJars.rules("com.example"),
            )
          }
        error.message shouldContain "unsafe entry name"
      }
    }

    test("relocating the same jar twice gives the same content digest") {
      val input = scratch.resolve("same.jar")
      input.writeBytes(
        TestJars.jar(
          "com/example/Api.class" to TestJars.classBytes("com/example/Api", "com.example.Impl"),
          "META-INF/services/com.example.Api" to "com.example.Impl".toByteArray(),
        )
      )
      val a = scratch.resolve("a.jar")
      val b = scratch.resolve("b.jar")
      JarRelocator.relocate(input, a, TestJars.rules("com.example"))
      JarRelocator.relocate(input, b, TestJars.rules("com.example"))

      Digests.jarContentDigest(a) shouldBe Digests.jarContentDigest(b)
    }
  })
