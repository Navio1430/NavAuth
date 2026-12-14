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

package pl.spcode.navauth.velocity.multification

import com.eternalcode.multification.notice.Notice
import com.eternalcode.multification.notice.resolver.text.TextContent

object BlankNotices {

  /**
   * Whether [notice] shows nothing: no parts, or only text parts (chat, action bar, title, boss
   * bar) whose lines are all blank. An admin's `''`, `[]` or `{}` in `messages.yml` is such a
   * notice; multification would send `''` as an empty chat line. A sound is not blank.
   */
  fun isBlank(notice: Notice): Boolean =
    notice.parts().all { part ->
      val content = part.content()
      content is TextContent && content.contents().all { it.isBlank() }
    }
}
