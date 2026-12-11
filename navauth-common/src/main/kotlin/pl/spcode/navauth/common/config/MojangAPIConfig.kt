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

package pl.spcode.navauth.common.config

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import eu.okaeri.configs.annotation.Header
import java.time.Duration
import pl.spcode.navauth.common.domain.mojang.MojangProfileApi

@Header(
  "NavAuth premium name lookups: the profile APIs that tell whether a name is premium.",
  "https://navio1430.github.io/NavAuth/docs/configuration/premium-name-lookups.html",
)
class MojangAPIConfig : OkaeriConfig() {

  @Comment(
    "How long a premium answer (the name belongs to a Mojang account) is kept before the APIs are",
    "asked again. With Redis (redis.yml) every proxy shares the answers for this long. 0s keeps none.",
  )
  var profileCacheTTL: Duration = Duration.ofMinutes(5)

  @Comment(
    "How long a \"not premium\" answer is kept; only joins use it. null: as long as profileCacheTTL."
  )
  var profileNotFoundCacheTTL: Duration? = null

  @Comment(
    "Most answers kept in the proxy's memory; the least recently used go first. 0 keeps none."
  )
  var profileCacheMaxSize: Long = 100_000

  @Comment(
    "Order of API providers to use when resolving a Mojang profile.",
    "Available providers: PLAYERDB, MINETOOLS, MOJANG",
    "The first provider in this list that returns a result will be used.",
    "A provider that is rate limited or recently failed is skipped or asked last (see below).",
  )
  var apiOrder: List<MojangProfileApi> =
    listOf(MojangProfileApi.PLAYERDB, MojangProfileApi.MINETOOLS, MojangProfileApi.MOJANG)

  @Comment("Timeout for each individual API call") var apiTimeout: Duration = Duration.ofSeconds(5)

  @Comment(
    "A provider that answers HTTP 429 (too many requests) is not asked until the time in its",
    "Retry-After header has passed (at most 1 hour). Without that header (Mojang sends none) it is",
    "not asked for this long; every further 429 in a row doubles it, up to 10 minutes.",
  )
  var rateLimitCooldown: Duration = Duration.ofSeconds(60)

  @Comment(
    "A provider that failed (timeout, server error, unreadable answer) is asked after the others",
    "for this long. 0s keeps asking it in its place in apiOrder.",
  )
  var failureCooldown: Duration = Duration.ofSeconds(30)
}
