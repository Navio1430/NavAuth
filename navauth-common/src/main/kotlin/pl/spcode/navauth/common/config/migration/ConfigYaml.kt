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

package pl.spcode.navauth.common.config.migration

import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.MarkedYAMLException
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.NodeTuple
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.reader.UnicodeReader

/**
 * Config files as YAML node trees. A node keeps the scalar exactly as the admin wrote it (text,
 * quotes, type), so a value moved as a node reads back identically; nothing is constructed into
 * objects (no custom tags are ever instantiated).
 */
internal object ConfigYaml {

  /**
   * Parses [path]; null when the file is empty.
   *
   * @throws ConfigMigrationException without a cause: SnakeYAML's exceptions quote the line, which
   *   may hold a password, and the startup logs the whole chain
   */
  fun read(path: Path): Node? {
    try {
      return Files.newInputStream(path).use { input ->
        Yaml(LoaderOptions()).compose(UnicodeReader(input))
      }
    } catch (e: MarkedYAMLException) {
      val mark = e.problemMark
      val where = if (mark != null) " at line ${mark.line + 1}, column ${mark.column + 1}" else ""
      throw ConfigMigrationException("${path.fileName} is not valid YAML: ${e.problem}$where")
    } catch (e: YAMLException) {
      throw ConfigMigrationException(
        "${path.fileName} is not valid YAML (${e.javaClass.simpleName})"
      )
    }
  }

  /** [node] as a YAML document, block style unless the admin wrote a part in flow style. */
  fun write(node: Node): String {
    val options =
      DumperOptions().apply {
        defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
        splitLines = false
        width = Int.MAX_VALUE / 2
      }
    val writer = StringWriter()
    Yaml(options).serialize(node, writer)
    return writer.toString()
  }

  /**
   * Whether [node] holds any setting. A document of only `~`, `---` or `{}` holds none (okaeri
   * treats such a file as empty and fills it with defaults).
   */
  fun holdsSettings(node: Node): Boolean =
    try {
      when (val data = data(node)) {
        null -> false
        is Map<*, *> -> data.isNotEmpty()
        else -> true
      }
    } catch (e: YAMLException) {
      true
    }

  /**
   * Whether [container] holds every value of [part] (key order and formatting do not matter): the
   * same data, or for mappings every key of [part] with a value [container] holds in turn. Keys
   * only [container] has do not matter.
   */
  fun includes(container: Node, part: Node): Boolean =
    try {
      includes(data(container), data(part))
    } catch (e: YAMLException) {
      false
    }

  private fun includes(container: Any?, part: Any?): Boolean =
    if (container is Map<*, *> && part is Map<*, *>) {
      part.all { (key, value) -> container.containsKey(key) && includes(container[key], value) }
    } else {
      container == part
    }

  /** [node] as plain data (maps, lists, strings, numbers), as okaeri would read it. */
  private fun data(node: Node): Any? = Yaml(SafeConstructor(LoaderOptions())).load(write(node))

  fun keyOf(tuple: NodeTuple): String? = (tuple.keyNode as? ScalarNode)?.value

  fun scalar(value: String, tag: Tag = Tag.STR): ScalarNode =
    ScalarNode(tag, value, null, null, DumperOptions.ScalarStyle.PLAIN)

  fun mapping(tuples: List<NodeTuple> = emptyList()): MappingNode =
    MappingNode(Tag.MAP, tuples.toMutableList(), DumperOptions.FlowStyle.BLOCK)

  /** An empty value (`key:` with nothing after it). */
  fun isNull(node: Node): Boolean = node is ScalarNode && node.tag == Tag.NULL
}
