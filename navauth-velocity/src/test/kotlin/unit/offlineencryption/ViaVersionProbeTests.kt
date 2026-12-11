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
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.embedded.EmbeddedChannel
import pl.spcode.navauth.velocity.infra.offlineencryption.ClientVersion
import pl.spcode.navauth.velocity.infra.offlineencryption.ViaVersionProbe
import unit.offlineencryption.fake.FakeIntProtocolInfo
import unit.offlineencryption.fake.FakeOldTranslatorDecoder
import unit.offlineencryption.fake.FakeOtherPluginHandler
import unit.offlineencryption.fake.FakeProtocolInfo
import unit.offlineencryption.fake.FakeTranslatorChannelHandler
import unit.offlineencryption.fake.FakeTranslatorDecoder
import unit.offlineencryption.fake.FakeTranslatorEncoder
import unit.offlineencryption.fake.FakeUnreadableTranslatorDecoder
import unit.offlineencryption.fake.FakeUserConnection

/**
 * With ViaVersion on the proxy, Velocity sees the version ViaVersion shows it, not the client's.
 * The client's version is read from ViaVersion's codec handlers in the connection's own pipeline,
 * which exist from the handshake on (its connection list fills only at Login Success).
 */
class ViaVersionProbeTests :
  FunSpec({
    val probe = ViaVersionProbe()

    /** A login connection as Velocity builds it, with ViaVersion's codecs where it puts them. */
    fun channel(decoder: ChannelHandler?, encoder: ChannelHandler? = null): EmbeddedChannel {
      val channel = EmbeddedChannel()
      val pipeline = channel.pipeline()
      pipeline.addLast("frame-decoder", ChannelInboundHandlerAdapter())
      pipeline.addLast("frame-encoder", ChannelOutboundHandlerAdapter())
      pipeline.addLast("minecraft-decoder", ChannelInboundHandlerAdapter())
      pipeline.addLast("minecraft-encoder", ChannelOutboundHandlerAdapter())
      pipeline.addLast("handler", ChannelInboundHandlerAdapter())
      if (encoder != null) pipeline.addBefore("minecraft-encoder", "via-encoder", encoder)
      if (decoder != null) pipeline.addBefore("minecraft-decoder", "via-decoder", decoder)
      return channel
    }

    fun translator(client: Int?, server: Int?) =
      FakeTranslatorDecoder(FakeUserConnection(FakeProtocolInfo(client, server)))

    test("no ViaVersion in the pipeline: the client speaks Velocity's version") {
      val channel = channel(decoder = null)
      channel.pipeline().addFirst("another-plugin", FakeOtherPluginHandler())

      probe.clientVersion(channel, 774) shouldBe ClientVersion.Native(774)
    }

    test("a connection ViaVersion does not translate is the client's own version") {
      val connection = FakeUserConnection(FakeProtocolInfo(774, 774))
      val channel = channel(FakeTranslatorDecoder(connection), FakeTranslatorEncoder(connection))

      probe.clientVersion(channel, 774) shouldBe ClientVersion.Native(774)
    }

    test("a newer client shown to Velocity as Velocity's newest version is translated") {
      probe.clientVersion(channel(translator(778, 777)), 777) shouldBe
        ClientVersion.Translated(778, 777)
    }

    test("an older client shown as a supported version is translated") {
      probe.clientVersion(channel(translator(340, 393)), 393) shouldBe
        ClientVersion.Translated(340, 393)
    }

    test("a version ViaVersion reports other than Velocity's is unknown") {
      probe
        .clientVersion(channel(translator(774, 774)), 773)
        .shouldBeInstanceOf<ClientVersion.Unknown>()
    }

    test("versions not set yet are unknown") {
      probe
        .clientVersion(channel(translator(774, null)), 774)
        .shouldBeInstanceOf<ClientVersion.Unknown>()
      probe
        .clientVersion(channel(FakeTranslatorDecoder(FakeUserConnection(null))), 774)
        .shouldBeInstanceOf<ClientVersion.Unknown>()
    }

    test("older releases: numbers instead of version objects, the connection in a private field") {
      val old = FakeOldTranslatorDecoder(FakeUserConnection(FakeIntProtocolInfo(769, 769)))

      probe.clientVersion(channel(old), 769) shouldBe ClientVersion.Native(769)
      probe.clientVersion(
        channel(FakeOldTranslatorDecoder(FakeUserConnection(FakeIntProtocolInfo(770, 769)))),
        769,
      ) shouldBe ClientVersion.Translated(770, 769)
    }

    test("a ViaVersion handler NavAuth cannot read is unknown, never native") {
      probe
        .clientVersion(channel(FakeUnreadableTranslatorDecoder()), 774)
        .shouldBeInstanceOf<ClientVersion.Unknown>()
        .reason shouldContain "cannot be read"
    }

    test("the encoder alone is enough") {
      val channel =
        channel(
          decoder = null,
          encoder = FakeTranslatorEncoder(FakeUserConnection(FakeProtocolInfo(778, 777))),
        )

      probe.clientVersion(channel, 777) shouldBe ClientVersion.Translated(778, 777)
    }

    test("ViaVersion's handlers under other names are found by their classes") {
      val renamed =
        ViaVersionProbe(
          handlerNames = emptySet(),
          packagePrefixes = listOf(FakeTranslatorChannelHandler::class.java.name),
        )
      val channel = channel(decoder = null)
      channel.pipeline().addBefore("minecraft-decoder", "translator", translator(778, 777))

      renamed.clientVersion(channel, 777) shouldBe ClientVersion.Translated(778, 777)
      // ViaVersion's own package by default
      ViaVersionProbe.PACKAGE_PREFIXES shouldBe listOf("com.viaversion.")
      ViaVersionProbe.HANDLER_NAMES shouldBe setOf("via-decoder", "via-encoder")
    }
  })
