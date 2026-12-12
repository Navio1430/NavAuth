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

package pl.spcode.navauth.velocity.infra.offlineencryption

import com.velocitypowered.api.proxy.ProxyServer
import java.security.SecureRandom
import java.time.Duration
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * What offline encryption runs with, set up once at startup. [internals] and [keys] are `null` when
 * the feature is off or Velocity lacks something it needs; then no connection is asked.
 * [keyExchange] is `null` when Velocity lacks the Minecraft 26.4 key exchange (or the rest); then
 * 26.4 connections are not asked.
 */
class OfflineEncryptionRuntime(
  /** `offlineEncryptionConfig.enabled` of `config.yml` (join notices are sent only then). */
  val enabled: Boolean,
  val internals: VelocityLoginInternals?,
  val keys: RotatingKeyPair?,
  val clientVersionProbe: ClientVersionProbe,
  val random: SecureRandom = SecureRandom(),
  val timeout: Duration = OfflineEncryptionExchange.TIMEOUT,
  val keyExchange: VelocityKeyExchangeInternals? = null,
) {

  companion object {
    private val logger: Logger = LoggerFactory.getLogger(OfflineEncryptionRuntime::class.java)

    /** Plugin id of ViaVersion, only for the startup log line. */
    private const val VIAVERSION_PLUGIN_ID = "viaversion"

    val DISABLED = OfflineEncryptionRuntime(false, null, null, ClientVersionProbe.NO_TRANSLATION)

    /**
     * Finds Velocity's internals and creates NavAuth's first RSA key pair. Never throws: whatever
     * is missing turns the exchange off with a warning, and players join unencrypted. Without the
     * 26.4 key exchange only 26.4 players join unencrypted (one startup line says why).
     */
    fun start(proxyServer: ProxyServer): OfflineEncryptionRuntime {
      val internals =
        when (
          val lookup = ReflectiveVelocityLoginInternals.find(proxyServer.javaClass.classLoader)
        ) {
          is VelocityInternalsLookup.Found -> lookup.internals
          is VelocityInternalsLookup.Missing -> {
            logger.warn(
              "Offline encryption is enabled, but this Velocity build does not have what it " +
                "needs ({}: {}). Players join unencrypted until NavAuth supports this build.",
              lookup.member,
              lookup.cause.toString(),
            )
            return OfflineEncryptionRuntime(true, null, null, ClientVersionProbe.NO_TRANSLATION)
          }
        }
      val random = SecureRandom()
      val keys =
        try {
          RotatingKeyPair.rsa(random)
        } catch (e: Exception) {
          logger.warn("Offline encryption could not create its key; players join unencrypted", e)
          return OfflineEncryptionRuntime(true, null, null, ClientVersionProbe.NO_TRANSLATION)
        }
      val keyExchangeLookup =
        ReflectiveVelocityKeyExchangeInternals.find(proxyServer.javaClass.classLoader)
      // PacketEvents encodes what the proxy writes: a release without 26.4 fails Apply Options
      val packetEventsBlocker =
        if (keyExchangeLookup is KeyExchangeLookup.Found) {
          PacketEventsCompatibility.keyExchangeBlocker(proxyServer)
        } else null
      val keyExchange =
        (keyExchangeLookup as? KeyExchangeLookup.Found)?.internals.takeIf {
          packetEventsBlocker == null
        }
      logger.info(
        "Offline encryption enabled: cracked players on Minecraft {} to {} get an encrypted connection",
        "1.20.5",
        if (keyExchange != null) "26.4" else "26.3",
      )
      packetEventsBlocker?.let {
        logger.info("Minecraft 26.4 players join without offline encryption: {}", it)
      }
      (keyExchangeLookup as? KeyExchangeLookup.Missing)?.let {
        logger.info(
          "Minecraft 26.4 players join without offline encryption: this Velocity build does not " +
            "have the 26.4 key exchange NavAuth needs ({}: {})",
          it.member,
          it.cause.toString(),
        )
      }
      if (proxyServer.pluginManager.isLoaded(VIAVERSION_PLUGIN_ID)) {
        logger.info(
          "ViaVersion found: players whose version it translates join without offline encryption"
        )
      }
      return OfflineEncryptionRuntime(
        true,
        internals,
        keys,
        ViaVersionProbe(),
        random,
        keyExchange = keyExchange,
      )
    }
  }
}
