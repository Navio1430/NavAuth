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
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.NodeTuple
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag

/**
 * Brings the config files of the plugin folder to the layout of this NavAuth before they are
 * loaded. `configVersion` is read from `general.yml` as written (missing or `0`: the single-file
 * layout of 0.4.0 and earlier), never from a class default. Every step above it runs in order;
 * after each step `general.yml` is backed up (unless it held no settings) and written with the
 * step's version, always last, so a restart after a crash runs the unfinished step again.
 *
 * A `general.yml` that is a link or a mount of its own ([sharing]) is never migrated: other
 * proxies, or a recreated container, would get the new `general.yml` without the new files.
 */
class ConfigMigrator
internal constructor(
  private val dataDirectory: Path,
  private val migrations: List<ConfigMigration>,
  private val store: ConfigFileStore,
  private val sharing: (Path) -> String? = ConfigFileLinks::sharedReason,
) {

  constructor(
    dataDirectory: Path
  ) : this(dataDirectory, ConfigMigrations.ALL, AtomicConfigFileStore())

  private val logger: Logger = LoggerFactory.getLogger(ConfigMigrator::class.java)

  init {
    val versions = migrations.map { it.version }
    require(versions == (1..versions.size).toList()) {
      "config migrations must be numbered 1, 2, 3, … in order, found $versions"
    }
  }

  /**
   * Runs the pending migrations.
   *
   * @throws ConfigMigrationException when a file must be fixed by the admin first
   */
  fun migrate(): ConfigMigrationResult {
    val generalFile = dataDirectory.resolve(GENERAL)
    // a fresh install: the files are created in the current layout
    if (!Files.exists(generalFile)) return ConfigMigrationResult(null, emptyList(), emptyList())

    val general = readGeneral(generalFile)
    val fileVersion = readVersion(general)
    val latest = migrations.lastOrNull()?.version ?: 0
    if (fileVersion > latest) {
      val warning =
        "$GENERAL has $VERSION_KEY $fileVersion, newer than this NavAuth knows ($latest): it was " +
          "written by a newer release. Nothing is migrated; settings that release moved " +
          "elsewhere are not read."
      logger.warn(warning)
      return ConfigMigrationResult(fileVersion, emptyList(), listOf(warning))
    }

    val pending = migrations.filter { it.version > fileVersion }
    if (pending.isNotEmpty()) refuseShared(generalFile)

    val backups = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    for (migration in pending) {
      // a file without settings needs no backup: writing it (even in place) loses nothing
      val holdsSettings = general.value.isNotEmpty()
      val context = ConfigMigrationContext(dataDirectory, general, generalFile, store)
      migration.migrate(context)
      val backup = if (holdsSettings) backup(generalFile, migration.version) else null
      setVersion(general, migration.version)
      store.write(generalFile, ConfigYaml.write(general).toByteArray(Charsets.UTF_8), generalFile)

      logger.info(
        "Config migration {} done: {}.{}",
        migration.version,
        migration.description,
        if (backup != null) " The previous $GENERAL is kept as $backup." else "",
      )
      context.warnings.forEach { logger.warn("Config migration {}: {}", migration.version, it) }
      backup?.let { backups += it }
      warnings += context.warnings
    }

    warnings += warnAboutMovedKeys(general)
    return ConfigMigrationResult(maxOf(fileVersion, latest), backups, warnings)
  }

  private fun refuseShared(generalFile: Path) {
    val how = sharing(generalFile) ?: return
    throw ConfigMigrationException(
      "$GENERAL is $how. NavAuth has to move settings from it into new files next to it, which " +
        "other proxies or a new container using the same $GENERAL would not get: they would " +
        "start with defaults, such as an empty H2 database. NavAuth changed nothing. Make " +
        "$GENERAL a plain file in the plugin folder (share or mount the whole folder instead), " +
        "or split it by hand as the config files page of the NavAuth docs shows, then start " +
        "again: $DOCS"
    )
  }

  private fun readGeneral(generalFile: Path): MappingNode {
    val root = ConfigYaml.read(generalFile)
    return when {
      // empty, or `---` or `~` alone: okaeri reads such a file as empty too
      root == null || ConfigYaml.isNull(root) -> ConfigYaml.mapping()
      root is MappingNode -> root
      else ->
        throw ConfigMigrationException(
          "$GENERAL must hold key: value lines at the top level; fix it, then start again"
        )
    }
  }

  private fun readVersion(general: MappingNode): Int {
    val node =
      general.value.lastOrNull { ConfigYaml.keyOf(it) == VERSION_KEY }?.valueNode ?: return 0
    if (ConfigYaml.isNull(node)) return 0
    val version = (node as? ScalarNode)?.value?.trim()?.toIntOrNull()
    if (version == null || version < 0) {
      throw ConfigMigrationException(
        "$VERSION_KEY in $GENERAL must be a whole number of 0 or more; NavAuth sets it itself, " +
          "do not change it"
      )
    }
    return version
  }

  private fun setVersion(general: MappingNode, version: Int) {
    val tuple = NodeTuple(ConfigYaml.scalar(VERSION_KEY), ConfigYaml.scalar("$version", Tag.INT))
    val tuples = general.value
    val index = tuples.indexOfFirst { ConfigYaml.keyOf(it) == VERSION_KEY }
    tuples.removeIf { ConfigYaml.keyOf(it) == VERSION_KEY }
    tuples.add(if (index >= 0) index else 0, tuple)
  }

  /**
   * Copies `general.yml` as it is on disk to `general.yml.bak-before-v<version>`. A backup with the
   * same bytes (left by an interrupted run) is reused; a different file of that name is never
   * replaced: the next free name `…-2`, `…-3` is used.
   *
   * @return the name of the backup
   */
  private fun backup(generalFile: Path, version: Int): String {
    val content = Files.readAllBytes(generalFile)
    val base = "$GENERAL.bak-before-v$version"
    var attempt = 1
    while (true) {
      val name = if (attempt == 1) base else "$base-$attempt"
      val path = dataDirectory.resolve(name)
      if (!Files.exists(path)) {
        store.write(path, content, generalFile)
        return name
      }
      if (Files.readAllBytes(path).contentEquals(content)) return name
      attempt++
    }
  }

  private fun warnAboutMovedKeys(general: MappingNode): List<String> {
    val keys = general.value.mapNotNull { ConfigYaml.keyOf(it) }.toSet()
    return migrations
      .flatMap { it.movedKeys.entries }
      .filter { it.key in keys }
      .map { (key, file) ->
        "$GENERAL contains $key, which NavAuth no longer reads: its settings are in $file. An " +
          "older NavAuth may have written it after a downgrade; remove it from $GENERAL."
      }
      .onEach { logger.warn(it) }
  }

  private companion object {
    // frozen: the file and key the version lives in never move
    const val GENERAL = "general.yml"
    const val VERSION_KEY = "configVersion"
    const val DOCS = "https://navio1430.github.io/NavAuth/docs/configuration/config-files.html"
  }
}

/**
 * What [ConfigMigrator.migrate] did.
 *
 * @property version `configVersion` of `general.yml` afterwards; null when there was no
 *   `general.yml` (a fresh install)
 * @property backups names of the backups of `general.yml` written or reused, oldest step first
 * @property warnings what the admin was warned about in the log
 */
data class ConfigMigrationResult(
  val version: Int?,
  val backups: List<String>,
  val warnings: List<String>,
)
