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

package pl.spcode.navauth.common.domain.auth.session

/**
 * The holds other plugins put on one player's auth session before NavAuth starts it (pre-auth
 * hold). Platform-free and thread-safe; [R] is the platform's disconnect reason.
 *
 * Lifecycle: holds are taken while the event is posted ([COLLECTING][State.COLLECTING]);
 * [closeCollecting] then decides whether the session starts at once or waits. A held session starts
 * when every hold is released **and** the player has arrived ([markArrived]) on the server where
 * the session runs (the limbo). Callbacks run outside the lock, at most one of them, at most once.
 *
 * @param onStart starts a held session; called once, by [release][Hold.release] or [markArrived],
 *   whichever completes the last condition. Never called for an unheld session: the caller starts
 *   it itself when [closeCollecting] returns [Outcome.NOT_HELD].
 * @param onDenied ends the session with a reason; called once on the first deny, also when the hold
 *   time runs out ([denyAll])
 */
class PreAuthHolds<R>(private val onStart: () -> Unit, private val onDenied: (R) -> Unit) {

  enum class State {
    /** The event is being posted: holds may be taken. */
    COLLECTING,
    /** At least one hold was active when the event returned. */
    HELD,
    /** Every hold was released; the session has started or waits for the player's arrival. */
    RELEASED,
    /** A hold denied the player (also a failed check), or the hold time ran out ([denyAll]). */
    DENIED,
    /** The session ended (the player left) before the holds did. */
    CLOSED,
  }

  enum class Outcome {
    /** No hold was taken (or all were released during the event): start the session now. */
    NOT_HELD,
    /** The session waits for its holds. */
    HELD,
    /** A hold denied the player during the event; [onDenied] was called. */
    DENIED,
    /** The session ended while the event was posted: start nothing. */
    CLOSED,
  }

  private val lock = Any()
  private val active = LinkedHashSet<Hold>()
  private var state = State.COLLECTING
  private var arrived = false
  private var started = false
  private var pendingDenial: R? = null
  private var denied = false

  val currentState: State
    get() = synchronized(lock) { state }

  /** True while the session must stay silent: holds are being collected or are active. */
  val isHeld: Boolean
    get() = synchronized(lock) { state == State.COLLECTING || state == State.HELD }

  /** The reasons of the active holds, for logs. */
  val activeReasons: List<String>
    get() = synchronized(lock) { active.map { it.reason } }

  /** Takes a hold. Only possible while the event is posted. */
  fun hold(reason: String): Hold {
    synchronized(lock) {
      check(state == State.COLLECTING) { "a session can only be held while the event is posted" }
      val hold = Hold(reason)
      active.add(hold)
      return hold
    }
  }

  /** Ends the collecting phase, after the event was posted. */
  fun closeCollecting(): Outcome {
    val denial: R
    synchronized(lock) {
      if (state == State.CLOSED) return Outcome.CLOSED
      check(state == State.COLLECTING) { "holds were already collected" }
      if (denied) {
        state = State.DENIED
        @Suppress("UNCHECKED_CAST")
        denial = pendingDenial as R
        pendingDenial = null
      } else if (active.isEmpty()) {
        state = State.RELEASED
        started = true
        return Outcome.NOT_HELD
      } else {
        state = State.HELD
        return Outcome.HELD
      }
    }
    onDenied(denial)
    return Outcome.DENIED
  }

  /** The player arrived where the session runs; starts a released session that waited for it. */
  fun markArrived() {
    val start: Boolean
    synchronized(lock) {
      arrived = true
      start = takeStart()
    }
    if (start) onStart()
  }

  /** Denies the player regardless of the holds (the hold time ran out). */
  fun denyAll(reason: R) {
    deny(null, reason)
  }

  /** The session ended: no callback runs any more, every hold becomes inactive. */
  fun close() {
    synchronized(lock) {
      active.clear()
      if (state == State.COLLECTING || state == State.HELD) {
        state = State.CLOSED
      }
      started = true
    }
  }

  /** [hold] null: deny regardless of the holds; otherwise only while [hold] is active. */
  private fun deny(hold: Hold?, reason: R) {
    synchronized(lock) {
      if (hold != null && !active.contains(hold)) return
      when (state) {
        State.COLLECTING -> {
          if (!denied) {
            denied = true
            pendingDenial = reason
          }
          active.clear()
          return
        }
        State.HELD -> {
          active.clear()
          state = State.DENIED
        }
        else -> return
      }
    }
    onDenied(reason)
  }

  private fun release(hold: Hold) {
    val start: Boolean
    synchronized(lock) {
      if (!active.remove(hold) || state != State.HELD || active.isNotEmpty()) return
      state = State.RELEASED
      start = takeStart()
    }
    if (start) onStart()
  }

  /** Must hold [lock]. */
  private fun takeStart(): Boolean {
    if (state != State.RELEASED || !arrived || started) return false
    started = true
    return true
  }

  private fun isActive(hold: Hold): Boolean = synchronized(lock) { active.contains(hold) }

  /** One plugin's hold. Identity-based: two holds with the same reason are different holds. */
  inner class Hold internal constructor(val reason: String) {
    val isActive: Boolean
      get() = isActive(this)

    fun release() = release(this)

    fun deny(reason: R) = this@PreAuthHolds.deny(this, reason)
  }
}
