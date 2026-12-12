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

import java.nio.file.Files
import java.nio.file.Path
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node

/**
 * What a [ConfigMigration] works with: `config.yml` as a node tree held in memory (written by
 * [ConfigMigrator] after the step, with the new version) and atomic access to the other files of
 * the plugin folder. Values are YAML nodes, so they move exactly as the admin wrote them.
 */
class ConfigMigrationContext
internal constructor(
  val dataDirectory: Path,
  private val config: MappingNode,
  private val configFile: Path,
  private val store: ConfigFileStore,
) {

  /** Warnings for the admin, logged by [ConfigMigrator] once the step is done. */
  internal val warnings: MutableList<String> = mutableListOf()

  /** Value of the top-level [key] of `config.yml` (the last one when it is repeated), or null. */
  fun value(key: String): Node? = config.value.lastOrNull { ConfigYaml.keyOf(it) == key }?.valueNode

  /** Removes the top-level [key] of `config.yml`, every copy of it. */
  fun remove(key: String): Boolean = config.value.removeIf { ConfigYaml.keyOf(it) == key }

  /**
   * [fileName] of the plugin folder as a node tree; null when it does not exist or is empty.
   *
   * @throws ConfigMigrationException when it is not valid YAML
   */
  fun read(fileName: String): Node? {
    val path = dataDirectory.resolve(fileName)
    return if (Files.exists(path)) ConfigYaml.read(path) else null
  }

  /**
   * Writes [document] to [fileName], replacing it (atomic where the file system allows it, see
   * [AtomicConfigFileStore]); a new file gets the permissions of `config.yml`. Back the file up
   * first if it holds settings.
   */
  fun write(fileName: String, document: Node) {
    store.write(
      dataDirectory.resolve(fileName),
      ConfigYaml.write(document).toByteArray(Charsets.UTF_8),
      configFile,
    )
  }

  /** Adds a warning for the admin to the startup log. Never put config values into it. */
  fun warn(message: String) {
    warnings += message
  }
}
