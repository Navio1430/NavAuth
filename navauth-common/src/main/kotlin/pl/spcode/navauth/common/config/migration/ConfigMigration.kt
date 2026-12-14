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
 * One step of the layout of NavAuth's config files. [ConfigMigrator] runs every step whose
 * [version] is above `configVersion` of `config.yml` (of `general.yml` before version 1), in order,
 * before any config is loaded; after the step it writes `config.yml` with `configVersion: version`.
 *
 * A step must be idempotent: when the proxy stops in the middle of it, the next start runs it again
 * on the files as they were left. It changes the settings file only through the context's node tree
 * and writes other files only through [ConfigMigrationContext.write] (atomic writes). It checks
 * every file before it writes the first one and throws [ConfigMigrationException] when the admin
 * has to decide (never replaces settings it did not write itself).
 *
 * A step is frozen once released: it names files and keys as they were at its version, never
 * through today's classes or constants (a later step moves them further).
 */
interface ConfigMigration {

  /** `configVersion` of `config.yml` after this step; the steps are numbered 1, 2, 3, … */
  val version: Int

  /** What the step does, for the startup log. */
  val description: String

  fun migrate(context: ConfigMigrationContext)
}
