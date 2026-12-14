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

/**
 * Config version 1: the settings file is `config.yml`, no longer `general.yml` (0.4.0 and earlier).
 * Keys, sections and values stay exactly as they are; keys added since get their defaults when the
 * file is loaded. The step changes nothing in the tree: [ConfigMigrator] writes it to `config.yml`
 * and then moves `general.yml` aside, because before version 1 the version lives in `general.yml`.
 */
internal object RenameGeneralConfigMigration : ConfigMigration {

  override val version: Int = 1

  override val description: String = "general.yml renamed to config.yml"

  override fun migrate(context: ConfigMigrationContext) {
    // nothing to change: the layout of the keys is the one of general.yml
  }
}
