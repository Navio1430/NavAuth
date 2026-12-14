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

package pl.spcode.navauth.common.infra.persistence.exposed

import org.jetbrains.exposed.v1.core.Table
import pl.spcode.navauth.common.infra.database.integrity.AccountIntegrity

/**
 * `navauth_credentials_orphans`: credentials rows taken out of `navauth_credentials`, copied as
 * they were (any value, even one NavAuth cannot read), with the reason and the time. Only written.
 */
object CredentialsBackupTable : Table(AccountIntegrity.BACKUP_TABLE) {
  val id = long("id").autoIncrement()
  val uuid = varchar("uuid", 48).nullable()
  val passwordHash = varchar("passwordHash", 255).nullable()
  val algo = varchar("algo", 100).nullable()
  val twoFactorSecret = varchar("twoFactorSecret", 255).nullable()
  val reason = varchar("reason", 40)
  /** Epoch milliseconds. */
  val movedAt = long("moved_at")

  override val primaryKey = PrimaryKey(id)
}
