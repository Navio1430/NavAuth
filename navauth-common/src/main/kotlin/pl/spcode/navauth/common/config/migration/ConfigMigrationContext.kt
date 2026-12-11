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
 * What a [ConfigMigration] works with: `general.yml` as a node tree held in memory (written by
 * [ConfigMigrator] after the step, with the new version) and atomic access to the other files of
 * the plugin folder. Values are YAML nodes, so they move exactly as the admin wrote them.
 */
class ConfigMigrationContext
internal constructor(
  val dataDirectory: Path,
  private val general: MappingNode,
  private val generalFile: Path,
  private val store: ConfigFileStore,
) {

  /** Whether the step removed or changed anything in `general.yml` (then it is backed up). */
  internal var generalChanged: Boolean = false
    private set

  /** Warnings for the admin, logged by [ConfigMigrator] once the step is done. */
  internal val warnings: MutableList<String> = mutableListOf()

  /** Value of the top-level [key] of `general.yml` (the last one when it is repeated), or null. */
  fun generalValue(key: String): Node? =
    general.value.lastOrNull { ConfigYaml.keyOf(it) == key }?.valueNode

  /** Removes the top-level [key] of `general.yml`, every copy of it. */
  fun removeFromGeneral(key: String): Boolean {
    val removed = general.value.removeIf { ConfigYaml.keyOf(it) == key }
    if (removed) generalChanged = true
    return removed
  }

  /**
   * [fileName] of the plugin folder as a node tree; null when it does not exist or is empty.
   *
   * @throws ConfigMigrationException when it is not valid YAML
   */
  fun read(fileName: String): Node? {
    val path = dataDirectory.resolve(fileName)
    return if (Files.exists(path)) ConfigYaml.read(path) else null
  }

  /** Writes [document] to [fileName], replacing it; atomic. Back it up first if it holds values. */
  fun write(fileName: String, document: Node) {
    store.write(
      dataDirectory.resolve(fileName),
      ConfigYaml.write(document).toByteArray(Charsets.UTF_8),
      generalFile,
    )
  }

  /**
   * Creates [fileName] with [document], built from [movedFrom] of `general.yml`, unless the file
   * already holds something:
   * - the same content (written by an interrupted run of this step): kept;
   * - other content (made by the admin, or left from an earlier upgrade): kept as it is, never
   *   overwritten; a warning names the file and [movedFrom], whose values stay in the backup.
   *
   * @return whether the file was written
   * @throws ConfigMigrationException when the existing file is not valid YAML
   */
  fun createFile(fileName: String, document: Node, movedFrom: String): Boolean {
    val existing = read(fileName)
    if (existing == null) {
      write(fileName, document)
      return true
    }
    if (!ConfigYaml.sameContent(existing, document)) {
      warnings +=
        "$fileName already exists and differs from $movedFrom of general.yml: NavAuth keeps " +
          "$fileName as it is and uses it. The values of $movedFrom are only in the backup of " +
          "general.yml."
    }
    return false
  }

  /** Adds a warning for the admin to the startup log. Never put config values into it. */
  fun warn(message: String) {
    warnings += message
  }
}
