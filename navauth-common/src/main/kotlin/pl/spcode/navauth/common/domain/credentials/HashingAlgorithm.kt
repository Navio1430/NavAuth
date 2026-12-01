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

package pl.spcode.navauth.common.domain.credentials

enum class HashingAlgorithm {
  BCRYPT,
  ARGON2,
  SHA256,
  SHA512,
  // LibreLogin's hashes are doubly hashed
  LIBRELOGIN_SHA256,
  LIBRELOGIN_SHA512,
  // LibreLogin's LOGIT-SHA-256 (imported from LogIt): one SHA-256 of password + salt; verify only
  LIBRELOGIN_LOGIT_SHA256,
}
