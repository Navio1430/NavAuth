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

package unit.offlineencryption

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import pl.spcode.navauth.common.domain.auth.handshake.EncryptionType
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionPolicy
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionPolicy.Decision
import pl.spcode.navauth.velocity.application.offlineencryption.OfflineEncryptionPolicy.Exchange
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion

/** Only cracked connections whose real client can answer are asked; in doubt, nobody is. */
class OfflineEncryptionPolicyTests :
  FunSpec({
    fun decide(
      onlineMode: Boolean = false,
      handshake: EncryptionType? = EncryptionType.NONE,
      protocol: Int = 769,
      client: ClientVersion = ClientVersion.Native(protocol),
      keyExchange: Boolean = true,
    ) = OfflineEncryptionPolicy.decide(onlineMode, handshake, protocol, client, keyExchange)

    test("a cracked connection of a 1.20.5 to 26.3 client is asked with RSA") {
      listOf(766, 767, 769, 774, 777).forEach {
        decide(protocol = it) shouldBe Decision.Ask(Exchange.RSA)
        decide(protocol = it, keyExchange = false) shouldBe Decision.Ask(Exchange.RSA)
      }
    }

    test("a cracked connection of a 26.4 client is asked with the key exchange") {
      decide(protocol = 778) shouldBe Decision.Ask(Exchange.KEY_EXCHANGE)
    }

    test("26.4 is not asked when Velocity has no 26.4 key exchange") {
      decide(protocol = 778, keyExchange = false) shouldBe
        Decision.Skip("this Velocity build has no 26.4 key exchange")
    }

    test("clients older than 1.20.5 are never asked: they would go to Mojang and fail") {
      listOf(5, 47, 340, 763, 764, 765).forEach {
        decide(protocol = it).shouldBeInstanceOf<Decision.Skip>()
      }
    }

    test("protocols newer than 26.4 and snapshots are not asked until NavAuth supports them") {
      listOf(779, 1000, 0x40000000 or 280, 0x40000000 or 350).forEach {
        decide(protocol = it).shouldBeInstanceOf<Decision.Skip>()
      }
    }

    test("an online-mode connection is never asked again: a second request breaks it") {
      decide(onlineMode = true) shouldBe Decision.Skip("online mode (encrypted by Velocity)")
      decide(onlineMode = true, handshake = EncryptionType.ENFORCE_PREMIUM)
        .shouldBeInstanceOf<Decision.Skip>()
    }

    test("a premium handshake reached offline is not asked (LoginEvent denies it)") {
      decide(handshake = EncryptionType.ENFORCE_PREMIUM) shouldBe Decision.Skip("premium handshake")
    }

    test("a connection without a handshake session is not asked (LoginEvent denies it)") {
      decide(handshake = null) shouldBe Decision.Skip("no handshake session")
    }

    test("a client whose version another plugin translates is not asked") {
      decide(protocol = 777, client = ClientVersion.Translated(778, 777))
        .shouldBeInstanceOf<Decision.Skip>()
      decide(protocol = 769, client = ClientVersion.Translated(769, 767))
        .shouldBeInstanceOf<Decision.Skip>()
    }

    test("a client of an unknown real version is not asked") {
      decide(client = ClientVersion.Unknown("lookup failed")) shouldBe
        Decision.Skip("client version unknown: lookup failed")
      decide(protocol = 769, client = ClientVersion.Native(767)).shouldBeInstanceOf<Decision.Skip>()
    }
  })
