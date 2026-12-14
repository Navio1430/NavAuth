package unit.queue

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import pl.spcode.navauth.common.application.credentials.queue.EncryptionTaskAlreadyQueuedException
import pl.spcode.navauth.common.config.EncryptionQueueConfig
import pl.spcode.navauth.common.infra.crypto.queue.EncryptionQueueServiceImpl

class EncryptionQueueServiceTests :
  FunSpec({
    val config =
      EncryptionQueueConfig().apply {
        encryptionQueueMinThreads = 2
        encryptionQueueMaxThreads = 4
      }

    fun createService(): EncryptionQueueServiceImpl = EncryptionQueueServiceImpl(config)

    test("submitTask executes the operation") {
      val service = createService()
      val playerId = UUID.randomUUID()
      var executed = false
      val latch = CountDownLatch(1)

      service.submitTask(
        playerId = playerId,
        operation = {
          executed = true
          latch.countDown()
        },
        onCancelled = mockk(relaxed = true),
      )

      latch.await(5, TimeUnit.SECONDS) shouldBe true
      executed shouldBe true
    }

    test("submitTask throws EncryptionTaskAlreadyQueuedException for duplicate playerId") {
      val service = createService()
      val playerId = UUID.randomUUID()
      val blocker = CountDownLatch(1)

      service.submitTask(
        playerId = playerId,
        operation = { blocker.await() },
        onCancelled = mockk(relaxed = true),
      )

      shouldThrow<EncryptionTaskAlreadyQueuedException> {
        service.submitTask(playerId = playerId, operation = {}, onCancelled = mockk(relaxed = true))
      }

      blocker.countDown()
    }

    test("concurrent submitTask for one playerId accepts exactly one task") {
      val service = createService()
      repeat(50) {
        val playerId = UUID.randomUUID()
        val blocker = CountDownLatch(1)
        val start = CountDownLatch(1)
        val accepted = AtomicInteger()
        val refused = AtomicInteger()
        val threads =
          (1..2).map {
            Thread {
              start.await()
              try {
                service.submitTask(
                  playerId = playerId,
                  operation = { blocker.await(5, TimeUnit.SECONDS) },
                  onCancelled = {},
                )
                accepted.incrementAndGet()
              } catch (_: EncryptionTaskAlreadyQueuedException) {
                refused.incrementAndGet()
              }
            }
          }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join(5000) }

        accepted.get() shouldBe 1
        refused.get() shouldBe 1
        blocker.countDown()
      }
    }

    test("submitTask allows different playerIds") {
      val service = createService()
      val latch1 = CountDownLatch(1)
      val latch2 = CountDownLatch(1)

      service.submitTask(
        playerId = UUID.randomUUID(),
        operation = { latch1.countDown() },
        onCancelled = mockk(relaxed = true),
      )
      service.submitTask(
        playerId = UUID.randomUUID(),
        operation = { latch2.countDown() },
        onCancelled = mockk(relaxed = true),
      )

      latch1.await(5, TimeUnit.SECONDS) shouldBe true
      latch2.await(5, TimeUnit.SECONDS) shouldBe true
    }

    test("dequeueTask returns false when no task exists") {
      val service = createService()
      service.dequeueTask(UUID.randomUUID()) shouldBe false
    }

    test("dequeueTask removes queued task and invokes onCancelled") {
      val config =
        EncryptionQueueConfig().apply {
          encryptionQueueMinThreads = 1
          encryptionQueueMaxThreads = 1
        }
      val service = EncryptionQueueServiceImpl(config)
      val blockerStarted = CountDownLatch(1)
      val blockerRelease = CountDownLatch(1)
      val blockerId = UUID.randomUUID()

      service.submitTask(
        playerId = blockerId,
        operation = {
          blockerStarted.countDown()
          blockerRelease.await()
        },
        onCancelled = mockk(relaxed = true),
      )

      blockerStarted.await(5, TimeUnit.SECONDS) shouldBe true

      val targetId = UUID.randomUUID()
      val opLatch = CountDownLatch(1)
      val onCancelled = mockk<() -> Unit>(relaxed = true)

      service.submitTask(
        playerId = targetId,
        operation = { opLatch.countDown() },
        onCancelled = onCancelled,
      )

      service.dequeueTask(targetId) shouldBe true
      verify { onCancelled.invoke() }

      opLatch.await(1, TimeUnit.SECONDS) shouldBe false
      service.isTaskQueued(targetId) shouldBe false

      blockerRelease.countDown()
    }

    test("dequeueTask returns true and sets cancelled for executing task") {
      val service = createService()
      val opStarted = CountDownLatch(1)
      val opRelease = CountDownLatch(1)
      val playerId = UUID.randomUUID()

      service.submitTask(
        playerId = playerId,
        operation = {
          opStarted.countDown()
          opRelease.await()
        },
        onCancelled = mockk(relaxed = true),
      )

      opStarted.await(5, TimeUnit.SECONDS) shouldBe true

      service.dequeueTask(playerId) shouldBe true
      service.isTaskQueued(playerId) shouldBe false

      opRelease.countDown()
    }

    test("onCancelled is not called when task executes normally") {
      val service = createService()
      val playerId = UUID.randomUUID()
      val latch = CountDownLatch(1)
      val onCancelled = mockk<() -> Unit>(relaxed = true)

      service.submitTask(
        playerId = playerId,
        operation = { latch.countDown() },
        onCancelled = onCancelled,
      )

      latch.await(5, TimeUnit.SECONDS) shouldBe true
      verify(inverse = true) { onCancelled.invoke() }
    }

    test("isTaskQueued reflects current state") {
      val service = createService()
      val playerId = UUID.randomUUID()
      val blocker = CountDownLatch(1)
      val done = CountDownLatch(1)

      service.isTaskQueued(playerId) shouldBe false

      service.submitTask(
        playerId = playerId,
        operation = {
          blocker.await()
          done.countDown()
        },
        onCancelled = mockk(relaxed = true),
      )

      service.isTaskQueued(playerId) shouldBe true

      blocker.countDown()
      done.await(5, TimeUnit.SECONDS) shouldBe true

      Thread.sleep(100)
      service.isTaskQueued(playerId) shouldBe false
    }

    test("EncryptionTaskAlreadyQueuedException is thrown and caught correctly") {
      val service = createService()
      val playerId = UUID.randomUUID()
      val blocker = CountDownLatch(1)

      service.submitTask(
        playerId = playerId,
        operation = { blocker.await() },
        onCancelled = mockk(relaxed = true),
      )

      shouldThrow<EncryptionTaskAlreadyQueuedException> {
        service.submitTask(playerId = playerId, operation = {}, onCancelled = mockk(relaxed = true))
      }

      blocker.countDown()
    }

    test("dequeueTask after task already completed returns false") {
      val service = createService()
      val playerId = UUID.randomUUID()
      val latch = CountDownLatch(1)

      service.submitTask(
        playerId = playerId,
        operation = { latch.countDown() },
        onCancelled = mockk(relaxed = true),
      )

      latch.await(5, TimeUnit.SECONDS) shouldBe true

      Thread.sleep(200)
      service.dequeueTask(playerId) shouldBe false
    }

    test("under load up to encryptionQueueMaxThreads tasks run at once; more wait in the queue") {
      val service =
        EncryptionQueueServiceImpl(
          EncryptionQueueConfig().apply {
            encryptionQueueMinThreads = 1
            encryptionQueueMaxThreads = 3
          }
        )
      val running = AtomicInteger()
      val mostAtOnce = AtomicInteger()
      val threeStarted = CountDownLatch(3)
      val release = CountDownLatch(1)
      val allDone = CountDownLatch(4)

      repeat(4) {
        service.submitTask(
          playerId = UUID.randomUUID(),
          operation = {
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            threeStarted.countDown()
            release.await(5, TimeUnit.SECONDS)
            running.decrementAndGet()
            allDone.countDown()
          },
          onCancelled = {},
        )
      }

      threeStarted.await(5, TimeUnit.SECONDS) shouldBe true
      Thread.sleep(200)
      running.get() shouldBe 3 // the fourth task waits for a free thread
      release.countDown()
      allDone.await(5, TimeUnit.SECONDS) shouldBe true
      mostAtOnce.get() shouldBe 3
    }

    fun singleThreadService() =
      EncryptionQueueServiceImpl(
        EncryptionQueueConfig().apply {
          encryptionQueueMinThreads = 1
          encryptionQueueMaxThreads = 1
        }
      )

    /** Occupies the only thread of [service] until the returned latch is counted down. */
    fun occupyThread(service: EncryptionQueueServiceImpl): CountDownLatch {
      val started = CountDownLatch(1)
      val release = CountDownLatch(1)
      service.submitTask(
        playerId = UUID.randomUUID(),
        operation = {
          started.countDown()
          release.await(10, TimeUnit.SECONDS)
        },
        onCancelled = {},
      )
      started.await(5, TimeUnit.SECONDS) shouldBe true
      return release
    }

    test("a low-priority task runs after every task that waits, also those queued after it") {
      val service = singleThreadService()
      val release = occupyThread(service)
      val order = java.util.Collections.synchronizedList(mutableListOf<String>())
      val allDone = CountDownLatch(3)

      service.submitLowPriorityTask {
        order.add("rehash")
        allDone.countDown()
      } shouldBe true
      repeat(2) { i ->
        service.submitTask(
          playerId = UUID.randomUUID(),
          operation = {
            order.add("login$i")
            allDone.countDown()
          },
          onCancelled = {},
        )
      }
      release.countDown()

      allDone.await(5, TimeUnit.SECONDS) shouldBe true
      order shouldBe listOf("login0", "login1", "rehash")
    }

    test("a low-priority task is dropped while encryptionQueueMaxThreads tasks wait") {
      val service = singleThreadService()
      val release = occupyThread(service)
      val loginDone = CountDownLatch(1)
      val rehashRan = AtomicInteger()
      service.submitTask(
        playerId = UUID.randomUUID(),
        operation = { loginDone.countDown() },
        onCancelled = {},
      )

      service.submitLowPriorityTask { rehashRan.incrementAndGet() } shouldBe false

      release.countDown()
      loginDone.await(5, TimeUnit.SECONDS) shouldBe true
      Thread.sleep(200)
      rehashRan.get() shouldBe 0

      // with nothing waiting it is queued again
      val ran = CountDownLatch(1)
      service.submitLowPriorityTask { ran.countDown() } shouldBe true
      ran.await(5, TimeUnit.SECONDS) shouldBe true
    }

    test("a low-priority task holds no player's slot and stays queued when a player leaves") {
      val service = singleThreadService()
      val release = occupyThread(service)
      val playerId = UUID.randomUUID()
      val ran = CountDownLatch(1)

      service.submitLowPriorityTask { ran.countDown() } shouldBe true
      service.isTaskQueued(playerId) shouldBe false
      service.dequeueTask(playerId) shouldBe false

      release.countDown()
      ran.await(5, TimeUnit.SECONDS) shouldBe true
    }

    test("a failing low-priority task leaves the queue working") {
      val service = singleThreadService()
      service.submitLowPriorityTask { throw IllegalStateException("boom") } shouldBe true
      val done = CountDownLatch(1)
      service.submitTask(
        playerId = UUID.randomUUID(),
        operation = { done.countDown() },
        onCancelled = {},
      )
      done.await(5, TimeUnit.SECONDS) shouldBe true
    }
  })
