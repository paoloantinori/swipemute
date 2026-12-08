package app.swipemute

/** What a trigger asks for. TOGGLE is resolved against the state the actions read now. */
enum class Command { MUTE, UNMUTE, TOGGLE }

/** One way to mute the microphone: the meeting app's own button, or the system API. */
interface MuteAction {
    /** Stable name, written to disk with the claims and to the event log. */
    val id: String

    /** True when muted, false when open, null when out of reach now (service off, screen off, button not on screen). */
    fun read(): Boolean?

    /** False when the mute lives inside the meeting and ends with it, so a claim out of reach at call end is moot. */
    val outlivesCall: Boolean get() = true

    /** Brings the action to [muted]. Must be safe to call in the state already reached: a toggle button reads first. */
    fun setMuted(muted: Boolean)
}

/** The ids of the actions holding a mute this app set, on disk so a killed process can still lift them. */
interface ClaimStore {
    fun load(): Set<String>
    fun save(ids: Set<String>)
}

/**
 * Turns commands into mutes on an ordered list of actions and remembers which mutes are the app's own.
 *
 * A mute uses the first action available now. An unmute lifts every mute the app set, whichever action
 * set it and whatever the screen shows now; an action that cannot be reached keeps its claim and is
 * reported as pending, so it can be lifted later. Every change is read back: FAILED means an action did
 * not reach the wanted state. A failed mute still leaves a claim, because the system API stores its flag
 * before applying it and a button label may follow the click late; lifting a mute that is not there does no harm.
 */
class MuteCoordinator(private val actions: List<MuteAction>, private val store: ClaimStore) {

    enum class Result { MUTED, UNMUTED, UNCHANGED, FAILED, UNAVAILABLE }

    /** [acted] are the actions written to, [pending] the claimed actions an unmute could not reach. */
    data class Outcome(val result: Result, val acted: List<String> = emptyList(), val pending: Set<String> = emptySet())

    /** The state after a mute change, and the waiting unmute it let happen, if any. */
    data class Change(val muted: Boolean, val lifted: Outcome? = null)

    private var claims: Set<String> = store.load()
        set(value) {
            if (value != field) store.save(value)
            field = value
        }

    // Claimed actions whose mute did not read back: the API stores its flag even then, and a button label
    // may follow late, so a change reading "not muted" must not drop the claim until the mute reads back.
    // Lost with the process, which only costs a retry.
    private val unconfirmed = mutableSetOf<String>()

    /**
     * Claimed actions the user asked to unmute while out of reach: lifted as soon as they read again, which for
     * the meeting's button means the meeting is back on screen and the user is looking at it. A mute command
     * and the release forget them. Lost with the process: the mute then stays until the user lifts it.
     */
    var waiting: Set<String> = emptySet()
        private set

    /**
     * The reachable actions in preference order, each read once. Probing can be costly (an accessibility
     * action searches a window), so one command works from one snapshot.
     */
    private fun snapshot(): Map<MuteAction, Boolean> =
        actions.mapNotNull { action -> action.read()?.let { action to it } }.toMap()

    /**
     * The state the screen and the bubble show: an action the app can reach reads muted, or a mute the app
     * set is out of reach and so still in place.
     */
    fun isMuted() = isMuted(snapshot())

    /** True while the app holds a mute set with [id]. */
    fun holds(id: String) = id in claims

    private fun isMuted(states: Map<MuteAction, Boolean>) =
        true in states.values || actions.any { it.id in claims && it !in states }

    fun onCommand(command: Command): Outcome {
        val states = snapshot()
        // While an unmute waits, a mute or a toggle (the bubble shows muted) is a change of mind: stay muted. The
        // meeting's own mute is still in place, so nothing is written; a system mute on top would stay hidden.
        if (waiting.isNotEmpty() && command != Command.UNMUTE) {
            waiting = emptySet()
            return Outcome(Result.UNCHANGED)
        }
        val lift = command == Command.UNMUTE || (command == Command.TOGGLE && isMuted(states))
        if (!lift) return mute(states)
        return unmute(states, everyMute = true).also { waiting = it.pending }
    }

