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

import com.google.common.base.Preconditions;
import com.velocitypowered.api.proxy.Player;
import java.util.concurrent.CompletionStage;
import pl.spcode.navauth.api.domain.auth.AuthSessionType;
import pl.spcode.navauth.api.event.NavAuthEvent;

/**
 * Posted when a player joined the proxy (Velocity's {@code PostLoginEvent}), before NavAuth marks
 * the player as logged in. For a cracked player (and a premium one with 2FA) it comes before the
 * login or registration starts: before any time limit or prompt. For a premium player it comes
 * after Mojang verified the player, before NavAuth marks them as logged in.
 *
 * <p>A plugin that must check the player first, for example an antibot check on the limbo server,
 * calls {@link #holdUntil(String, CompletionStage)} from its listener with the check's result: the
 * hold ends when the check completes, also when it fails. ({@link #hold(String)} with a later
 * {@link AuthHold#release()} or {@link AuthHold#deny(net.kyori.adventure.text.Component)} does the
 * same by hand.) A held player, premium players included, is sent to a limbo server; NavAuth
 * continues when every hold is released (see {@link AuthHold}). Without a hold NavAuth continues at
 * once, as if this event did not exist.
 *
 * <p>The event is posted synchronously from NavAuth's own {@code PostLoginEvent} listener, on the
 * thread Velocity runs it on (named {@code "NavAuth - Task Executor #N"}). A hold can only be taken
 * while the listener runs; keep listeners fast and do the check itself elsewhere. A listener that
 * throws after taking holds has its holds denied: the player is disconnected with NavAuth's {@code
 * preAuthHoldFailedError}.
 */
public abstract class PreAuthSessionEvent implements NavAuthEvent {

  private final Player player;
  private final AuthSessionType sessionType;

  /**
   * @param player the player that joined
   * @param sessionType the session NavAuth starts when no hold is active
   */
  protected PreAuthSessionEvent(Player player, AuthSessionType sessionType) {
    this.player = Preconditions.checkNotNull(player, "player");
    this.sessionType = Preconditions.checkNotNull(sessionType, "sessionType");
  }

  /**
   * The joining player, with the UUID and name NavAuth gives this connection: the ones backend
   * servers see. An existing account's UUID and name (final); for a new premium player the Mojang
   * UUID (the new account's UUID); for a new cracked player the offline UUID the account gets when
   * the player registers, or a new random UUID when another (renamed) account already has that
   * offline UUID. A new player's UUID is final only once the account exists: a random one changes
   * on every join until the player registers. A connection NavAuth refuses is disconnected before
   * this event and never posted.
   *
   * <p>A cracked player has not proven the identity yet (the password comes after the holds): do
   * not treat the UUID as verified before {@code UserAuthenticatedEvent}. A premium player was
   * verified by Mojang.
   *
   * @return the player
   */
  public Player getPlayer() {
    return player;
  }

  /**
   * @return the session NavAuth continues with after the holds: {@code LOGIN} (password and/or 2FA,
   *     also a premium account with 2FA), {@code REGISTER} or {@code PREMIUM} (verified by Mojang,
   *     logged in once released)
   */
  public AuthSessionType getSessionType() {
    return sessionType;
  }

  /**
   * Holds the player's NavAuth session until the returned hold is released. Several plugins may
   * hold the same player; NavAuth continues when all of them released their holds.
   *
   * @param reason a short description for NavAuth's logs, e.g. the plugin's name
   * @return the hold to release or deny later
   * @throws IllegalStateException when called after the event was posted (every listener returned)
   */
  public abstract AuthHold hold(String reason);

  /**
   * Holds the player's NavAuth session until {@code check} completes, and ends the hold whatever
   * happens to the check, so a failing check never leaves the player waiting:
   *
   * <ul>
   *   <li>{@link AuthHoldResult#release()}: the hold is released;
   *   <li>{@link AuthHoldResult#deny(net.kyori.adventure.text.Component)}: the player is
   *       disconnected with that reason;
   *   <li>an exception, a cancelled stage or a {@code null} result: the player is disconnected with
   *       NavAuth's {@code preAuthHoldFailedError} and the exception is logged.
   * </ul>
   *
   * <p>The returned hold can still be released or denied by hand; once it has ended, the check's
   * result is ignored. A check that never completes is still ended by {@code maxPreAuthHold}.
   *
   * @param reason a short description for NavAuth's logs, e.g. the plugin's name
   * @param check the check's result; it may complete on any thread, also before this call returns
   * @return the hold, already tied to {@code check}
   * @throws IllegalStateException when called after the event was posted (every listener returned)
   */
  public abstract AuthHold holdUntil(String reason, CompletionStage<AuthHoldResult> check);

  @Override
  public String toString() {
    return "PreAuthSessionEvent{player=" + player + ", sessionType=" + sessionType + '}';
  }
}
