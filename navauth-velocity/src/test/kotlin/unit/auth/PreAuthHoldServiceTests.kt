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

import com.eternalcode.multification.notice.Notice
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.permission.Tristate
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.proxy.server.ServerInfo
import com.velocitypowered.api.scheduler.ScheduledTask
import com.velocitypowered.api.scheduler.Scheduler
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.InetSocketAddress
import java.time.Duration
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import net.kyori.adventure.text.Component
import pl.spcode.navauth.api.domain.auth.AuthSessionType
import pl.spcode.navauth.api.event.NavAuthEventListener
import pl.spcode.navauth.api.event.Subscribe
import pl.spcode.navauth.api.event.user.UserAuthenticatedEvent
import pl.spcode.navauth.api.event.velocity.AuthHold
import pl.spcode.navauth.api.event.velocity.AuthHoldResult
import pl.spcode.navauth.api.event.velocity.PreAuthSessionEvent
import pl.spcode.navauth.common.application.auth.session.AuthSessionService
import pl.spcode.navauth.common.config.GeneralConfig
import pl.spcode.navauth.common.config.MessagesConfig
import pl.spcode.navauth.common.domain.auth.session.AuthSession
import pl.spcode.navauth.common.infra.NavAuthEventBusInternal
import pl.spcode.navauth.velocity.application.auth.session.PreAuthHoldService
import pl.spcode.navauth.velocity.application.server.VelocityServerConnectService
import pl.spcode.navauth.velocity.command.user.LoginCommand
import pl.spcode.navauth.velocity.command.user.RegisterCommand
import pl.spcode.navauth.velocity.infra.auth.VelocityUniqueSessionId
import pl.spcode.navauth.velocity.infra.player.VelocityPlayerAdapter
import pl.spcode.navauth.velocity.listener.velocity.ConnectionListeners
import pl.spcode.navauth.velocity.multification.VelocityMultification
import pl.spcode.navauth.velocity.scheduler.NavAuthScheduler

