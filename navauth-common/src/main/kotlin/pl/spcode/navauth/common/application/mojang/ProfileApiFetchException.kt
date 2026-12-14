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

package pl.spcode.navauth.common.application.mojang

import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.domain.user.Username

/**
 * The profile lookup of [username] could not be answered: no API found the profile, and at least
 * one failed or was skipped for a rate limit, without Mojang answering "not found". [outcome] says
 * what each API answered, e.g. `MINETOOLS: not found, MOJANG: rate limited`; [causes] are the
 * failures of the APIs that were asked.
 */
class ProfileApiFetchException(
  username: Username,
  val causes: List<Exception>,
  val outcome: String = "every API failed",
) : RuntimeException("Profile lookup of ${username.value} failed ($outcome)") {

  init {
    val logger: Logger = LoggerFactory.getLogger(ProfileApiFetchException::class.java)
    logger.error("Profile lookup of {} failed ({}). Errors:", username.value, outcome)
    causes.forEach { logger.error("  - {}", it.message, it) }
  }
}
