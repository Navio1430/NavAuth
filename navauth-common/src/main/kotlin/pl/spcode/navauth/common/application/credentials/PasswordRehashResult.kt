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

package pl.spcode.navauth.common.application.credentials

/** What [UserCredentialsService.rehashAfterLogin] did with a password after a login. */
enum class PasswordRehashResult {
  /** The password is stored again with the configured algorithm and settings. */
  REHASHED,

  /** The stored hash already uses the configured algorithm and settings (or no password). */
  NOT_NEEDED,

  /** `passwordsConfig.rehashOnLogin` in `config.yml` is off. */
  DISABLED,

  /**
   * The configured algorithm cannot hash this password (BCrypt and a password over 72 bytes, kept
   * from another algorithm): the old hash stays, and every login keeps it.
   */
  UNSUPPORTED_PASSWORD,

  /** A rehash of this account is already queued or running. */
  ALREADY_QUEUED,

  /** The encryption queue was saturated: skipped, tried again at the next login. */
  QUEUE_SATURATED,

  /** The password was changed or removed meanwhile; that change is kept. */
  PASSWORD_CHANGED,

  /** Hashing or storing failed; the old hash stays and is tried again at the next login. */
  FAILED,
}
