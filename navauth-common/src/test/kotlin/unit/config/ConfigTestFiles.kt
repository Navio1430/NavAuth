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

package unit.config

import com.google.inject.Guice
import com.google.inject.Injector
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import pl.spcode.navauth.common.module.ConfigModules

/** Plugin folders of config tests, started the way the plugin starts. */
object ConfigTestFiles {

  /**
   * `general.yml` as written by the config classes of a release (same okaeri version in all of
   * them), every section with values other than the defaults.
   */
  val legacyFixtures =
    listOf(
      "general-0.3.0.yml",
      "general-0.4.0.yml",
      "general-0.4.0-from-0.3.0.yml",
      "general-0.5.0-before-split.yml",
      "general-0.5.0-before-split-from-0.3.0.yml",
    )

  /** Files every start has afterwards. */
  val allFiles =
    setOf(
      "general.yml",
      "database.yml",
      "passwords.yml",
      "two-factor.yml",
      "usernames.yml",
      "premium-lookups.yml",
      "offline-encryption.yml",
      "messages.yml",
      "commands.yml",
      "migration.yml",
      "redis.yml",
      "database-cache.yml",
    )

  fun fixture(name: String): ByteArray =
    ConfigTestFiles::class.java.getResourceAsStream("/config/legacy/$name")?.use { it.readBytes() }
      ?: error("fixture $name not found")

  fun newPluginFolder(): Path = Files.createTempDirectory("navauth-configs")

  /** A plugin folder holding [fixture] as its `general.yml`. */
  fun pluginFolderWith(fixture: String): Path =
    newPluginFolder().also { Files.write(it.resolve("general.yml"), fixture(fixture)) }

  /** Migrates and loads every config file of [folder], as the plugin does on start. */
  fun start(folder: Path): Injector = Guice.createInjector(ConfigModules.create(folder))

  /** Every file of [folder] with its content. */
  fun snapshot(folder: Path): Map<String, String> =
    folder.listDirectoryEntries().associate { it.name to String(it.readBytes(), Charsets.UTF_8) }

  /** [folder]/[name] read as plain data (maps, lists, strings, numbers). */
  @Suppress("UNCHECKED_CAST")
  fun data(folder: Path, name: String): Map<String, Any?> =
    yaml().load<Any?>(Files.readString(folder.resolve(name))) as Map<String, Any?>

  @Suppress("UNCHECKED_CAST")
  fun data(bytes: ByteArray): Map<String, Any?> =
    yaml().load<Any?>(String(bytes, Charsets.UTF_8)) as Map<String, Any?>

  private fun yaml() = Yaml(SafeConstructor(LoaderOptions()))
}
