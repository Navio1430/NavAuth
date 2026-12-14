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

package pl.spcode.navauth.velocity

import com.google.inject.Inject
import com.google.inject.Injector
import com.google.inject.Key
import com.google.inject.Singleton
import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.Dependency
import com.velocitypowered.api.plugin.Plugin
import com.velocitypowered.api.plugin.annotation.DataDirectory
import com.velocitypowered.api.proxy.ProxyServer
import dev.rollczi.litecommands.LiteCommands
import dev.rollczi.litecommands.velocity.LiteVelocityFactory
import java.nio.file.Path
import net.kyori.adventure.text.Component
import org.bstats.velocity.Metrics
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.api.NavAuthAPI
import pl.spcode.navauth.common.application.credentials.UserCredentialsService
import pl.spcode.navauth.common.command.exception.MissingPermissionException
import pl.spcode.navauth.common.command.exception.UserResolveException
import pl.spcode.navauth.common.command.handler.UserResolveExceptionHandler
import pl.spcode.navauth.common.command.user.UsernameOrUuidParser
import pl.spcode.navauth.common.command.user.UsernameOrUuidRaw
import pl.spcode.navauth.common.config.TwoFactorAuthConfig
import pl.spcode.navauth.common.infra.database.DatabaseManager
import pl.spcode.navauth.common.infra.database.integrity.DatabaseChangesNotApprovedException
import pl.spcode.navauth.common.infra.redis.SharedRedis
import pl.spcode.navauth.common.module.*
import pl.spcode.navauth.common.shared.qr.QRCodeGenerator
import pl.spcode.navauth.velocity.command.CommandsRegistry
import pl.spcode.navauth.velocity.command.configurer.CommandConfigurer
import pl.spcode.navauth.velocity.infra.command.VelocityInvalidUsageHandler
import pl.spcode.navauth.velocity.infra.command.VelocityMissingPermissionExceptionHandler
import pl.spcode.navauth.velocity.infra.command.VelocityMissingPermissionHandler
import pl.spcode.navauth.velocity.infra.component.VelocityAudienceProvider
import pl.spcode.navauth.velocity.infra.packetevents.PacketEventsIntegration
import pl.spcode.navauth.velocity.listener.VelocityListenersRegistry
import pl.spcode.navauth.velocity.module.OfflineEncryptionModule
import pl.spcode.navauth.velocity.module.QrMapModule
import pl.spcode.navauth.velocity.module.SchedulerModule
import pl.spcode.navauth.velocity.module.VelocityCommandsModule
import pl.spcode.navauth.velocity.module.VelocityMultificationsModule
import pl.spcode.navauth.velocity.module.VelocityServicesModule
import pl.spcode.navauth.velocity.multification.VelocityViewerProvider

