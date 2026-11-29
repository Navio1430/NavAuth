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

package unit.credentials

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import pl.spcode.navauth.common.application.credentials.UsedTotpSteps
import pl.spcode.navauth.common.domain.user.UserUuid
import pl.spcode.navauth.common.infra.crypto.TOTP2FA
import unit.auth.FakeTicker

class UsedTotpStepsTests :
  FunSpec({
    val account = UserUuid(UUID.randomUUID())

    test("an entry is kept for 3 steps of 30 s: the window around the step has passed by then") {
      UsedTotpSteps.RETENTION shouldBe
        Duration.ofSeconds(TOTP2FA.TIME_STEP_SECONDS * (2 * TOTP2FA.DEFAULT_WINDOW + 1))
      UsedTotpSteps.RETENTION shouldBe Duration.ofSeconds(90)
    }

    test("a used step is refused until the entry expires, then the entry is gone") {
      val ticker = FakeTicker()
      val steps = UsedTotpSteps(ticker)

      steps.use(account, 100) shouldBe true
      steps.use(account, 100) shouldBe false
      steps.use(account, 99) shouldBe false

      ticker.advance(UsedTotpSteps.RETENTION.minusMillis(1))
      steps.lastStep(account) shouldBe 100

      ticker.advance(Duration.ofMillis(1))
      steps.lastStep(account).shouldBeNull()
    }

    test("a later step is accepted and starts the retention again") {
      val ticker = FakeTicker()
      val steps = UsedTotpSteps(ticker)

      steps.use(account, 100) shouldBe true
      ticker.advance(Duration.ofSeconds(60))
      steps.use(account, 101) shouldBe true

      ticker.advance(Duration.ofSeconds(60))
      steps.lastStep(account) shouldBe 101
    }
  })
