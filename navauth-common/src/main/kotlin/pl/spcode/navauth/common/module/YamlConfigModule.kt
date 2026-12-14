/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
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

package pl.spcode.navauth.common.module

import com.eternalcode.multification.notice.resolver.NoticeResolverDefaults
import com.eternalcode.multification.okaeri.MultificationSerdesPack
import com.google.inject.AbstractModule
import eu.okaeri.configs.ConfigManager
import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.serdes.commons.SerdesCommons
import eu.okaeri.configs.yaml.snakeyaml.YamlSnakeYamlConfigurer
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import kotlin.reflect.KClass
import pl.spcode.navauth.common.config.serdes.TextComponentSerdesPack

class YamlConfigModule<T : OkaeriConfig>(
  val configClass: KClass<T>,
  val configFile: File,
  val autoBindSubconfigs: Boolean = false,
) : AbstractModule() {

  override fun configure() {

    val noticeRegistry = NoticeResolverDefaults.createRegistry()

    val configInstance =
      ConfigManager.create(configClass.java) {
        it.configure { opt ->
          opt.configurer(
            YamlSnakeYamlConfigurer(),
            SerdesCommons(),
            MultificationSerdesPack(noticeRegistry),
            TextComponentSerdesPack(),
          )
          opt.bindFile(configFile)
        }
        it.saveDefaults()
        // load(true), without the stream okaeri never closes ([reload])
        reload(it)
        fillEmptySections(it)
        it.save()
      }

    bind(configClass.java).toInstance(configInstance)

    // Auto-bind subconfigs globally if enabled
    if (autoBindSubconfigs) {
      bindSubconfigsRecursively(configInstance)
    }
  }

  companion object {

    /**
     * Loads [config] again from its file. okaeri's `load()` (and `load(true)`) opens the file and
     * never closes the stream: one handle per load stays open, and on Windows an open file cannot
     * be replaced or deleted. The bytes are read here instead.
     */
    fun reload(config: OkaeriConfig) {
      config.load(Files.readAllBytes(config.bindFile))
    }
  }

  /**
   * A section left empty in the file (`twoFactorAuthConfig:` with nothing below it) is read as
   * null; it gets its defaults, written into the file by the next save, so the bound instance and
   * the file show the values in use.
   */
  private fun fillEmptySections(config: OkaeriConfig) {
    config.javaClass.declaredFields.forEach { field ->
      if (Modifier.isStatic(field.modifiers)) return@forEach
      if (!OkaeriConfig::class.java.isAssignableFrom(field.type)) return@forEach
      field.isAccessible = true
      val section =
        field.get(config) as OkaeriConfig?
          ?: (field.type.getDeclaredConstructor().newInstance() as OkaeriConfig).also {
            field.set(config, it)
          }
      if (section !== config) fillEmptySections(section)
    }
  }

  private fun bindSubconfigsRecursively(parentConfig: Any) {
    parentConfig.javaClass.declaredFields.forEach { field ->
      field.isAccessible = true
      val value = field.get(parentConfig)
      if (value is OkaeriConfig && value != parentConfig) {
        // Bind by exact class, suppress unchecked cast
        @Suppress("UNCHECKED_CAST") bind(field.type as Class<OkaeriConfig>).toInstance(value)
        bindSubconfigsRecursively(value)
      }
    }
  }
}
