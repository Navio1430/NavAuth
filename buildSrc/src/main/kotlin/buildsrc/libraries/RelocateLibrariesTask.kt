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

package buildsrc.libraries

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Relocates every library of the fat jar with the runtime relocator of the standard jar (the
 * loader's own code and the pinned ASM) and writes `libraries.json`: each library's repository
 * path, size, SHA-256 and the digest of its relocated copy, the relocation rules and the class
 * NavAuth starts with. A library resolved from Maven Central is downloaded at runtime; any other
 * stays inside the standard jar.
 */
@CacheableTask
abstract class RelocateLibrariesTask : DefaultTask() {

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val fatJar: RegularFileProperty

  /** The fat jar's libraries in its class path order. */
  @get:Internal abstract val libraries: ListProperty<ResolvedLibrary>

  /** ASM, run by the relocator; downloaded at runtime only when something must be relocated. */
  @get:Internal abstract val relocatorLibraries: ListProperty<ResolvedLibrary>

  /** The loader's jar and the ASM jars. */
  @get:Classpath abstract val relocatorClasspath: ConfigurableFileCollection

  /** [ShadingRules.toJson] of the fat jar's task. */
  @get:Input abstract val rulesJson: Property<String>

  @get:Input abstract val version: Property<String>

  @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

  @get:OutputFile abstract val manifestFile: RegularFileProperty

  @get:Input
  val libraryKeys: List<String>
    get() = (libraries.get() + relocatorLibraries.get()).map { it.key }

  @get:InputFiles
  @get:PathSensitive(PathSensitivity.NONE)
  val libraryFiles: List<File>
    get() = (libraries.get() + relocatorLibraries.get()).map { it.file }

  @TaskAction
  fun relocate() {
    val outputDir = outputDirectory.get().asFile
    outputDir.deleteRecursively()
    outputDir.mkdirs()

    val fat = fatJar.get().asFile
    val (mainClass, multiRelease) =
      JarFile(fat).use { jar ->
        val plugin = jar.getInputStream(jar.getEntry("velocity-plugin.json")).use {
          @Suppress("UNCHECKED_CAST")
          JsonSlurper().parse(it) as Map<String, Any?>
        }
        val multiRelease = jar.manifest?.mainAttributes?.getValue("Multi-Release")
        (plugin["main"] as String) to multiRelease.equals("true", ignoreCase = true)
      }

    @Suppress("UNCHECKED_CAST")
    val rules = (JsonSlurper().parseText(rulesJson.get()) as Map<String, Any?>).toMutableMap()
    rules["multiRelease"] = multiRelease

    val tools = relocatorLibraries.get()
    tools.filterNot { it.fromMavenCentral }.forEach {
      throw GradleException("the relocator library ${it.id} must come from Maven Central")
    }

    val downloaded = mutableListOf<Map<String, Any>>()
    val bundled = mutableListOf<String>()
    val withoutClasses = mutableListOf<String>()
    var downloadedSize = 0L

    URLClassLoader(
        relocatorClasspath.files.map { it.toURI().toURL() }.toTypedArray(),
        ClassLoader.getPlatformClassLoader(),
      )
      .use { loader ->
        val relocator =
          loader
            .loadClass("pl.spcode.navauth.loader.relocation.JarRelocator")
            .getMethod("relocate", Path::class.java, Path::class.java, Map::class.java)
        val digests =
          loader
            .loadClass("pl.spcode.navauth.loader.library.Digests")
            .getMethod("jarContentDigest", Path::class.java)

        for (library in libraries.get()) {
          val temp = File(outputDir, "${library.group}-${library.file.name}.tmp")
          relocator.invoke(null, library.file.toPath(), temp.toPath(), rules)
          val digest = digests.invoke(null, temp.toPath()) as String
          val relocatedName =
            "${library.group}-${library.file.nameWithoutExtension}-${digest.take(12)}.jar"
          Files.move(temp.toPath(), File(outputDir, relocatedName).toPath())

          when {
            !hasClasses(File(outputDir, relocatedName)) -> withoutClasses += library.id
            library.fromMavenCentral && !library.version.endsWith("-SNAPSHOT") -> {
              downloadedSize += library.file.length()
              downloaded +=
                linkedMapOf(
                  "id" to library.id,
                  "path" to library.repositoryPath,
                  "size" to library.file.length(),
                  "sha256" to sha256(library.file),
                  "relocatedFile" to relocatedName,
                  "relocatedDigest" to digest,
                )
            }
            else -> bundled += library.id
          }
        }
      }

    val manifest =
      linkedMapOf(
        "format" to 1,
        "version" to version.get(),
        "main" to mainClass,
        "rules" to rules,
        "relocator" to
          tools.map {
            linkedMapOf(
              "id" to it.id,
              "path" to it.repositoryPath,
              "size" to it.file.length(),
              "sha256" to sha256(it.file),
            )
          },
        "libraries" to downloaded,
        // for people and the standard jar's checks; the loader ignores them
        "bundled" to bundled,
        "withoutClasses" to withoutClasses,
      )
    manifestFile.get().asFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(manifest)) + "\n")

    logger.lifecycle(
      "Standard jar libraries: ${downloaded.size} downloaded at runtime " +
        "(%.1f MB), %d inside the standard jar %s, %d without classes %s"
          .format(downloadedSize / 1_000_000.0, bundled.size, bundled, withoutClasses.size, withoutClasses)
    )
  }

  private fun hasClasses(jar: File): Boolean =
    ZipFile(jar).use { zip -> zip.entries().asSequence().any { it.name.endsWith(".class") } }

  private fun sha256(file: File): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
}
