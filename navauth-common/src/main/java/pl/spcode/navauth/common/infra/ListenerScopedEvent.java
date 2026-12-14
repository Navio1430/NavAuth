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

package pl.spcode.navauth.common.infra;

/**
 * An event that wants to know which listener did what: {@link NavAuthEventBusInternal#post} calls
 * {@link #listenerStarted()} before each listener and {@link #listenerFailed()} when that listener
 * threw, on the posting thread.
 */
public interface ListenerScopedEvent {

  /** The next listener is about to run. */
  void listenerStarted();

  /** The listener that started last threw (already logged). */
  void listenerFailed();
}