/** Other plugins hold a session through [PreAuthSessionEvent] (TESTING.md section A). */
class PreAuthHoldServiceTests :
  FunSpec({
    val messages = MessagesConfig()

    /** A task the fake scheduler was asked to run; [run] runs it by hand. */
    class Task(val runnable: Runnable, var delay: Duration? = null) {
      var cancelled = false

      fun run() = runnable.run()
    }

    lateinit var tasks: MutableList<Task>
    lateinit var scheduler: NavAuthScheduler
    lateinit var eventBus: NavAuthEventBusInternal
    lateinit var connectService: VelocityServerConnectService
    lateinit var generalConfig: GeneralConfig
    lateinit var service: PreAuthHoldService

    /** Session whose start is counted; a premium one authenticates on start. */
    class TestSession(player: Player, bus: NavAuthEventBusInternal, val type: AuthSessionType) :
      AuthSession<VelocityPlayerAdapter>(VelocityPlayerAdapter(player), bus) {
      var starts = 0

      override fun getSessionType() = type

      override fun start() {
        starts++
        if (type == AuthSessionType.PREMIUM) authenticate()
      }
    }

    /** Holds every session of the event and keeps the holds. */
    class Holder(private val reasons: List<String> = listOf("antibot")) : NavAuthEventListener {
      val holds = mutableListOf<AuthHold>()
      var event: PreAuthSessionEvent? = null

      @Subscribe
      fun onPreAuth(event: PreAuthSessionEvent) {
        this.event = event
        reasons.forEach { holds += event.hold(it) }
      }
    }

    fun player(): Player {
      val player = mockk<Player>(relaxed = true)
      every { player.username } returns "Player"
      every { player.uniqueId } returns UUID.randomUUID()
      every { player.remoteAddress } returns InetSocketAddress("127.0.0.1", 25565)
      every { player.isActive } returns true
      every { player.getPermissionValue(any()) } returns Tristate.UNDEFINED
      return player
    }

    fun onServer(player: Player, name: String) {
      val connection = mockk<ServerConnection>()
      every { connection.serverInfo } returns ServerInfo(name, InetSocketAddress("127.0.0.1", 1))
      every { player.currentServer } returns Optional.of(connection)
    }

    fun runPending() {
      // runs the queued start tasks (no delay); the timeout stays queued
      tasks
        .filter { it.delay == null && !it.cancelled }
        .forEach {
          tasks.remove(it)
          it.run()
        }
    }

    fun timeout(): Task = tasks.single { it.delay != null }

    beforeTest {
      tasks = mutableListOf()
      scheduler = mockk()
      every { scheduler.buildTask(any<Runnable>()) } answers
        {
          val task = Task(firstArg())
          val builder = mockk<Scheduler.TaskBuilder>()
          every { builder.delay(any<Duration>()) } answers
            {
              task.delay = firstArg()
              builder
            }
          every { builder.schedule() } answers
            {
              tasks += task
              val scheduled = mockk<ScheduledTask>(relaxed = true)
              every { scheduled.cancel() } answers { task.cancelled = true }
              scheduled
            }
          builder
        }
      eventBus = NavAuthEventBusInternal()
      connectService = mockk(relaxed = true)
      generalConfig = GeneralConfig()
      service = PreAuthHoldService(eventBus, scheduler, connectService, generalConfig, messages)
    }

    test("without a listener the session starts at once") {
      val session = TestSession(player(), eventBus, AuthSessionType.LOGIN)

      service.startOrHold(session.playerAdapter.velocityPlayer, session)

      session.starts shouldBe 1
      session.isHeld.shouldBeFalse()
      tasks shouldBe emptyList()
    }

    test("the event carries the player and the session type") {
      val holder = Holder(emptyList())
      eventBus.register(holder)
      val player = player()

      service.startOrHold(player, TestSession(player, eventBus, AuthSessionType.REGISTER))

      holder.event!!.player shouldBe player
      holder.event!!.sessionType shouldBe AuthSessionType.REGISTER
    }

    test("a held login session stays silent until released on the limbo") {
      val holder = Holder()
      eventBus.register(holder)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)

      service.startOrHold(player, session)

      session.starts shouldBe 0
      session.isHeld.shouldBeTrue()
      timeout().delay shouldBe generalConfig.maxPreAuthHold

      service.onServerConnected(session, "limbo")
      runPending()
      session.starts shouldBe 0

      holder.holds.single().release()
      runPending()
      session.starts shouldBe 1
      session.isHeld.shouldBeFalse()
      timeout().cancelled.shouldBeTrue()
    }

    test("released before the limbo: starts when the player is on the limbo, not elsewhere") {
      val holder = Holder()
      eventBus.register(holder)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.REGISTER)
      service.startOrHold(player, session)

      holder.holds.single().release()
      runPending()
      service.onServerConnected(session, "lobby")
      runPending()
      session.starts shouldBe 0

      service.onServerConnected(session, "limbo")
      runPending()
      session.starts shouldBe 1
    }

    test("a held premium player is authenticated and sent on only after the release") {
      val holder = Holder()
      eventBus.register(holder)
      val authenticated = mutableListOf<AuthSessionType>()
      eventBus.register(
        object : NavAuthEventListener {
          @Subscribe
          fun onAuthenticated(event: UserAuthenticatedEvent) {
            authenticated += event.sessionType
          }
        }
      )
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.PREMIUM)

      service.startOrHold(player, session)
      service.onServerConnected(session, "limbo")
      runPending()
      session.isAuthenticated.shouldBeFalse()
      authenticated shouldBe emptyList()
      verify(exactly = 0) { connectService.sendPlayerToInitialServer(any()) }

      holder.holds.single().release()
      runPending()

      session.isAuthenticated.shouldBeTrue()
      authenticated shouldBe listOf(AuthSessionType.PREMIUM)
      verify(exactly = 1) { connectService.sendPlayerToInitialServer(player) }
    }

    test("an unheld premium player is not sent on by the hold service") {
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.PREMIUM)

      service.startOrHold(player, session)

      session.isAuthenticated.shouldBeTrue()
      verify(exactly = 0) { connectService.sendPlayerToInitialServer(any()) }
    }

    test("deny disconnects with the plugin's reason and never starts") {
      val holder = Holder(listOf("antibot", "captcha"))
      eventBus.register(holder)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)
      val reason = Component.text("bot")

      holder.holds[1].deny(reason)
      holder.holds[0].release()
      service.onServerConnected(session, "limbo")
      runPending()

      verify(exactly = 1) { player.disconnect(reason) }
      session.starts shouldBe 0
      holder.holds.forEach { it.isActive.shouldBeFalse() }
    }

    test("a deny during the event disconnects at once") {
      val player = player()
      val reason = Component.text("bot")
      eventBus.register(
        object : NavAuthEventListener {
          @Subscribe
          fun onPreAuth(event: PreAuthSessionEvent) {
            event.hold("antibot").deny(reason)
          }
        }
      )
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)

      service.startOrHold(player, session)

      verify(exactly = 1) { player.disconnect(reason) }
      session.starts shouldBe 0
    }

    test("a hold that is never released disconnects with the timeout message") {
      eventBus.register(Holder())
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)

      timeout().run()

      verify(exactly = 1) { player.disconnect(messages.preAuthHoldTimeoutError.toComponent()) }
      session.starts shouldBe 0
    }

    test("the player leaves while held: nothing starts, the timeout does nothing") {
      val holder = Holder()
      eventBus.register(holder)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)

      session.markInvalidated()
      holder.holds.single().release()
      service.onServerConnected(session, "limbo")
      timeout().run()
      runPending()

      session.starts shouldBe 0
      holder.holds.single().isActive.shouldBeFalse()
      verify(exactly = 0) { player.disconnect(any()) }
    }

    test("a hold taken after the event is refused") {
      val holder = Holder(emptyList())
      eventBus.register(holder)
      val player = player()
      service.startOrHold(player, TestSession(player, eventBus, AuthSessionType.LOGIN))

      shouldThrow<IllegalStateException> { holder.event!!.hold("late") }
    }

    test("a listener that throws does not hold the session") {
      eventBus.register(
        object : NavAuthEventListener {
          @Subscribe
          fun onPreAuth(event: PreAuthSessionEvent) {
            throw RuntimeException("listener failure")
          }
        }
      )
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)

      service.startOrHold(player, session)

      session.starts shouldBe 1
    }

    test("a listener that throws after holding denies the player and every hold ends") {
      val other = Holder()
      eventBus.register(other)
      eventBus.register(
        object : NavAuthEventListener {
          @Subscribe(priority = -1)
          fun onPreAuth(event: PreAuthSessionEvent) {
            event.hold("broken")
            throw RuntimeException("listener failure")
          }
        }
      )
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)

      service.startOrHold(player, session)

      verify(exactly = 1) { player.disconnect(messages.preAuthHoldFailedError.toComponent()) }
      session.starts shouldBe 0
      other.holds.single().isActive.shouldBeFalse()
    }

    /** Holds every session with [holdUntil] on [check]. */
    fun holdUntil(check: CompletableFuture<AuthHoldResult>): MutableList<AuthHold> {
      val holds = mutableListOf<AuthHold>()
      eventBus.register(
        object : NavAuthEventListener {
          @Subscribe
          fun onPreAuth(event: PreAuthSessionEvent) {
            holds += event.holdUntil("antibot", check)
          }
        }
      )
      return holds
    }

    test("holdUntil: a released check starts the session on the limbo") {
      val check = CompletableFuture<AuthHoldResult>()
      val holds = holdUntil(check)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)
      session.isHeld.shouldBeTrue()

      check.complete(AuthHoldResult.release())
      service.onServerConnected(session, "limbo")
      runPending()

      session.starts shouldBe 1
      holds.single().isActive.shouldBeFalse()
    }

    test("holdUntil: a check that already passed during the event does not hold") {
      holdUntil(CompletableFuture.completedFuture(AuthHoldResult.release()))
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)

      service.startOrHold(player, session)

      session.starts shouldBe 1
    }

    test("holdUntil: a denying check disconnects with its reason") {
      val check = CompletableFuture<AuthHoldResult>()
      holdUntil(check)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)
      val reason = Component.text("bot")

      check.complete(AuthHoldResult.deny(reason))

      verify(exactly = 1) { player.disconnect(reason) }
      session.starts shouldBe 0
    }

    test("holdUntil: a failed, cancelled or empty check disconnects with the failure message") {
      listOf<(CompletableFuture<AuthHoldResult>) -> Unit>(
          { it.completeExceptionally(RuntimeException("check failure")) },
          { it.cancel(false) },
          { it.complete(null) },
        )
        .forEach { finish ->
          eventBus = NavAuthEventBusInternal()
          service = PreAuthHoldService(eventBus, scheduler, connectService, generalConfig, messages)
          val check = CompletableFuture<AuthHoldResult>()
          holdUntil(check)
          val player = player()
          val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
          service.startOrHold(player, session)

          finish(check)
          service.onServerConnected(session, "limbo")
          runPending()

          verify(exactly = 1) { player.disconnect(messages.preAuthHoldFailedError.toComponent()) }
          session.starts shouldBe 0
        }
    }

    test("holdUntil: a hold released by hand ignores the check's later result") {
      val check = CompletableFuture<AuthHoldResult>()
      val holds = holdUntil(check)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)

      holds.single().release()
      check.completeExceptionally(RuntimeException("late failure"))
      service.onServerConnected(session, "limbo")
      runPending()

      session.starts shouldBe 1
      verify(exactly = 0) { player.disconnect(any()) }
    }

    test("arriving on the limbo is passed on by ServerPostConnect") {
      val holder = Holder()
      eventBus.register(holder)
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)
      holder.holds.single().release()
      val authSessionService = AuthSessionService<VelocityPlayerAdapter>()
      authSessionService.registerSession(VelocityUniqueSessionId(player), session)
      val listeners =
        ConnectionListeners(
          authSessionService,
          mockk(relaxed = true),
          mockk(relaxed = true),
          service,
          generalConfig,
          MessagesConfig(),
        )

      onServer(player, "limbo")
      listeners.onServerPostConnect(ServerPostConnectEvent(player, null as RegisteredServer?))
      runPending()

      session.starts shouldBe 1
    }

    /** Records every message sent, as its notice from [messages]. */
    fun multification(sent: MutableList<Notice>): VelocityMultification {
      val multification = mockk<VelocityMultification>()
      every { multification.send(any(), any()) } answers
        {
          sent += secondArg<(MessagesConfig) -> Notice>()(messages)
        }
      every { multification.config } returns messages
      return multification
    }

    test("/login, /2fa and /register answer the held message while held") {
      eventBus.register(Holder())
      val player = player()
      val session = TestSession(player, eventBus, AuthSessionType.LOGIN)
      service.startOrHold(player, session)
      val authSessionService = AuthSessionService<VelocityPlayerAdapter>()
      authSessionService.registerSession(VelocityUniqueSessionId(player), session)
      val sent = mutableListOf<Notice>()
      val loginCommand = LoginCommand(authSessionService, multification(sent))
      val registerCommand =
        RegisterCommand(
          authSessionService,
          mockk(),
          mockk(),
          mockk(),
          multification(sent),
        )

      loginCommand.login(player, "password", Optional.empty())
      loginCommand.loginViaTwoFactor(player, "123456")
      registerCommand.register(player, "password", "password")

      sent shouldBe List(3) { messages.multification.cantUseThisCommandNowError }
    }
  })
