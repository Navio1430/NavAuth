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

package unit.shared

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import net.kyori.adventure.text.minimessage.MiniMessage
import pl.spcode.navauth.common.component.TextComponent
import pl.spcode.navauth.common.extension.StringExtensions.Companion.applyPlaceholders

class PlaceholdersTests :
  FunSpec({
    test("every occurrence of a placeholder is replaced") {
      "%USERNAME% is %USERNAME%, not %EXPECTED%"
        .applyPlaceholders(mapOf("USERNAME" to "Steve", "EXPECTED" to "Alex")) shouldBe
        "Steve is Steve, not Alex"
    }

    test("a literal % stays as written") {
      "100% of %USERNAME%'s 50%".applyPlaceholders(mapOf("USERNAME" to "Steve")) shouldBe
        "100% of Steve's 50%"
      "100%".applyPlaceholders(emptyMap()) shouldBe "100%"
    }

    test("a placeholder without a value stays as written") {
      "%USERNAME% %UNKNOWN%".applyPlaceholders(mapOf("USERNAME" to "Steve")) shouldBe
        "Steve %UNKNOWN%"
    }

    test("a null value is inserted as an empty text") {
      "[%USERNAME%]".applyPlaceholders(mapOf("USERNAME" to null)) shouldBe "[]"
    }

    test("values are inserted literally and not expanded again") {
      "%A% %B%".applyPlaceholders(mapOf("A" to "\$1 \\ %B%", "B" to "b")) shouldBe "\$1 \\ %B% b"
    }

    test("a TextComponent with placeholders and a literal % renders") {
      val component =
        TextComponent("<red>%USERNAME% is 100% taken")
          .withPlaceholders()
          .placeholder("USERNAME", "Steve")
          .toComponent()

      component shouldBe MiniMessage.miniMessage().deserialize("<red>Steve is 100% taken")
    }
  })
