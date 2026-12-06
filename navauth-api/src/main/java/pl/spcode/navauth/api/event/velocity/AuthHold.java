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

package pl.spcode.navauth.api.event.velocity;

import net.kyori.adventure.text.Component;

/**
 * A hold on a player's NavAuth session, taken with {@link PreAuthSessionEvent#holdUntil(String,
 * java.util.concurrent.CompletionStage)} (ends with the plugin's check) or {@link
 * PreAuthSessionEvent#hold(String)} (released or denied by hand).
 *
 * <p>While at least one hold of a player is active, the player waits on a limbo server and is not
 * logged in. A cracked player gets no login or register prompts and no time limit, and {@code
 * /login}, {@code /2fa} and {@code /register} are refused. A premium player, already verified by
 * Mojang, is not marked as logged in yet. When the last hold is released, NavAuth continues: a
 * cracked player gets the normal login or registration with its full time limit; a premium player
 * is marked as logged in ({@code UserAuthenticatedEvent}) and sent on to the initial server. A hold
 * that is neither released nor denied within the time the server's admin configured ({@code
 * maxPreAuthHold}) disconnects the player.
 *
 * <p>All methods are thread-safe and may be called from any thread. Calls on a hold that is no
 * longer active do nothing.
 */
public interface AuthHold {

  /**
   * @return the reason given when the hold was taken, shown in NavAuth's logs
   */
  String getReason();

  /**
   * @return {@code true} until this hold is released or denied, or the player's session ends
   */
  boolean isActive();

  /**
   * Releases this hold. NavAuth starts its login, register or auto-login once every hold of the
   * player is released and the player is connected to the limbo server.
   */
  void release();

  /**
   * Ends the player's session: the player is disconnected with the given reason and every other
   * hold of the player ends too.
   *
   * @param reason the disconnect reason shown to the player
   */
  void deny(Component reason);
}
