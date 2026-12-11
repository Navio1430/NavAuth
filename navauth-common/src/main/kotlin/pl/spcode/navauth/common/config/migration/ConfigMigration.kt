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
 * [version] is above `configVersion` of `general.yml`, in order, before any config is loaded; after
 * the step it writes `general.yml` with `configVersion: version`.
 *
 * A step must be idempotent: when the proxy stops in the middle of it, the next start runs it again
 * on the files as they were left. It writes other files only through [ConfigMigrationContext]
 * (atomic writes) and changes `general.yml` only through the context. It checks every file before
 * it writes the first one and throws [ConfigMigrationException] when the admin has to decide (never
 * replaces settings it did not write itself).
 *
 * A step is frozen once released: it names files and keys as they were at its version, never
 * through today's classes or constants (a later step moves them further).
 */
interface ConfigMigration {

  /** `configVersion` of `general.yml` after this step; the steps are numbered 1, 2, 3, … */
  val version: Int

  /** What the step does, for the startup log. */
  val description: String

  /**
   * Top-level keys of `general.yml` this step moves away, each with the file that holds it now.
   * When one of them is found in `general.yml` of a later version (an older NavAuth wrote it back
   * after a downgrade), it is ignored and a warning names it.
   */
  val movedKeys: Map<String, String>
    get() = emptyMap()

  fun migrate(context: ConfigMigrationContext)
}
