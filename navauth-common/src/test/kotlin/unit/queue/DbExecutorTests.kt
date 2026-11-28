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

package unit.queue

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import pl.spcode.navauth.common.module.ExecutorsModule

class DbExecutorTests :
  FunSpec({
    test("a third simultaneous task waits for one of the two threads instead of being rejected") {
      val executor = ExecutorsModule().provideDbExecutor()
      val running = AtomicInteger()
      val mostAtOnce = AtomicInteger()
      val release = CountDownLatch(1)
      val allDone = CountDownLatch(3)

      try {
        repeat(3) {
          executor.execute {
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            release.await(5, TimeUnit.SECONDS)
            running.decrementAndGet()
            allDone.countDown()
          }
        }
        Thread.sleep(200)
        running.get() shouldBe 2
        release.countDown()

        allDone.await(5, TimeUnit.SECONDS) shouldBe true
        mostAtOnce.get() shouldBe 2
      } finally {
        executor.shutdownNow()
      }
    }
  })
