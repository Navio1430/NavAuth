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

import io.netty.channel.Channel

// Shaped like the version translation plugin's public API (same member names and types).

class FakeVia {
  companion object {
    @JvmField var current: FakeViaManager? = null

    @JvmStatic fun getManager(): FakeViaManager? = current
  }
}

interface FakeViaManager {
  fun getConnectionManager(): FakeViaConnectionManager
}

interface FakeViaConnectionManager {
  fun getConnections(): Set<Any>
}

class FakeProtocolVersion(private val version: Int) {
  fun getVersion(): Int = version
}

/** Current API: versions are objects. */
class FakeProtocolInfo(private val client: Int, private val server: Int) {
  fun protocolVersion(): FakeProtocolVersion = FakeProtocolVersion(client)

  fun serverProtocolVersion(): FakeProtocolVersion = FakeProtocolVersion(server)
}

class FakeUserConnection(private val channel: Channel?, private val info: FakeProtocolInfo?) {
  fun getChannel(): Channel? = channel

  fun getProtocolInfo(): FakeProtocolInfo? = info
}

/** Older API: versions are numbers. */
class FakeIntProtocolInfo(private val client: Int, private val server: Int) {
  fun getProtocolVersion(): Int = client

  fun getServerProtocolVersion(): Int = server
}

class FakeIntUserConnection(private val channel: Channel, private val info: FakeIntProtocolInfo) {
  fun getChannel(): Channel = channel

  fun getProtocolInfo(): FakeIntProtocolInfo = info
}

class FakeUserConnectionWithoutVersions(private val channel: Channel) {
  fun getChannel(): Channel = channel

  fun getProtocolInfo(): Any = Any()
}
