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

package pl.spcode.navauth.common.shared.qr

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The data of the 2FA QR code ([QrMapRenderer] draws it): an `otpauth://totp/` key URI. Only the
 * fields NavAuth can honour are written: account name, secret and issuer. The algorithm (SHA-1),
 * digits (6) and period (30 s) are the defaults every app assumes and the ones `TOTP2FA` checks
 * codes with; writing them would only make the code larger.
 */
class QRCodeGenerator {

  companion object {
    /** With both at most this long (letters and digits), the code keeps 2+ pixels per square. */
    const val MAX_ISSUER_LENGTH = 64
    const val MAX_ACCOUNT_NAME_LENGTH = 64

    /**
     * The URI authenticator apps read. [accountName] and [issuer] are cut to their maximum and
     * percent-encoded; a `:` in the account name stays, it separates an issuer prefix.
     */
    fun otpAuthUri(accountName: String, secret: String, issuer: String): String {
      val label = encode(accountName.take(MAX_ACCOUNT_NAME_LENGTH)).replace("%3A", ":")
      val issuerParam = encode(issuer.take(MAX_ISSUER_LENGTH))
      return "otpauth://totp/$label?secret=$secret&issuer=$issuerParam"
    }

    /** Percent-encoding of a URI part: a space is %20, not '+'. */
    private fun encode(value: String): String =
      URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
  }
}
