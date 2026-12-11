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
        // load(true) reads and saves the file, but okaeri's load(File) never closes its stream:
        // read the bytes here so no handle stays open (Windows cannot replace an open file)
        it.load(configFile.readBytes())
        it.save()
      }

    bind(configClass.java).toInstance(configInstance)

    // Auto-bind subconfigs globally if enabled
    if (autoBindSubconfigs) {
      bindSubconfigsRecursively(configInstance)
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
