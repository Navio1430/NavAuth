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

package unit.offlineencryption.fake

import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOutboundHandlerAdapter

// Shaped like the version translation plugin's classes on the proxy (same member names and
// types). It adds its codec handlers to the pipeline at the handshake; its own list of connections
// gets a connection only at Login Success, after NavAuth asked, so the fakes have no such list.

class FakeProtocolVersion(private val version: Int) {
  fun getVersion(): Int = version
}

/** Current API: versions are objects (`null` before the handshake set them). */
class FakeProtocolInfo(private val client: Int?, private val server: Int?) {
  fun protocolVersion(): FakeProtocolVersion? = client?.let(::FakeProtocolVersion)

  fun serverProtocolVersion(): FakeProtocolVersion? = server?.let(::FakeProtocolVersion)
}

/** Older API: versions are numbers. */
class FakeIntProtocolInfo(private val client: Int, private val server: Int) {
  fun getProtocolVersion(): Int = client

  fun getServerProtocolVersion(): Int = server
}

class FakeUserConnection(private val info: Any?) {
  fun getProtocolInfo(): Any? = info
}

/** The API interface of the codec handlers: `connection()`. */
interface FakeTranslatorChannelHandler {
  fun connection(): FakeUserConnection
}

/** Current decoder: `connection()` of the handler interface. */
class FakeTranslatorDecoder(private val connection: FakeUserConnection) :
  ChannelInboundHandlerAdapter(), FakeTranslatorChannelHandler {
  override fun connection(): FakeUserConnection = connection
}

/** Current encoder. */
class FakeTranslatorEncoder(private val connection: FakeUserConnection) :
  ChannelOutboundHandlerAdapter(), FakeTranslatorChannelHandler {
  override fun connection(): FakeUserConnection = connection
}

/** Older decoder: the connection only in a private field. */
class FakeOldTranslatorDecoder(@Suppress("unused") private val info: FakeUserConnection) :
  ChannelInboundHandlerAdapter()

/** A handler of the plugin that does not show its connection at all. */
class FakeUnreadableTranslatorDecoder : ChannelInboundHandlerAdapter()

/** Another plugin's handler that has nothing to do with version translation. */
class FakeOtherPluginHandler : ChannelInboundHandlerAdapter()
