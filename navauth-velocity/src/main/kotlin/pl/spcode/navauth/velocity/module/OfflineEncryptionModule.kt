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

package pl.spcode.navauth.velocity.module

import com.google.inject.AbstractModule
import com.google.inject.Provides
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.ProxyServer
import pl.spcode.navauth.common.config.OfflineEncryptionConfig
import pl.spcode.navauth.velocity.infra.offlineencryption.OfflineEncryptionRuntime

/** Offline encryption: Velocity's internals are looked up only when it is enabled. */
class OfflineEncryptionModule : AbstractModule() {

  @Provides
  @Singleton
  fun offlineEncryptionRuntime(
    config: OfflineEncryptionConfig,
    proxyServer: ProxyServer,
  ): OfflineEncryptionRuntime =
    if (config.enabled) OfflineEncryptionRuntime.start(proxyServer)
    else OfflineEncryptionRuntime.DISABLED
}
