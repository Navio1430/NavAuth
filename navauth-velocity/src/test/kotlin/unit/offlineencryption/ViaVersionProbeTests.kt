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
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.netty.channel.embedded.EmbeddedChannel
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersionProbe
import pl.spcode.navauth.velocity.infra.offlineencryption.ViaVersionLookup
import pl.spcode.navauth.velocity.infra.offlineencryption.ViaVersionProbe
import unit.offlineencryption.fake.FakeIntProtocolInfo
import unit.offlineencryption.fake.FakeIntUserConnection
import unit.offlineencryption.fake.FakeProtocolInfo
import unit.offlineencryption.fake.FakeUserConnection
import unit.offlineencryption.fake.FakeUserConnectionWithoutVersions
import unit.offlineencryption.fake.FakeVia
import unit.offlineencryption.fake.FakeViaConnectionManager
import unit.offlineencryption.fake.FakeViaManager

/**
 * With ViaVersion on the proxy, Velocity sees the version ViaVersion shows it, not the client's.
 * Only a connection ViaVersion does not translate counts as the client's own version.
 */
class ViaVersionProbeTests :
  FunSpec({
    val channel = EmbeddedChannel()
    val otherChannel = EmbeddedChannel()

    fun connections(vararg users: Any) {
      FakeVia.current =
        object : FakeViaManager {
          override fun getConnectionManager() =
            object : FakeViaConnectionManager {
              override fun getConnections(): Set<Any> = users.toSet()
            }
        }
    }

    fun probe(userConnection: Class<*> = FakeUserConnection::class.java): ClientVersionProbe =
      ViaVersionProbe.find(javaClass.classLoader, FakeVia::class.java.name, userConnection.name)
        .shouldBeInstanceOf<ViaVersionLookup.Found>()
        .probe

    afterTest { FakeVia.current = null }

    test("a connection ViaVersion does not translate is the client's own version") {
      connections(
        FakeUserConnection(otherChannel, FakeProtocolInfo(47, 774)),
        FakeUserConnection(channel, FakeProtocolInfo(774, 774)),
      )

      probe().clientVersion(channel, 774) shouldBe ClientVersion.Native(774)
    }

    test("a newer client shown to Velocity as Velocity's newest version is translated") {
      connections(FakeUserConnection(channel, FakeProtocolInfo(778, 777)))

      probe().clientVersion(channel, 777) shouldBe ClientVersion.Translated(778, 777)
    }

    test("an older client shown as a supported version is translated") {
      connections(FakeUserConnection(channel, FakeProtocolInfo(340, 393)))

      probe().clientVersion(channel, 393) shouldBe ClientVersion.Translated(340, 393)
    }

    test("a version ViaVersion reports other than Velocity's is unknown") {
      connections(FakeUserConnection(channel, FakeProtocolInfo(774, 774)))

      probe().clientVersion(channel, 773).shouldBeInstanceOf<ClientVersion.Unknown>()
    }

    test("a connection ViaVersion does not know, or without protocol info, is unknown") {
      connections(
        FakeUserConnection(otherChannel, FakeProtocolInfo(774, 774)),
        FakeUserConnection(null, null),
      )
      probe().clientVersion(channel, 774).shouldBeInstanceOf<ClientVersion.Unknown>()

      connections(FakeUserConnection(channel, null))
      probe().clientVersion(channel, 774).shouldBeInstanceOf<ClientVersion.Unknown>()
    }

    test("ViaVersion not running yet is unknown") {
      FakeVia.current = null

      probe().clientVersion(channel, 774).shouldBeInstanceOf<ClientVersion.Unknown>()
    }

    test("older API releases with numeric versions work too") {
      connections(FakeIntUserConnection(channel, FakeIntProtocolInfo(769, 769)))

      probe(FakeIntUserConnection::class.java).clientVersion(channel, 769) shouldBe
        ClientVersion.Native(769)
    }

    test("an API without what NavAuth reads is missing, never an exception") {
      ViaVersionProbe.find(javaClass.classLoader, "com.example.Gone")
        .shouldBeInstanceOf<ViaVersionLookup.Missing>()
        .member shouldBe "class com.example.Gone"
      ViaVersionProbe.find(
          javaClass.classLoader,
          FakeVia::class.java.name,
          FakeUserConnectionWithoutVersions::class.java.name,
        )
        .shouldBeInstanceOf<ViaVersionLookup.Missing>()
        .member shouldContain "ProtocolInfo"
    }
  })
