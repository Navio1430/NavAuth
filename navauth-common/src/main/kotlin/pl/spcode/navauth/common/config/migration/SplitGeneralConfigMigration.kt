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

import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.NodeTuple

/**
 * Config version 1: the sections of the single `general.yml` (0.4.0 and earlier) move into their
 * own files. The keys of a section become the top-level keys of its file, unchanged;
 * `encryptionQueueConfig` stays a section, inside `passwords.yml`. Keys a section holds that
 * NavAuth does not know move with it.
 */
internal object SplitGeneralConfigMigration : ConfigMigration {

  /** [file] gets the keys of [section] and, as sections of their own, [nestedSections]. */
  private class Target(
    val file: String,
    val section: String,
    val nestedSections: List<String> = emptyList(),
  ) {
    val sections: List<String> = listOf(section) + nestedSections
  }

  // frozen names (see ConfigMigration): never replace them with today's constants
  private val targets =
    listOf(
      Target("database.yml", "databaseConfig"),
      Target("passwords.yml", "passwordsConfig", listOf("encryptionQueueConfig")),
      Target("two-factor.yml", "twoFactorAuthConfig"),
      Target("usernames.yml", "usernamesConfig"),
      Target("premium-lookups.yml", "mojangAPIConfig"),
    )

  override val version: Int = 1

  override val description: String =
    "general.yml split into ${targets.joinToString(", ") { it.file }}"

  override val movedKeys: Map<String, String> =
    targets.flatMap { target -> target.sections.map { it to target.file } }.toMap()

  override fun migrate(context: ConfigMigrationContext) {
    val documents = targets.mapNotNull { target -> document(context, target)?.let { target to it } }
    // checked before anything is written: an unreadable file, or one with other settings, stops it
    val conflicts =
      documents
        .filter { (target, document) -> context.holdsOtherSettings(target.file, document) }
        .map { (target, _) -> target }
    if (conflicts.isNotEmpty()) throw conflict(context, conflicts)
    documents.forEach { (target, document) -> context.createFile(target.file, document) }
    targets.flatMap { it.sections }.forEach { context.removeFromGeneral(it) }
  }

  private fun conflict(
    context: ConfigMigrationContext,
    conflicts: List<Target>,
  ): ConfigMigrationException {
    val files = conflicts.joinToString(", ") { it.file }
    val sections =
      conflicts
        .flatMap { target -> target.sections.filter { context.generalValue(it) != null } }
        .joinToString(", ")
    val exist = if (conflicts.size == 1) "exists" else "exist"
    return ConfigMigrationException(
      "general.yml cannot be split: $files already $exist with other settings than $sections of " +
        "general.yml. NavAuth changed nothing and does not choose between them. To use the " +
        "settings of general.yml, remove or rename $files (NavAuth creates them again from " +
        "general.yml). To keep the files, remove $sections from general.yml. Then start again."
    )
  }

  /** The new file built from the sections of `general.yml`; null when none of them is there. */
  private fun document(context: ConfigMigrationContext, target: Target): MappingNode? {
    val main = section(context, target.section)
    val nested =
      target.nestedSections.mapNotNull { key -> section(context, key)?.let { key to it } }
    if (main == null && nested.isEmpty()) return null

    val tuples = main?.value?.toMutableList() ?: mutableListOf()
    nested.forEach { (key, node) ->
      tuples.removeIf { ConfigYaml.keyOf(it) == key }
      tuples += NodeTuple(ConfigYaml.scalar(key), node)
    }
    return ConfigYaml.mapping(tuples)
  }

  /** The section [key] of `general.yml`; null when it is missing or empty. */
  private fun section(context: ConfigMigrationContext, key: String): MappingNode? {
    val node = context.generalValue(key) ?: return null
    if (ConfigYaml.isNull(node)) return null
    return node as? MappingNode
      ?: throw ConfigMigrationException(
        "$key in general.yml must be a section (indented key: value lines below it); fix it or " +
          "remove it, then start again"
      )
  }
}
