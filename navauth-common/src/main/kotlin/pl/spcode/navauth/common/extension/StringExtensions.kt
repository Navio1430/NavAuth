/*
 * NavAuth
 * Copyright © 2025 Oliwier Fijas (Navio1430)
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

package pl.spcode.navauth.common.extension

import java.util.regex.Matcher
import java.util.regex.Pattern

class StringExtensions {

  companion object {
    private val placeholderPattern: Pattern = Pattern.compile("%(\\w+)%")

    /**
     * Replaces every `%KEY%` whose `KEY` is in [parameters] with its value, inserted as plain text
     * (`null` as an empty text). Other text stays as written: a literal `%` and a `%KEY%` that
     * [parameters] does not contain. Values are not scanned for placeholders again.
     *
     * @param parameters placeholder keys without the `%` signs, e.g. `USERNAME`
     */
    fun String.applyPlaceholders(parameters: Map<String, Any?>): String {
      return placeholderPattern.matcher(this).replaceAll { match ->
        val key = match.group(1)
        val replacement =
          if (parameters.containsKey(key)) parameters[key]?.toString().orEmpty() else match.group()
        Matcher.quoteReplacement(replacement)
      }
    }
  }
}
