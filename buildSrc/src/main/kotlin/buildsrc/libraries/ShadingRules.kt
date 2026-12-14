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

import buildsrc.RelocatedH2DataTransformer
import com.github.jengelman.gradle.plugins.shadow.relocation.SimpleRelocator
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.KotlinModuleMetadataTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.ServiceFileTransformer
import groovy.json.JsonOutput
import org.gradle.api.GradleException

/**
 * The fat jar's shading rules, read from its `shadowJar` task, in the form the standard jar's
 * runtime relocator applies them. Anything the runtime relocator does not do the same way fails
 * the build here instead of making the two jars differ.
 */
object ShadingRules {

  fun toJson(task: ShadowJar): String {
    if (task.enableAutoRelocation.get()) unsupported("enableAutoRelocation")
    if (task.minimizeJar.get()) unsupported("minimize()")
    if (task.includes.isNotEmpty()) unsupported("include(...) on the task")

    val relocations =
      task.relocators.get().map { relocator ->
        if (relocator !is SimpleRelocator) unsupported("relocator ${relocator.javaClass.name}")
        if (relocator.skipStringConstants) unsupported("skipStringConstants")
        if (internal(relocator, "getRawString") as Boolean) unsupported("rawString relocation")
        linkedMapOf(
          "pattern" to internal(relocator, "getPattern"),
          "pathPattern" to internal(relocator, "getPathPattern"),
          "shadedPattern" to internal(relocator, "getShadedPattern"),
          "shadedPathPattern" to internal(relocator, "getShadedPathPattern"),
          "includes" to relocator.includes.toList(),
          "excludes" to relocator.excludes.toList(),
        )
      }

    var kotlinModules = task.enableKotlinModuleRemapping.get()
    var services = false
    for (transformer in task.transformers.get()) {
      when (transformer) {
        is ServiceFileTransformer -> {
          if (transformer.path != "META-INF/services") unsupported("services path ${transformer.path}")
          services = true
        }
        is KotlinModuleMetadataTransformer -> kotlinModules = true
        // H2's data.zip with relocated entries: the runtime relocation writes the zip as it is,
        // so standardJar keeps the fat jar's copy, which comes first on the class path
        is RelocatedH2DataTransformer -> {}
        else -> unsupported("transformer ${transformer.javaClass.name}")
      }
    }
    if (!services) {
      throw GradleException(
        "the standard jar's relocator merges service files like mergeServiceFiles(); keep it in shadowJar"
      )
    }

    // .kotlin_module files are rewritten by the build; the standard jar keeps the fat jar's copies
    val drop = task.excludes.toMutableList()
    if (kotlinModules) drop += "**/*.kotlin_module"

    return JsonOutput.toJson(
      linkedMapOf("relocations" to relocations, "drop" to drop.sorted().map(::antPatternToRegex))
    )
  }

  /** A copy-spec pattern (`**`, `*`, `?`, `/` separated) as a regular expression on entry names. */
  fun antPatternToRegex(pattern: String): String {
    var normalized = pattern.replace('\\', '/')
    if (normalized.endsWith("/")) normalized += "**"
    val segments = mutableListOf<String>()
    for (segment in normalized.split('/').filter { it.isNotEmpty() }) {
      if (segment == "**" && segments.lastOrNull() == "**") continue
      segments += segment
    }
    val regex = StringBuilder()
    var needSeparator = false
    segments.forEachIndexed { index, segment ->
      val first = index == 0
      val last = index == segments.lastIndex
      if (segment == "**") {
        when {
          first && last -> regex.append(".*")
          first -> regex.append("(?:[^/]+/)*")
          last -> regex.append("(?:/.*)?")
          else -> regex.append("(?:/[^/]+)*")
        }
        needSeparator = !first
      } else {
        if (needSeparator) regex.append('/')
        for (char in segment) {
          when (char) {
            '*' -> regex.append("[^/]*")
            '?' -> regex.append("[^/]")
            in REGEX_SPECIAL -> regex.append('\\').append(char)
            else -> regex.append(char)
          }
        }
        needSeparator = true
      }
    }
    return regex.toString()
  }

  private const val REGEX_SPECIAL = "\\.[]{}()<>+-=!^$|&"

  /** Shadow keeps these properties internal to its module; their JVM getters have a suffix. */
  private fun internal(relocator: SimpleRelocator, getter: String): Any {
    val method =
      relocator.javaClass.methods.firstOrNull {
        it.parameterCount == 0 && (it.name == getter || it.name.startsWith("$getter$"))
      } ?: throw GradleException("Shadow changed: SimpleRelocator has no $getter")
    return method.invoke(relocator)
  }

  private fun unsupported(what: String): Nothing =
    throw GradleException(
      "shadowJar uses $what, which the standard jar's runtime relocator does not do; the two jars would differ"
    )
}
