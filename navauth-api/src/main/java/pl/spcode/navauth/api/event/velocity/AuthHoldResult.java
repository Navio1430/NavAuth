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
import java.util.Optional;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

/**
 * How a check started with {@link PreAuthSessionEvent#holdUntil(String,
 * java.util.concurrent.CompletionStage)} ended: {@link #release()} lets NavAuth continue, {@link
 * #deny(Component)} disconnects the player.
 */
public final class AuthHoldResult {

  private static final AuthHoldResult RELEASE = new AuthHoldResult(null);

  private final @Nullable Component denyReason;

  private AuthHoldResult(@Nullable Component denyReason) {
    this.denyReason = denyReason;
  }

  /**
   * @return the result that releases the hold
   */
  public static AuthHoldResult release() {
    return RELEASE;
  }

  /**
   * @param reason the disconnect reason shown to the player
   * @return the result that denies the player
   */
  public static AuthHoldResult deny(Component reason) {
    return new AuthHoldResult(Preconditions.checkNotNull(reason, "reason"));
  }

  /**
   * @return the disconnect reason of a deny, empty for a release
   */
  public Optional<Component> getDenyReason() {
    return Optional.ofNullable(denyReason);
  }

  @Override
  public String toString() {
    return denyReason == null ? "AuthHoldResult{release}" : "AuthHoldResult{deny}";
  }
}
