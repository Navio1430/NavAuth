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

package pl.spcode.navauth.velocity.module

import com.google.inject.AbstractModule
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.ProxyServer
import pl.spcode.navauth.velocity.application.auth.session.VelocityAuthSessionFactory
import pl.spcode.navauth.velocity.application.bedrock.BedrockPlayerProvider
import pl.spcode.navauth.velocity.application.bedrock.FloodgateBedrockPlayerProvider
import pl.spcode.navauth.velocity.application.bedrock.NoBedrockPlayers
import pl.spcode.navauth.velocity.application.server.VelocityServerConnectService
import pl.spcode.navauth.velocity.application.server.VelocityServerSelectionService

class VelocityServicesModule(private val proxyServer: ProxyServer) : AbstractModule() {

  override fun configure() {
    bind(BedrockPlayerProvider::class.java)
      .toInstance(
        if (proxyServer.pluginManager.isLoaded("floodgate")) FloodgateBedrockPlayerProvider()
        else NoBedrockPlayers
      )

    bind(VelocityAuthSessionFactory::class.java).`in`(Singleton::class.java)

    bind(VelocityServerSelectionService::class.java).`in`(Singleton::class.java)

    bind(VelocityServerConnectService::class.java).`in`(Singleton::class.java)
  }
}