    /**
     * Call on every mute change: once someone else unmutes an action, its mute is no longer ours. A waiting
     * unmute whose action reads again happens now. Returns the state [isMuted] would, from the same read.
     */
    fun onMuteChanged(): Change {
        var states = snapshot()
        val back = states.filterKeys { it.id in waiting }
        waiting = waiting - back.keys.map { it.id }.toSet()
        // Waiting actions are claimed (a claim out of reach is never dropped); one read open needs nothing.
        val due = back.filterValues { it }.keys.map { it.id }.toSet()
        val lifted = if (due.isEmpty()) null else unmute(states, everyMute = false, only = due)
        if (lifted != null) states = snapshot()
        // A late confirmation: from now on an unmute read on this action is someone else's.
        unconfirmed -= states.filterValues { it }.keys.map { it.id }.toSet()
        claims = actions.filter { it.id in claims && (it.id in unconfirmed || states[it] != false) }
            .mapTo(mutableSetOf()) { it.id }
        return Change(isMuted(states), lifted)
    }

    /**
     * Takes back the app's own mutes, at call end or when listening stops; null when there were none.
     * [callOver] is false when listening stops during a call, which may still hold a meeting's own mute.
     */
    fun release(callOver: Boolean = true): Outcome? {
        waiting = emptySet()
        if (claims.isEmpty()) return null
        val outcome = unmute(snapshot(), everyMute = false)
        // With no call, a meeting's own mute out of reach went with the meeting.
        if (callOver) claims = claims - actions.filter { it.id in outcome.pending && !it.outlivesCall }.map { it.id }.toSet()
        return outcome
    }

    private fun mute(states: Map<MuteAction, Boolean>): Outcome {
        val (action, wasMuted) = states.entries.firstOrNull() ?: return Outcome(Result.UNAVAILABLE)
        // Always set: the API flag can be cleared behind another mute, and then no broadcast tells us.
        // A mute another app set is taken over (claimed and lifted at call end), but nothing changed for the user.
        action.setMuted(true)
        claims = claims + action.id
        val reached = action.read() == true
        if (reached) unconfirmed -= action.id else unconfirmed += action.id
        val result = when {
            !reached -> Result.FAILED
            wasMuted -> Result.UNCHANGED
            else -> Result.MUTED
        }
        return Outcome(result, listOf(action.id))
    }

    /**
     * Lifts the app's own mutes. A user's unmute ([everyMute]) also lifts reachable mutes set by other apps,
     * because the user asked for an open microphone; the release at call end touches only the app's own.
     * [states] is a full snapshot, so pending is right; [only] narrows the actions written to.
     */
    private fun unmute(states: Map<MuteAction, Boolean>, everyMute: Boolean, only: Set<String>? = null): Outcome {
        val pending = actions.filter { it.id in claims && it !in states }.mapTo(mutableSetOf()) { it.id }
        val targets = states.filter { (action, muted) ->
            (only == null || action.id in only) && (action.id in claims || (everyMute && muted))
        }
        if (targets.isEmpty()) return Outcome(if (pending.isEmpty()) Result.UNCHANGED else Result.UNAVAILABLE, pending = pending)
        val results = targets.keys.associateWith { action ->
            val wasMuted = targets.getValue(action)
            action.setMuted(false)
            when {
                action.read() == true -> Result.FAILED
                wasMuted -> Result.UNMUTED
                else -> Result.UNCHANGED
            }
        }
        // A refused unmute keeps its claim, so the release at call end tries again.
        val lifted = results.filterValues { it != Result.FAILED }.keys.map { it.id }.toSet()
        claims = claims - lifted
        unconfirmed -= lifted
        val result = when {
            Result.FAILED in results.values -> Result.FAILED
            Result.UNMUTED in results.values -> Result.UNMUTED
            else -> Result.UNCHANGED
        }
        return Outcome(result, targets.keys.map { it.id }, pending)
    }
}
