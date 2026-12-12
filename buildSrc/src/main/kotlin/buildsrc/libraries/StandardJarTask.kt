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
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Builds the standard jar from the fat jar: every entry of the fat jar except those a downloaded
 * library provides with the same bytes after relocation, plus the loader, its
 * `velocity-plugin.json` and `META-INF/navauth/libraries.json`.
 *
 * Fails when the two flavours would differ:
 * - a class of a downloaded library is not reproduced byte for byte by the runtime relocation;
 * - a downloaded library would add an entry (or a service provider) the fat jar does not have.
 *
 * With the standard jar first on the class path and the libraries after it in the fat jar's order,
 * every name NavAuth can load resolves to the same bytes as in the fat jar.
 */
@CacheableTask
abstract class StandardJarTask : DefaultTask() {

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val fatJar: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val manifestFile: RegularFileProperty

  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val relocatedDirectory: DirectoryProperty

  @get:Classpath abstract val loaderJar: ConfigurableFileCollection

  @get:Input abstract val loaderMainClass: Property<String>

  @get:OutputFile abstract val standardJar: RegularFileProperty

  @TaskAction
  fun build() {
    @Suppress("UNCHECKED_CAST")
    val manifest = JsonSlurper().parse(manifestFile.get().asFile) as Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    val downloaded =
      (manifest["libraries"] as List<Map<String, Any?>>).map {
        File(relocatedDirectory.get().asFile, it["relocatedFile"] as String)
      }

    val problems = mutableListOf<String>()
    ZipFile(fatJar.get().asFile).use { fat ->
      val fatEntries =
        fat.entries().asSequence().filterNot { it.isDirectory }.associateBy { it.name }
      val libraries = downloaded.map { ZipFile(it) }
      try {
        // first downloaded library that has a name, in class path order
        val provider = HashMap<String, Int>()
        libraries.forEachIndexed { index, zip ->
          zip.entries().asSequence().filterNot { it.isDirectory }.forEach {
            provider.putIfAbsent(it.name, index)
          }
        }

        checkNoExtraEntries(fat, fatEntries, libraries, downloaded, problems)

        val kept = mutableListOf<ZipEntry>()
        for (entry in fatEntries.values) {
          val index = provider[entry.name]
          val providedSame =
            index != null &&
              entry.name != MANIFEST &&
              sameBytes(fat, entry, libraries[index], libraries[index].getEntry(entry.name))
          if (providedSame) continue
          if (index != null && entry.name.endsWith(".class")) {
            problems +=
              "${entry.name}: the runtime relocation of ${downloaded[index].name} differs from the fat jar"
          }
          kept += entry
        }

        if (problems.isNotEmpty()) {
          throw GradleException(
            "The standard jar would not behave like the fat jar:\n  " +
              problems.take(50).joinToString("\n  ") +
              (if (problems.size > 50) "\n  ... ${problems.size - 50} more" else "")
          )
        }
        writeStandardJar(fat, kept, manifest)
        logger.lifecycle(
          "Standard jar: ${kept.size} of ${fatEntries.size} files of the fat jar, " +
            "${libraries.size} libraries downloaded at runtime"
        )
      } finally {
        libraries.forEach { it.close() }
      }
    }
  }

  /** Nothing a downloaded library adds may be missing from the fat jar. */
  private fun checkNoExtraEntries(
    fat: ZipFile,
    fatEntries: Map<String, ZipEntry>,
    libraries: List<ZipFile>,
    files: List<File>,
    problems: MutableList<String>,
  ) {
    libraries.forEachIndexed { index, zip ->
      for (entry in zip.entries().asSequence().filterNot { it.isDirectory }) {
        if (entry.name == MANIFEST) continue
        val fatEntry = fatEntries[entry.name]
        if (fatEntry == null) {
          problems += "${files[index].name} adds ${entry.name}, which the fat jar does not have"
        } else if (entry.name.startsWith(SERVICES)) {
          val fatProviders = providers(fat, fatEntry)
          val extra = providers(zip, entry) - fatProviders
          if (extra.isNotEmpty()) {
            problems += "${files[index].name} adds providers $extra to ${entry.name}"
          }
        }
      }
    }
  }

  private fun providers(zip: ZipFile, entry: ZipEntry): Set<String> =
    zip.getInputStream(entry).bufferedReader().readLines()
      .map { it.substringBefore('#').trim() }
      .filter { it.isNotEmpty() }
      .toSet()

  private fun sameBytes(a: ZipFile, entryA: ZipEntry, b: ZipFile, entryB: ZipEntry): Boolean {
    if (entryA.size != entryB.size || entryA.crc != entryB.crc) return false
    val bytesA = a.getInputStream(entryA).use { it.readBytes() }
    val bytesB = b.getInputStream(entryB).use { it.readBytes() }
    return bytesA.contentEquals(bytesB)
  }

  private fun writeStandardJar(fat: ZipFile, kept: List<ZipEntry>, manifest: Map<String, Any?>) {
    val output = standardJar.get().asFile
    output.parentFile.mkdirs()
    val written = linkedSetOf<String>()
    ZipOutputStream(output.outputStream().buffered()).use { out ->
      fun put(name: String, bytes: ByteArray) {
        if (!written.add(name)) throw GradleException("the standard jar would have $name twice")
        val entry = ZipEntry(name)
        entry.timeLocal = ENTRY_TIME
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
      }

      for (entry in kept) {
        if (entry.name == PLUGIN_JSON) continue
        put(entry.name, fat.getInputStream(entry).use { it.readBytes() })
      }

      @Suppress("UNCHECKED_CAST")
      val plugin =
        (JsonSlurper().parse(fat.getInputStream(fat.getEntry(PLUGIN_JSON))) as Map<String, Any?>)
          .toMutableMap()
      plugin["main"] = loaderMainClass.get()
      put(PLUGIN_JSON, JsonOutput.toJson(plugin).toByteArray())

      val runtimeManifest = manifest.filterKeys { it != "bundled" && it != "withoutClasses" }
      put(LIBRARIES_JSON, JsonOutput.toJson(runtimeManifest).toByteArray())

      for (jar in loaderJar.files) {
        ZipFile(jar).use { loader ->
          for (entry in loader.entries()) {
            if (entry.isDirectory || entry.name.startsWith("META-INF/")) continue
            put(entry.name, loader.getInputStream(entry).use { it.readBytes() })
          }
        }
      }

      val directories = linkedSetOf<String>()
      for (name in written) {
        var parent = name.substringBeforeLast('/', "")
        while (parent.isNotEmpty() && directories.add("$parent/")) {
          parent = parent.substringBeforeLast('/', "")
        }
      }
      for (directory in directories.sorted()) {
        val entry = ZipEntry(directory)
        entry.timeLocal = ENTRY_TIME
        out.putNextEntry(entry)
        out.closeEntry()
      }
    }
  }

  private companion object {
    const val MANIFEST = "META-INF/MANIFEST.MF"
    const val SERVICES = "META-INF/services/"
    const val PLUGIN_JSON = "velocity-plugin.json"
    const val LIBRARIES_JSON = "META-INF/navauth/libraries.json"
    val ENTRY_TIME: LocalDateTime = LocalDateTime.of(1980, 2, 1, 0, 0)
  }
}
