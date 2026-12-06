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

package unit.auth

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import pl.spcode.navauth.common.domain.auth.session.PreAuthHolds
import pl.spcode.navauth.common.domain.auth.session.PreAuthHolds.Outcome
import pl.spcode.navauth.common.domain.auth.session.PreAuthHolds.State

/** Other plugins' holds on a session before NavAuth starts it (TESTING.md section A). */
class PreAuthHoldsTests :
  FunSpec({
    lateinit var starts: AtomicInteger
    lateinit var denials: MutableList<String>
    lateinit var holds: PreAuthHolds<String>

    beforeTest {
      starts = AtomicInteger()
      denials = mutableListOf()
      holds = PreAuthHolds({ starts.incrementAndGet() }, { denials += it })
    }

    test("without holds the session is not held and no callback runs") {
      holds.closeCollecting() shouldBe Outcome.NOT_HELD

      holds.isHeld.shouldBeFalse()
      holds.markArrived()
      starts.get() shouldBe 0
      denials shouldBe emptyList()
    }

    test("a hold released during the event leaves the session unheld") {
      holds.hold("antibot").release()

      holds.closeCollecting() shouldBe Outcome.NOT_HELD
      starts.get() shouldBe 0
    }

    test("a held session is held while collecting and after it") {
      holds.hold("antibot")
      holds.isHeld.shouldBeTrue()

      holds.closeCollecting() shouldBe Outcome.HELD

      holds.isHeld.shouldBeTrue()
      holds.activeReasons shouldBe listOf("antibot")
    }

    test("released before the player arrives: starts on arrival, once") {
      val hold = holds.hold("antibot")
      holds.closeCollecting()

      hold.release()
      holds.isHeld.shouldBeFalse()
      starts.get() shouldBe 0

      holds.markArrived()
      holds.markArrived()
      starts.get() shouldBe 1
    }

    test("arrived before the release: starts on release, once") {
      val hold = holds.hold("antibot")
      holds.closeCollecting()
      holds.markArrived()
      starts.get() shouldBe 0

      hold.release()
      hold.release()
      starts.get() shouldBe 1
      hold.isActive.shouldBeFalse()
    }

    test("several holds: starts only after the last release, in any order") {
      val first = holds.hold("antibot")
      val second = holds.hold("captcha")
      holds.closeCollecting()
      holds.markArrived()

      second.release()
      starts.get() shouldBe 0
      holds.isHeld.shouldBeTrue()
      first.release()
      starts.get() shouldBe 1
    }

    test("two holds with the same reason are separate holds") {
      val first = holds.hold("antibot")
      holds.hold("antibot")
      holds.closeCollecting()
      holds.markArrived()

      first.release()
      first.release()

      starts.get() shouldBe 0
      holds.isHeld.shouldBeTrue()
    }

    test("deny disconnects once, ends every hold and never starts") {
      val first = holds.hold("antibot")
      val second = holds.hold("captcha")
      holds.closeCollecting()
      holds.markArrived()

      first.deny("bot")
      second.deny("other")
      second.release()

      denials shouldBe listOf("bot")
      starts.get() shouldBe 0
      second.isActive.shouldBeFalse()
      holds.currentState shouldBe State.DENIED
    }

    test("a deny during the event is reported when the event returns") {
      holds.hold("antibot").deny("bot")
      denials shouldBe emptyList()

      holds.closeCollecting() shouldBe Outcome.DENIED

      denials shouldBe listOf("bot")
    }

    test("a released hold can no longer deny") {
      val released = holds.hold("antibot")
      holds.hold("captcha")
      holds.closeCollecting()

      released.release()
      released.deny("late")

      denials shouldBe emptyList()
      holds.isHeld.shouldBeTrue()
    }

    test("a hold after the event is refused") {
      holds.closeCollecting()

      shouldThrow<IllegalStateException> { holds.hold("late") }
    }

    test("timeout denies a held session and ends every hold") {
      val hold = holds.hold("antibot")
      holds.closeCollecting()
      holds.markArrived()

      holds.denyAll("timeout")
      hold.release()

      denials shouldBe listOf("timeout")
      starts.get() shouldBe 0
      hold.isActive.shouldBeFalse()
    }

    test("timeout does nothing once the holds ended") {
      val hold = holds.hold("antibot")
      holds.closeCollecting()
      holds.markArrived()
      hold.release()

      holds.denyAll("timeout")

      starts.get() shouldBe 1
      denials shouldBe emptyList()
    }

    test("a closed session never starts or denies") {
      val hold = holds.hold("antibot")
      holds.closeCollecting()

      holds.close()
      hold.release()
      holds.markArrived()
      hold.deny("bot")

      starts.get() shouldBe 0
      denials shouldBe emptyList()
      holds.isHeld.shouldBeFalse()
    }

    test("a session closed during the event is reported as closed") {
      holds.hold("antibot")
      holds.close()

      holds.closeCollecting() shouldBe Outcome.CLOSED
    }

    test("concurrent release and arrival start the session exactly once") {
      val pool = Executors.newFixedThreadPool(2)
      try {
        repeat(500) {
          val count = AtomicInteger()
          val race = PreAuthHolds<String>({ count.incrementAndGet() }, {})
          val hold = race.hold("antibot")
          race.closeCollecting()
          val go = CountDownLatch(1)
          val done = CountDownLatch(2)
          pool.submit {
            go.await()
            hold.release()
            done.countDown()
          }
          pool.submit {
            go.await()
            race.markArrived()
            done.countDown()
          }
          go.countDown()
          done.await(5, TimeUnit.SECONDS).shouldBeTrue()
          count.get() shouldBe 1
        }
      } finally {
        pool.shutdownNow()
      }
    }
  })
