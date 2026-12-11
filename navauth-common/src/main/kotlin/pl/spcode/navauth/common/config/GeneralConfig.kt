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

package pl.spcode.navauth.common.config

import eu.okaeri.configs.OkaeriConfig
import eu.okaeri.configs.annotation.Comment
import java.time.Duration
import pl.spcode.navauth.common.config.migration.ConfigMigrations

/**
 * `general.yml`: the general login settings. Database, passwords, 2FA, usernames and premium name
 * lookups have their own files ([pl.spcode.navauth.common.module.ConfigModules]).
 */
open class GeneralConfig : OkaeriConfig() {

  @Comment(
    "Layout version of NavAuth's config files. Do not change it: NavAuth updates older files on",
    "start (it moves settings between files) and then sets it.",
  )
  var configVersion: Int = ConfigMigrations.LATEST_VERSION

  @Comment(
    "The backend servers players should be sent to after successful authentication.",
    "Players are LoadBalanced with 'least conn' by default.",
    "If no servers are defined, then we won't do anything on the initial server event.",
  )
  var initialServers: List<String> = listOf("paper")
    protected set

  @Comment(
    "The limbo server players should be sent to while waiting for an authentication.",
    "Players are LoadBalanced with 'least conn' by default.",
    "There must be at least 1 properly registered server available.",
  )
  var limboServers: List<String> = listOf("limbo")
    protected set

  @Comment("Maximum number of login attempts before kicking the player.")
  var maxLoginAttempts: Int = 3

  @Comment("Maximum time of registration.")
  var maxRegistrationDuration: Duration = Duration.ofSeconds(30)

  @Comment("Interval between each register instruction multification.")
  var intervalBetweenRegisterMultification: Duration = Duration.ofSeconds(3)

  @Comment("Maximum time of login.") var maxLoginDuration: Duration = Duration.ofSeconds(20)

  @Comment("Interval between each login instruction multification.")
  var intervalBetweenLoginMultification: Duration = Duration.ofSeconds(3)

  @Comment("Delay before sending multification on a successful premium authentication.")
  var premiumAuthMultificationDelay: Duration = Duration.ofSeconds(1)

  @Comment(
    "Longest time other plugins (e.g. an antibot check on the limbo) may hold a player",
    "through NavAuth's API before the login or registration starts, or before a premium",
    "player is marked as logged in. A player still held after this time is disconnected.",
  )
  var maxPreAuthHold: Duration = Duration.ofSeconds(60)

  @Comment(
    "When a non-premium user tries to join with a premium nickname,",
    "an 'invalid session' error occurs. This is default Minecraft behavior.",
    "Should we cache premium connections and send a more descriptive message",
    "when they try to join again after getting disconnected right after the preLogin event?",
    "",
    "We cache player uuid, IP and protocol version.",
  )
  var descriptiveInvalidSessionEnabled = true

  @Comment(
    "Max time (milliseconds) to consider a reconnect as an invalid session connection.",
    "(You can set this a little higher than the reconnect throttle from other plugins.)",
  )
  var descriptiveInvalidSessionCacheTimeMs = 8000
}
