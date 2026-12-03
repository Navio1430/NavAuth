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

package pl.spcode.navauth.velocity.infra.packetevents

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListener
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.event.UserDisconnectEvent
import com.github.retrooper.packetevents.protocol.component.ComponentTypes
import com.github.retrooper.packetevents.protocol.item.ItemStack
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes
import com.github.retrooper.packetevents.protocol.nbt.NBTInt
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.player.ClientVersion
import com.github.retrooper.packetevents.protocol.player.DiggingAction
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.InteractionHand
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChangeGameState
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHeldItemChange
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerJoinGame
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRespawn
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems
import com.google.common.collect.MapMaker
import com.google.inject.Inject
import com.google.inject.Singleton
import com.velocitypowered.api.proxy.Player
import java.util.concurrent.ConcurrentMap
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import pl.spcode.navauth.common.shared.qr.QrMapRenderer
import pl.spcode.navauth.velocity.application.totp.TwoFactorQrMapSender
import pl.spcode.navauth.velocity.multification.VelocityMultification

/**
 * The QR map lives only on the client: NavAuth puts it into the selected hotbar slot, and the
 * backend keeps its own item there. To give that item back, every player's held slot, hotbar and
 * off-hand items (as the backend sends them) and game mode are followed. While the map is shown,
 * backend updates of its slot are remembered instead of sent; anything that moves the map out of
 * the hand ends it and puts the remembered item back.
 */
