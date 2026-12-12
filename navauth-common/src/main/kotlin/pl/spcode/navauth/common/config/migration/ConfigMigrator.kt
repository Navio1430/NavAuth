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
 * loaded. The layout version is `configVersion` of `config.yml`, read as written (missing: 0),
 * never from a class default. Before version 1 the settings file was `general.yml` (0.4.0 and
 * earlier wrote `configVersion: 0` or nothing); version 1 renamed it to `config.yml`.
 *
 * Every step above the version runs in order on the file as a node tree held in memory. After each
 * step `config.yml` is written with the step's version: when the step read `general.yml`, that
 * write comes first and `general.yml` is then moved aside as `general.yml.bak-before-v1`; when it
 * read `config.yml`, a copy of it is kept as `config.yml.bak-before-v<N>` first. So a restart after
 * a crash runs the unfinished step again, or finds both files with the same settings and only moves
 * `general.yml` aside.
 *
 * A `general.yml` that is a link or a mount of its own ([sharing]) is never moved: other proxies,
 * or a recreated container, would get no settings at all.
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

  private val configFile = dataDirectory.resolve(CONFIG)
  private val generalFile = dataDirectory.resolve(GENERAL)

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
    val latest = migrations.lastOrNull()?.version ?: 0
    val backups = mutableListOf<String>()
    val source: Path
    val document: MappingNode
    val fileVersion: Int

    if (Files.exists(configFile)) {
      document = readMapping(configFile)
      fileVersion = readVersion(document, CONFIG)
      if (fileVersion > latest) {
        val warning =
          "$CONFIG has $VERSION_KEY $fileVersion, newer than this NavAuth knows ($latest): it " +
            "was written by a newer release. Nothing is migrated; settings that release moved " +
            "or renamed are not read."
        logger.warn(warning)
        return ConfigMigrationResult(fileVersion, emptyList(), listOf(warning))
      }
      if (Files.exists(generalFile)) backups += retireGeneral(document)
      source = configFile
    } else if (Files.exists(generalFile)) {
      document = readMapping(generalFile)
      fileVersion = readVersion(document, GENERAL)
      if (fileVersion >= 1) throw splitLayout(fileVersion)
      source = generalFile
    } else {
      // a fresh install: config.yml is created in the current layout
      return ConfigMigrationResult(null, emptyList(), emptyList())
    }

    val pending = migrations.filter { it.version > fileVersion }
    if (pending.isNotEmpty() && source == generalFile) refuseShared(generalFile)

    val warnings = mutableListOf<String>()
    var current = source
    for (migration in pending) {
      val context = ConfigMigrationContext(dataDirectory, document, configFile, store)
      migration.migrate(context)
      // a file without settings needs no backup: writing it (even in place) loses nothing
      val backup =
        if (current == configFile && document.value.isNotEmpty()) {
          copyAside(configFile, migration.version)
        } else null
      setVersion(document, migration.version)
      store.write(configFile, ConfigYaml.write(document).toByteArray(Charsets.UTF_8), current)
      val movedAside = if (current == generalFile) moveAside(generalFile) else null
      current = configFile

      val kept = backup ?: movedAside
      logger.info(
        "Config migration {} done: {}.{}",
        migration.version,
        migration.description,
        when {
          movedAside != null -> " The previous $GENERAL is kept as $movedAside."
          backup != null -> " The previous $CONFIG is kept as $backup."
          else -> ""
        },
      )
      context.warnings.forEach { logger.warn("Config migration {}: {}", migration.version, it) }
      kept?.let { backups += it }
      warnings += context.warnings
    }

    return ConfigMigrationResult(maxOf(fileVersion, latest), backups, warnings)
  }

  /**
   * `config.yml` and `general.yml` both exist. When `config.yml` holds every setting of
   * `general.yml` (a crash after `config.yml` was written, or a `general.yml` put back unchanged),
   * `general.yml` is moved aside. Otherwise the startup stops: NavAuth never picks between two sets
   * of settings.
   *
   * @return the name `general.yml` now has
   */
  private fun retireGeneral(config: MappingNode): String {
    val general = readMapping(generalFile)
    val settings = ConfigYaml.mapping(general.value.filter { ConfigYaml.keyOf(it) != VERSION_KEY })
    if (!ConfigYaml.includes(config, settings)) {
      throw ConfigMigrationException(
        "$CONFIG and $GENERAL both exist with different settings (for example an older NavAuth " +
          "ran with $GENERAL meanwhile). NavAuth changed nothing and does not choose between " +
          "them. To keep $CONFIG, move $GENERAL out of the plugin folder. To use the settings of " +
          "$GENERAL, move $CONFIG out of the plugin folder: NavAuth creates it again from " +
          "$GENERAL. Then start again: $DOCS"
      )
    }
    refuseShared(generalFile)
    val name = moveAside(generalFile)
    logger.info(
      "{} holds every setting of {}; the old {} is kept as {}.",
      CONFIG,
      GENERAL,
      GENERAL,
      name,
    )
    return name
  }

  private fun refuseShared(file: Path) {
    val how = sharing(file) ?: return
    throw ConfigMigrationException(
      "$GENERAL is $how. NavAuth now reads its settings from $CONFIG and has to rename " +
        "$GENERAL, which other proxies or a new container using the same $GENERAL would not " +
        "see: they would start with defaults, such as an empty H2 database. NavAuth changed " +
        "nothing. Share or mount $CONFIG instead of $GENERAL (with the same content; share or " +
        "mount the whole folder if you can), then start again: $DOCS"
    )
  }

  private fun splitLayout(version: Int) =
    ConfigMigrationException(
      "$GENERAL has $VERSION_KEY $version and there is no $CONFIG: it was written by a " +
        "development build of NavAuth that kept the settings in several files (database.yml, " +
        "passwords.yml, two-factor.yml, …). NavAuth now keeps them in $CONFIG and changed " +
        "nothing. Either put the $GENERAL.bak-before-v1 that build left back as $GENERAL " +
        "(settings changed in the other files since are not taken over), or merge $GENERAL and " +
        "those files into $CONFIG by hand (each file is one section of it). Then start again: " +
        DOCS
    )

  private fun readMapping(file: Path): MappingNode {
    val root = ConfigYaml.read(file)
    return when {
      // empty, or `---` or `~` alone: okaeri reads such a file as empty too
      root == null || ConfigYaml.isNull(root) -> ConfigYaml.mapping()
      root is MappingNode -> root
      else ->
        throw ConfigMigrationException(
          "${file.fileName} must hold key: value lines at the top level; fix it, then start again"
        )
    }
  }

  private fun readVersion(document: MappingNode, fileName: String): Int {
    val node =
      document.value.lastOrNull { ConfigYaml.keyOf(it) == VERSION_KEY }?.valueNode ?: return 0
    if (ConfigYaml.isNull(node)) return 0
    val version = (node as? ScalarNode)?.value?.trim()?.toIntOrNull()
    if (version == null || version < 0) {
      throw ConfigMigrationException(
        "$VERSION_KEY in $fileName must be a whole number of 0 or more; NavAuth sets it itself, " +
          "do not change it"
      )
    }
    return version
  }

  private fun setVersion(document: MappingNode, version: Int) {
    val tuple = NodeTuple(ConfigYaml.scalar(VERSION_KEY), ConfigYaml.scalar("$version", Tag.INT))
    val tuples = document.value
    val index = tuples.indexOfFirst { ConfigYaml.keyOf(it) == VERSION_KEY }
    tuples.removeIf { ConfigYaml.keyOf(it) == VERSION_KEY }
    tuples.add(if (index >= 0) index else 0, tuple)
  }

  /**
   * Copies `config.yml` as it is on disk to `config.yml.bak-before-v<version>`.
   *
   * @return the name of the backup
   */
  private fun copyAside(file: Path, version: Int): String {
    val content = Files.readAllBytes(file)
    return freeBackupName(file, version, content) { store.write(it, content, file) }
  }

  /**
   * Moves `general.yml` to `general.yml.bak-before-v1`.
   *
   * @return the name it has now
   */
  private fun moveAside(file: Path): String {
    val content = Files.readAllBytes(file)
    val name = freeBackupName(file, 1, content) { store.move(file, it) }
    // a backup with the same bytes already existed: the file is not needed twice
    if (Files.exists(file)) store.delete(file)
    return name
  }

  /**
   * Finds the backup name of [file] before [version]: a backup with the same bytes (left by an
   * interrupted run) is reused; a different file of that name is never replaced, the next free name
   * `…-2`, `…-3` is used and passed to [create].
   */
  private fun freeBackupName(
    file: Path,
    version: Int,
    content: ByteArray,
    create: (Path) -> Unit,
  ): String {
    val base = "${file.fileName}.bak-before-v$version"
    var attempt = 1
    while (true) {
      val name = if (attempt == 1) base else "$base-$attempt"
      val path = dataDirectory.resolve(name)
      if (!Files.exists(path)) {
        create(path)
        return name
      }
      if (Files.readAllBytes(path).contentEquals(content)) return name
      attempt++
    }
  }

  private companion object {
    // frozen: general.yml held the version before 1, config.yml holds it from 1 on
    const val GENERAL = "general.yml"
    const val CONFIG = "config.yml"
    const val VERSION_KEY = "configVersion"
    const val DOCS = "https://navio1430.github.io/NavAuth/docs/configuration/config-files.html"
  }
}

/**
 * What [ConfigMigrator.migrate] did.
 *
 * @property version `configVersion` of `config.yml` afterwards; null when there was neither
 *   `config.yml` nor `general.yml` (a fresh install)
 * @property backups names of the backups written, reused or moved aside, oldest first
 * @property warnings what the admin was warned about in the log
 */
data class ConfigMigrationResult(
  val version: Int?,
  val backups: List<String>,
  val warnings: List<String>,
)
