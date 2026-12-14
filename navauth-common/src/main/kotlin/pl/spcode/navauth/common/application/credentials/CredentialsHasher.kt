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

package pl.spcode.navauth.common.application.credentials

import pl.spcode.navauth.common.infra.crypto.HashedPassword
import pl.spcode.navauth.common.infra.crypto.PasswordHash

interface CredentialsHasher {

  fun hash(password: String): HashedPassword

  fun verify(password: String, passwordHash: PasswordHash): Boolean

  /**
   * Whether [passwordHash], a hash of this hasher's own algorithm, was made with weaker settings
   * than [hash] uses now (a lower cost), so a login should hash the password again. A format whose
   * hashes carry no settings, or a hash this hasher cannot read, answers false.
   */
  fun needsRehash(passwordHash: PasswordHash): Boolean = false

  /** Whether [hash] accepts [password]; BCrypt refuses passwords over 72 bytes. */
  fun canHash(password: String): Boolean = true
}
