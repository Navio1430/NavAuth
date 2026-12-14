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

package pl.spcode.navauth.loader;

import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

/**
 * Registered when the libraries could not be loaded: NavAuth is not running, so nobody may join.
 * Runs after every other plugin (lowest priority) and only denies; a player who still gets through
 * is disconnected right after joining.
 */
public final class LoginRefusal {

  static final Component MESSAGE =
      Component.text(
          "NavAuth could not start, so logins are refused. An administrator must check the proxy"
              + " log.",
          NamedTextColor.RED);

  @Subscribe(priority = Short.MIN_VALUE)
  public void onPreLogin(PreLoginEvent event) {
    event.setResult(PreLoginEvent.PreLoginComponentResult.denied(MESSAGE));
  }

  @Subscribe(priority = Short.MIN_VALUE)
  public void onLogin(LoginEvent event) {
    event.setResult(ResultedEvent.ComponentResult.denied(MESSAGE));
  }

  @Subscribe(priority = Short.MIN_VALUE)
  public void onPostLogin(PostLoginEvent event) {
    event.getPlayer().disconnect(MESSAGE);
  }
}