@Plugin(
  id = NavAuthVelocity.PLUGIN_ID,
  name = "NavAuth",
  version = BuildParameters.VERSION,
  url = "https://spcode.pl/navauth",
  description =
    "Minecraft login plugin built for speed, security, and seamless player authentication.",
  authors = ["Navio1430"],
  // optional: dialogs (Minecraft 1.21.6+) are sent through it
  dependencies = [Dependency(id = "packetevents", optional = true)],
)
@Singleton
class NavAuthVelocity
@Inject
constructor(
  val parentInjector: Injector,
  val proxyServer: ProxyServer,
  @param:DataDirectory val dataDirectory: Path,
  val metricsFactory: Metrics.Factory,
) : VelocityPluginProvider {

  private val logger: Logger = LoggerFactory.getLogger(NavAuthVelocity::class.java)

  lateinit var injector: Injector

  lateinit var liteCommands: LiteCommands<CommandSource>

  /**
   * The object Velocity registered as NavAuth's plugin: this class in the fat jar, the library
   * loader that created this class in the standard jar. Known once Velocity has created the
   * plugins.
   */
  private val pluginInstance: Any by lazy {
    proxyServer.pluginManager.getPlugin(PLUGIN_ID).flatMap { it.instance }.orElse(this)
  }

  @Subscribe
  fun onProxyInitializeEvent(event: ProxyInitializeEvent) {
    try {
      logger.info("Initializing NavAuth plugin...")

      // brings older config files to the current layout before anything loads them
      val configModules = ConfigModules.create(dataDirectory)

      val velocityViewerProvider = VelocityViewerProvider(proxyServer)

      val packetEventsLoaded = proxyServer.pluginManager.isLoaded(PacketEventsIntegration.PLUGIN_ID)

      injector =
        parentInjector.createChildInjector(
          PluginDirectoryModule(dataDirectory),
          // loading hierarchy here is crucial
          *configModules.toTypedArray(),
          ExecutorsModule(),
          EventsModule(),
          VelocityMultificationsModule(velocityViewerProvider),
          VelocityCommandsModule(),
          SchedulerModule(this, proxyServer.scheduler),
          GsonModule(),
          HttpClientModule(),
          DataPersistenceModule(),
          ServicesModule(),
          VelocityServicesModule(),
          QrMapModule(packetEventsLoaded),
          OfflineEncryptionModule(),
          MigrationModule(),
        )

      // Database must be connected (and migrated) before any repository/service is resolved,
      // because repositories depend on the bound Exposed Database.
      connectAndInitDatabase()
      // optional; connects in the background, NavAuth works while Redis is unreachable
      injector.getInstance(SharedRedis::class.java).start()

      val apiImpl = injector.getInstance(NavAuthApiImpl::class.java)
      NavAuthAPI.setAPIInstance(apiImpl)

      // initialize bstats
      val pluginId = 28777
      metricsFactory.make(pluginInstance, pluginId)

      registerListeners(injector)
      registerCommands(injector)
      registerQrMap(injector, packetEventsLoaded)

      // in the background: a large credentials table must not delay the startup
      injector.getInstance(UserCredentialsService::class.java).logPasswordAlgorithmCounts()
    } catch (ex: Throwable) {
      val notApproved =
        generateSequence(ex) { it.cause }
          .filterIsInstance<DatabaseChangesNotApprovedException>()
          .firstOrNull()
      if (notApproved != null) {
        // the admin has to approve database changes: their message says how, no stack trace
        logger.error("{} Shutting down the server...", notApproved.message)
        proxyServer.shutdown(Component.text("NavAuth: database changes wait for approval"))
        return
      }
      // a LinkageError (missing bundled class) must stop the proxy too, never leave it without auth
      logger.error("Could not initialize NavAuth plugin, shutting down the server...", ex)
      proxyServer.shutdown(Component.text("NavAuth initialization failure"))
    }
  }

  fun connectAndInitDatabase() {
    injector.getInstance(DatabaseManager::class.java).connectAndInit()
  }

  fun registerCommands(injector: Injector) {
    val commands = CommandsRegistry.getWithInjection(injector)

    val userArgumentParser =
      injector.getInstance(object : Key<UsernameOrUuidParser<CommandSource>>() {})

    this.liteCommands =
      LiteVelocityFactory.builder(this.proxyServer)
        .commands(*commands.toTypedArray())
        .argumentParser(UsernameOrUuidRaw::class.java, userArgumentParser)
        .exception(
          UserResolveException::class.java,
          UserResolveExceptionHandler(VelocityAudienceProvider(proxyServer)),
        )
        .editorGlobal(injector.getInstance(CommandConfigurer::class.java))
        .exception(
          MissingPermissionException::class.java,
          injector.getInstance(VelocityMissingPermissionExceptionHandler::class.java),
        )
        .missingPermission(injector.getInstance(VelocityMissingPermissionHandler::class.java))
        .invalidUsage(injector.getInstance(VelocityInvalidUsageHandler::class.java))
        .build()
  }

  fun registerListeners(injector: Injector) {
    val listeners = VelocityListenersRegistry.getWithInjection(injector)
    listeners.forEach { proxyServer.eventManager.register(pluginInstance, it) }
  }

  /** The 2FA setup shows its QR code on a map, sent through the optional PacketEvents plugin. */
  fun registerQrMap(injector: Injector, packetEventsLoaded: Boolean) {
    if (packetEventsLoaded) {
      PacketEventsIntegration.register(injector)
      logger.info("PacketEvents found: the 2FA setup (/setup2fa) shows its QR code on a map")
      val twoFactor = injector.getInstance(TwoFactorAuthConfig::class.java)
      if (twoFactor.issuer.length > QRCodeGenerator.MAX_ISSUER_LENGTH) {
        logger.warn(
          "twoFactorAuthConfig.issuer in config.yml is longer than {} characters; the QR code uses the first {}",
          QRCodeGenerator.MAX_ISSUER_LENGTH,
          QRCodeGenerator.MAX_ISSUER_LENGTH,
        )
      }
    } else {
      logger.warn(
        "The PacketEvents plugin is not installed: players cannot set up 2FA (/setup2fa) until it " +
          "is. Logins with 2FA keep working."
      )
    }
  }

  @Subscribe
  fun shutdown(event: ProxyShutdownEvent) {
    // both stay uninitialized when the startup failed
    if (::injector.isInitialized) {
      injector.getInstance(SharedRedis::class.java).close()
      injector.getInstance(DatabaseManager::class.java).closeConnections()
    }
    if (proxyServer.pluginManager.isLoaded(PacketEventsIntegration.PLUGIN_ID)) {
      PacketEventsIntegration.unregister()
    }
    if (::liteCommands.isInitialized) {
      liteCommands.unregister()
    }

    logger.info("Goodbye!")
  }

  override fun provideInstance(): Any {
    return pluginInstance
  }

  companion object {
    const val PLUGIN_ID = "navauth"
  }
}