@Singleton
class PacketEventsTwoFactorQrMapSender
@Inject
constructor(private val multification: VelocityMultification) :
  TwoFactorQrMapSender, PacketListener {

  companion object {
    /**
     * The same id for every player: map pictures are stored by each client on its own, and the map
     * data packet goes only to the player who runs the setup. Far above the ids a server hands out,
     * so it never shows a real map's picture.
     */
    const val MAP_ID = 0x7EA0_0001

    /** Before 1.13 the map id was the item damage, a short. */
    const val LEGACY_MAP_ID = Short.MAX_VALUE.toInt()

    /** Player inventory container (window 0): hotbar slots 36-44, off-hand 45. */
    private const val HOTBAR_FIRST = 36
    private const val OFFHAND = 45
    private const val INVENTORY_SLOTS = 46
  }

  private val logger: Logger = LoggerFactory.getLogger(PacketEventsTwoFactorQrMapSender::class.java)

  private class Shown(val slot: Int, val spectatorTrick: Boolean)

  private class Tracked {
    var heldHotbar = 0
    var stateId = 0
    var gameMode: GameMode? = null
    val items = arrayOfNulls<ItemStack>(INVENTORY_SLOTS)
    var shown: Shown? = null
  }

  /**
   * Per connection. Removed when the connection closes ([onUserDisconnect]); the keys are weak as
   * well, so a packet handled after the disconnect cannot keep a closed connection's state alive.
   */
  private val players: ConcurrentMap<User, Tracked> = MapMaker().weakKeys().makeMap()

  override val available: Boolean = true

  private fun tracked(user: User) = players.computeIfAbsent(user) { Tracked() }

  /** Silently: NavAuth's own packets do not pass this listener. */
  private fun send(user: User, packet: PacketWrapper<*>) = user.sendPacketSilently(packet)

  private fun isLegacy(user: User) = user.clientVersion.isOlderThan(ClientVersion.V_1_13)

  override fun show(player: Player, qrData: String) {
    val user = PacketEvents.getAPI().playerManager.getUser(player) ?: return
    val rendered = QrMapRenderer.render(qrData)
    logger.debug(
      "QR map for {}: error correction {}, {} squares, {} px each",
      player.username,
      rendered.errorCorrection,
      rendered.modules,
      rendered.pixelsPerModule,
    )
    val mapId = if (isLegacy(user)) LEGACY_MAP_ID else MAP_ID
    val size = QrMapRenderer.MAP_SIZE

    val tracked = tracked(user)
    synchronized(tracked) {
      // a map shown before in another slot gives its slot back first
      tracked.shown?.let {
        if (it.slot != HOTBAR_FIRST + tracked.heldHotbar) restore(user, tracked)
      }
      val slot = HOTBAR_FIRST + tracked.heldHotbar
      val spectator = tracked.shown?.spectatorTrick ?: (tracked.gameMode == GameMode.SPECTATOR)
      tracked.shown = Shown(slot, spectator)

      send(
        user,
        WrapperPlayServerMapData(
          mapId,
          0.toByte(),
          false,
          true,
          emptyList(),
          size,
          size,
          0,
          0,
          rendered.pixels,
        ),
      )
      send(user, WrapperPlayServerSetSlot(0, tracked.stateId, slot, mapItem(user, mapId)))
      if (spectator) {
        // spectators have no hand: adventure mode (on this client only) shows it, hovering
        send(
          user,
          WrapperPlayServerChangeGameState(
            WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE,
            GameMode.ADVENTURE.id.toFloat(),
          ),
        )
        send(user, WrapperPlayServerPlayerAbilities(true, true, true, false, 0.05f, 0.1f))
      }
    }
  }

  override fun hide(player: Player) {
    val user = PacketEvents.getAPI().playerManager.getUser(player) ?: return
    val tracked = players[user] ?: return
    synchronized(tracked) { restore(user, tracked) }
  }

  private fun mapItem(user: User, mapId: Int): ItemStack {
    val builder = ItemStack.builder().type(ItemTypes.FILLED_MAP).amount(1)
    return when {
      isLegacy(user) -> builder.legacyData(mapId).build()
      user.clientVersion.isOlderThan(ClientVersion.V_1_20_5) ->
        builder.nbt("map", NBTInt(mapId)).build()
      else -> builder.component(ComponentTypes.MAP_ID, mapId).build()
    }
  }

  private fun isOurMap(item: ItemStack?): Boolean {
    if (item == null || item.type != ItemTypes.FILLED_MAP) return false
    val id = item.getComponent(ComponentTypes.MAP_ID).orElse(null)
    return id == MAP_ID || id == LEGACY_MAP_ID || item.legacyData == LEGACY_MAP_ID
  }

  /** Ends the map: the backend's item back into its slot, the game mode back. Call synchronized. */
  private fun restore(user: User, tracked: Tracked) {
    val shown = tracked.shown ?: return
    tracked.shown = null
    send(
      user,
      WrapperPlayServerSetSlot(
        0,
        tracked.stateId,
        shown.slot,
        tracked.items[shown.slot] ?: ItemStack.EMPTY,
      ),
    )
    if (shown.spectatorTrick) {
      send(
        user,
        WrapperPlayServerChangeGameState(
          WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE,
          GameMode.SPECTATOR.id.toFloat(),
        ),
      )
    }
  }

  /** The map left the hand because of the player: their item back, and a hint in chat. */
  private fun removedByPlayer(event: PacketReceiveEvent, user: User, tracked: Tracked) {
    restore(user, tracked)
    // the offhand slot may show the map after a swap the backend never saw
    send(
      user,
      WrapperPlayServerSetSlot(
        0,
        tracked.stateId,
        OFFHAND,
        tracked.items[OFFHAND] ?: ItemStack.EMPTY,
      ),
    )
    (event.getPlayer<Player>() as Player?)?.let { player ->
      multification.send(player) { it.multification.twoFactorQrMapRemoved }
    }
  }

  override fun onUserDisconnect(event: UserDisconnectEvent) {
    players.remove(event.user)
  }

  override fun onPacketSend(event: PacketSendEvent) {
    val user = event.user ?: return
    val type = event.packetType
    when (type) {
      PacketType.Play.Server.JOIN_GAME -> {
        // a new backend (or the first one): everything it sends from now on is fresh
        val tracked = Tracked()
        tracked.gameMode = WrapperPlayServerJoinGame(event).gameMode
        players[user] = tracked
      }
      PacketType.Play.Server.RESPAWN -> {
        val tracked = tracked(user)
        synchronized(tracked) {
          tracked.gameMode = WrapperPlayServerRespawn(event).gameMode
          tracked.shown?.let {
            // the respawn resets the game mode on the client; give the item back after it
            tracked.shown = Shown(it.slot, false)
            event.tasksAfterSend.add { synchronized(tracked) { restore(user, tracked) } }
          }
        }
      }
      PacketType.Play.Server.CHANGE_GAME_STATE -> {
        val packet = WrapperPlayServerChangeGameState(event)
        if (packet.reason != WrapperPlayServerChangeGameState.Reason.CHANGE_GAME_MODE) return
        val tracked = tracked(user)
        synchronized(tracked) {
          tracked.gameMode = GameMode.getById(packet.value.toInt())
          tracked.shown?.let {
            tracked.shown = Shown(it.slot, false)
            event.tasksAfterSend.add { synchronized(tracked) { restore(user, tracked) } }
          }
        }
      }
      PacketType.Play.Server.HELD_ITEM_CHANGE -> {
        val tracked = tracked(user)
        synchronized(tracked) {
          tracked.heldHotbar = WrapperPlayServerHeldItemChange(event).slot
          // the backend moved the hand: the map no longer is in it
          tracked.shown?.let {
            if (it.slot != HOTBAR_FIRST + tracked.heldHotbar) restore(user, tracked)
          }
        }
      }
      PacketType.Play.Server.WINDOW_ITEMS -> {
        val packet = WrapperPlayServerWindowItems(event)
        if (packet.windowId != 0) return
        val tracked = tracked(user)
        synchronized(tracked) {
          tracked.stateId = packet.stateId
          val items = packet.items
          for (slot in HOTBAR_FIRST until minOf(INVENTORY_SLOTS, items.size)) {
            tracked.items[slot] = items[slot]
          }
          val shown = tracked.shown ?: return
          if (shown.slot < items.size) {
            val replaced = items.toMutableList()
            replaced[shown.slot] = mapItem(user, if (isLegacy(user)) LEGACY_MAP_ID else MAP_ID)
            packet.items = replaced
            event.markForReEncode(true)
          }
        }
      }
      PacketType.Play.Server.SET_SLOT -> {
        val packet = WrapperPlayServerSetSlot(event)
        if (packet.windowId != 0) return
        cacheSlot(event, user, packet.slot, packet.item, packet.stateId)
      }
      PacketType.Play.Server.SET_PLAYER_INVENTORY -> {
        val packet = WrapperPlayServerSetPlayerInventory(event)
        val slot =
          when (packet.slot) {
            in 0..8 -> HOTBAR_FIRST + packet.slot
            40 -> OFFHAND
            else -> return
          }
        cacheSlot(event, user, slot, packet.stack, null)
      }
      else -> {}
    }
  }

  private fun cacheSlot(
    event: PacketSendEvent,
    user: User,
    slot: Int,
    item: ItemStack,
    stateId: Int?,
  ) {
    if (slot !in HOTBAR_FIRST until INVENTORY_SLOTS) return
    val tracked = tracked(user)
    synchronized(tracked) {
      stateId?.let { tracked.stateId = it }
      tracked.items[slot] = item
      // the map keeps its slot; the item is remembered for later
      if (tracked.shown?.slot == slot) event.isCancelled = true
    }
  }

  override fun onPacketReceive(event: PacketReceiveEvent) {
    val user = event.user ?: return
    val type = event.packetType
    if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
      val tracked = tracked(user)
      synchronized(tracked) {
        tracked.heldHotbar = WrapperPlayClientHeldItemChange(event).slot
        tracked.shown?.let {
          if (it.slot != HOTBAR_FIRST + tracked.heldHotbar) removedByPlayer(event, user, tracked)
        }
      }
      return
    }

    val tracked = players[user] ?: return
    synchronized(tracked) {
      if (tracked.shown == null) return
      when (type) {
        PacketType.Play.Client.PLAYER_DIGGING -> {
          when (WrapperPlayClientPlayerDigging(event).action) {
            // the backend would drop or swap the item it knows, which the player cannot see
            DiggingAction.DROP_ITEM,
            DiggingAction.DROP_ITEM_STACK,
            DiggingAction.SWAP_ITEM_WITH_OFFHAND -> {
              event.isCancelled = true
              removedByPlayer(event, user, tracked)
            }
            else -> {}
          }
        }
        PacketType.Play.Client.USE_ITEM -> {
          // right-clicking the map must not use (eat, throw, place) the hidden item
          if (WrapperPlayClientUseItem(event).hand == InteractionHand.MAIN_HAND) {
            event.isCancelled = true
          }
        }
        PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT -> {
          if (WrapperPlayClientPlayerBlockPlacement(event).hand == InteractionHand.MAIN_HAND) {
            event.isCancelled = true
            // the client may have shown a placed block: the backend's view comes back with it
            send(
              user,
              WrapperPlayServerSetSlot(
                0,
                tracked.stateId,
                tracked.shown!!.slot,
                mapItem(user, if (isLegacy(user)) LEGACY_MAP_ID else MAP_ID),
              ),
            )
          }
        }
        PacketType.Play.Client.CLICK_WINDOW -> {
          // the inventory can move the map anywhere: the backend's items take over again
          removedByPlayer(event, user, tracked)
        }
        PacketType.Play.Client.CREATIVE_INVENTORY_ACTION -> {
          val packet = WrapperPlayClientCreativeInventoryAction(event)
          // a creative client would hand the map to the backend as a real item
          if (isOurMap(packet.itemStack)) event.isCancelled = true
          removedByPlayer(event, user, tracked)
        }
        else -> {}
      }
    }
  }
}
