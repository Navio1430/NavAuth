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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.time.Duration
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * What offline encryption runs with, set up once at startup. [internals] and [keyPair] are `null`
 * when the feature is off or Velocity lacks something it needs; then no connection is asked.
 */
class OfflineEncryptionRuntime(
  /** `enabled` of `offline-encryption.yml` (join notices are sent only then). */
  val enabled: Boolean,
  val internals: VelocityLoginInternals?,
  val keyPair: KeyPair?,
  val clientVersionProbe: ClientVersionProbe,
  val random: SecureRandom = SecureRandom(),
  val timeout: Duration = OfflineEncryptionExchange.TIMEOUT,
) {

  companion object {
    private val logger: Logger = LoggerFactory.getLogger(OfflineEncryptionRuntime::class.java)

    /**
     * RSA key size of NavAuth's Encryption Request, as Velocity's and the vanilla server's:
     * Velocity reads at most 128 bytes per encrypted field of the client's answer.
     */
    const val RSA_KEY_BITS = 1024

    val DISABLED = OfflineEncryptionRuntime(false, null, null, ClientVersionProbe.NO_TRANSLATION)

    /**
     * Finds Velocity's internals (and ViaVersion's API when it is installed) and creates NavAuth's
     * RSA key pair. Never throws: whatever is missing turns the exchange off with a warning, and
     * players join unencrypted.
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
      val keyPair =
        try {
          KeyPairGenerator.getInstance("RSA")
            .apply { initialize(RSA_KEY_BITS, random) }
            .generateKeyPair()
        } catch (e: Exception) {
          logger.warn("Offline encryption could not create its key; players join unencrypted", e)
          return OfflineEncryptionRuntime(true, null, null, ClientVersionProbe.NO_TRANSLATION)
        }
      val probe = clientVersionProbe(proxyServer)
      logger.info(
        "Offline encryption enabled: cracked players on Minecraft {} to {} get an encrypted connection",
        "1.20.5",
        "26.3",
      )
      return OfflineEncryptionRuntime(true, internals, keyPair, probe, random)
    }

    private fun clientVersionProbe(proxyServer: ProxyServer): ClientVersionProbe {
      val via =
        proxyServer.pluginManager.getPlugin(ViaVersionProbe.PLUGIN_ID).flatMap { it.instance }
      if (via.isEmpty) return ClientVersionProbe.NO_TRANSLATION
      return when (val lookup = ViaVersionProbe.find(via.get().javaClass.classLoader)) {
        is ViaVersionLookup.Found -> {
          logger.info(
            "ViaVersion found: players whose version it translates join without offline encryption"
          )
          lookup.probe
        }
        is ViaVersionLookup.Missing -> {
          logger.warn(
            "ViaVersion's API is not what NavAuth expects ({}: {}); with ViaVersion on the proxy " +
              "no cracked player gets offline encryption",
            lookup.member,
            lookup.cause.toString(),
          )
          ClientVersionProbe { _, _ -> ClientVersion.Unknown("ViaVersion's API not available") }
        }
      }
    }
  }
}
