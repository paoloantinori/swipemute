package app.swipemute

import app.swipemute.Command.MUTE
import app.swipemute.Command.TOGGLE
import app.swipemute.Command.UNMUTE
import app.swipemute.MuteCoordinator.Result.FAILED
import app.swipemute.MuteCoordinator.Result.MUTED
import app.swipemute.MuteCoordinator.Result.UNAVAILABLE
import app.swipemute.MuteCoordinator.Result.UNCHANGED
import app.swipemute.MuteCoordinator.Result.UNMUTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteCoordinatorTest {

    /** Mirrors AudioService at android-16.0.0_r4: setMicrophoneMute and isMicrophoneMuted. */
    private class FakeMicrophone(override val id: String = "api") : MuteAction {
        var fromApi = false
        var fromSwitch = false
        var refusesUnmute = false
        var halFails = false
        val calls = mutableListOf<Boolean>()
        var unavailable = false

        override fun read() = if (unavailable) null else isMuted()

        // The privacy toggle is left out: apps cannot see it unless another source also mutes.
        fun isMuted() = (fromApi && !halFails) || fromSwitch

        override fun setMuted(muted: Boolean) {
            calls += muted
            if (!muted && refusesUnmute) return
            fromApi = muted
        }
    }

    /** A toggle button in the meeting app: reachable only while the meeting is on screen. */
    private class FakeButton(override val id: String = "button") : MuteAction {
        override val outlivesCall = false
        var showsMuted = false
        var onScreen = true
        // The label has not followed the click yet.
        var late = false
        val clicks = mutableListOf<Boolean>()

        override fun read() = if (onScreen) showsMuted else null
        override fun setMuted(muted: Boolean) {
            if (showsMuted == muted) return
            clicks += muted
            if (!late) showsMuted = muted
        }
    }

    private class MemoryStore : ClaimStore {
        var saved = emptySet<String>()
        override fun load() = saved
        override fun save(ids: Set<String>) { saved = ids }
    }

    private val store = MemoryStore()
    private val mic = FakeMicrophone()
    private val single = MuteCoordinator(listOf(mic), store)

    private fun MuteCoordinator.run(command: Command) = onCommand(command).result

    @Test
    fun downMutesAndUpUnmutes() {
        assertEquals(MUTED, single.run(MUTE))
        assertTrue(mic.isMuted())
        assertEquals(UNMUTED, single.run(UNMUTE))
        assertFalse(mic.isMuted())
    }

    @Test
    fun repeatedGesturesKeepTheState() {
        assertEquals(listOf(MUTED, UNCHANGED), listOf(single.run(MUTE), single.run(MUTE)))
        assertTrue(mic.isMuted())
        assertEquals(listOf(true, true), mic.calls)
        assertEquals(listOf(UNMUTED, UNCHANGED), listOf(single.run(UNMUTE), single.run(UNMUTE)))
        assertFalse(mic.isMuted())
    }

    @Test
    fun releaseTakesBackItsOwnMute() {
        single.run(MUTE)
        assertEquals(UNMUTED, single.release()?.result)
        assertFalse(mic.isMuted())
        assertNull(single.release()?.result)
    }

    @Test
    fun releaseAfterUpHasNothingToTakeBack() {
        single.run(MUTE)
        single.run(UNMUTE)
        assertNull(single.release()?.result)
        assertEquals(listOf(true, false), mic.calls)
    }

    @Test
    fun downUnderTheSwitchHoldsTheMuteWhenTheSwitchLetsGo() {
        mic.fromSwitch = true
        // Already muted by the switch: nothing changes now, but the claim holds the mute once the switch lets go.
        assertEquals(UNCHANGED, single.run(MUTE))
        mic.fromSwitch = false
        assertTrue(mic.isMuted())
        assertEquals(UNMUTED, single.release()?.result)
    }

    @Test
    fun upUnderTheSwitchFails() {
        mic.fromSwitch = true
        assertEquals(FAILED, single.run(UNMUTE))
    }

    @Test
    fun refusedUnmuteIsReportedAndRetriedAtRelease() {
        single.run(MUTE)
        mic.refusesUnmute = true
        assertEquals(FAILED, single.run(UNMUTE))
        mic.refusesUnmute = false
        assertEquals(UNMUTED, single.release()?.result)
        assertFalse(mic.isMuted())
    }

    @Test
    fun downAfterTheFlagWasClearedBehindTheSwitchSetsItAgain() {
        single.run(MUTE)
        mic.fromSwitch = true
        // Another app clears the flag; the switch keeps the mic muted, so no broadcast is sent.
        mic.fromApi = false
        assertEquals(UNCHANGED, single.run(MUTE))
        mic.fromSwitch = false
        assertTrue(mic.isMuted())
    }

    @Test
    fun downOverAnotherAppsMuteTakesItOver() {
        mic.fromApi = true
        assertEquals(UNCHANGED, single.run(MUTE))
        assertEquals(listOf(true), mic.calls)
        assertEquals(UNMUTED, single.release()?.result)
    }

    @Test
    fun failedMuteStillClearsItsFlagAtRelease() {
        mic.halFails = true
        assertEquals(FAILED, single.run(MUTE))
        assertTrue(mic.fromApi)
        single.release()?.result
        assertFalse(mic.fromApi)
    }

    @Test
    fun unmuteBySomeoneElseDropsTheClaim() {
        single.run(MUTE)
        // Another app clears the shared flag, then mutes again on the user's request.
        mic.fromApi = false
        single.onMuteChanged()
        mic.fromApi = true
        single.onMuteChanged()
        assertNull(single.release()?.result)
        assertTrue(mic.isMuted())
    }

    @Test
    fun unmuteBySomeoneElseBeforeTheBroadcastEndsTheClaimAtRelease() {
        single.run(MUTE)
        mic.fromApi = false
        assertEquals(UNCHANGED, single.release()?.result)
        assertNull(single.release()?.result)
    }

    @Test
    fun ownMuteBroadcastKeepsTheClaim() {
        single.run(MUTE)
        single.onMuteChanged()
        assertEquals(UNMUTED, single.release()?.result)
    }

    // Two actions, in preference order: the meeting's button first, the system API as fallback.

    private val button = FakeButton()
    private val both = MuteCoordinator(listOf(button, mic), store)

    @Test
    fun muteUsesTheFirstActionAvailableNow() {
        assertEquals(MuteCoordinator.Outcome(MUTED, listOf("button")), both.onCommand(MUTE))
        assertTrue(button.showsMuted)
        assertFalse(mic.fromApi)
        button.onScreen = false
        both.onCommand(UNMUTE)
        assertEquals(setOf("button"), store.saved)
    }

    @Test
    fun unmuteLiftsTheApiMuteEvenWhenTheButtonIsBackOnScreen() {
        // Muted with the phone in a pocket, unmuted with the meeting on screen.
        button.onScreen = false
        assertEquals(MuteCoordinator.Outcome(MUTED, listOf("api")), both.onCommand(MUTE))
        button.onScreen = true
        assertEquals(UNMUTED, both.onCommand(UNMUTE).result)
        assertFalse(mic.isMuted())
        assertEquals(emptyList<Boolean>(), button.clicks)
        assertEquals(emptySet<String>(), store.saved)
    }

    @Test
    fun buttonMuteOutOfReachStaysPendingUntilTheMeetingIsBack() {
        both.onCommand(MUTE)
        button.onScreen = false
        assertEquals(MuteCoordinator.Outcome(UNAVAILABLE, pending = setOf("button")), both.onCommand(UNMUTE))
        // Not lifted, and the API was not muted to make up for it.
        assertTrue(button.showsMuted)
        assertEquals(emptyList<Boolean>(), mic.calls)
        button.onScreen = true
        assertEquals(UNMUTED, both.release()?.result)
        assertFalse(button.showsMuted)
    }

    @Test
    fun unmuteReachesEveryClaimedActionAndReportsTheOneOutOfReach() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(MUTE)
        assertEquals(setOf("button", "api"), store.saved)
        val outcome = both.onCommand(UNMUTE)
        assertEquals(UNMUTED, outcome.result)
        assertEquals(setOf("button"), outcome.pending)
        assertFalse(mic.isMuted())
        assertEquals(setOf("button"), store.saved)
    }

    @Test
    fun nothingAvailableMeansNoMute() {
        button.onScreen = false
        mic.unavailable = true
        assertEquals(MuteCoordinator.Outcome(UNAVAILABLE), both.onCommand(MUTE))
        assertEquals(emptySet<String>(), store.saved)
    }

    @Test
    fun claimsSurviveTheProcess() {
        both.onCommand(MUTE)
        // A new process reads the claims back and still lifts the mute at call end.
        val restarted = MuteCoordinator(listOf(button, mic), store)
        assertEquals(UNMUTED, restarted.release()?.result)
        assertFalse(button.showsMuted)
    }

    @Test
    fun claimForAnActionNoLongerConfiguredIsDropped() {
        store.saved = setOf("removed")
        val coordinator = MuteCoordinator(listOf(mic), store)
        coordinator.onMuteChanged()
        assertEquals(emptySet<String>(), store.saved)
    }

    @Test
    fun toggleFlipsWhatTheActionsRead() {
        assertEquals(MUTED, both.onCommand(TOGGLE).result)
        assertEquals(UNMUTED, both.onCommand(TOGGLE).result)
        // A mute set by another app is lifted too: the user sees muted and asks for the opposite.
        mic.fromApi = true
        assertEquals(UNMUTED, both.onCommand(TOGGLE).result)
        assertFalse(mic.isMuted())
    }

    @Test
    fun outOfReachClaimIsKeptWhenSomeoneElseUnmutes() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onMuteChanged()
        assertEquals(setOf("button"), store.saved)
    }

    @Test
    fun failedMuteKeepsItsClaimThroughAnUnrelatedBroadcast() {
        mic.halFails = true
        assertEquals(FAILED, single.run(MUTE))
        // Another source changes the system mute; the API flag is still set although it reads unmuted.
        single.onMuteChanged()
        mic.halFails = false
        assertEquals(UNMUTED, single.release()?.result)
        assertFalse(mic.fromApi)
    }

    @Test
    fun muteOutOfReachStillShowsAsMutedAndToggleLiftsIt() {
        both.onCommand(MUTE)
        button.onScreen = false
        assertTrue(both.isMuted())
        // The user taps the bubble to unmute: no API mute is stacked on top, the button mute waits.
        assertEquals(MuteCoordinator.Outcome(UNAVAILABLE, pending = setOf("button")), both.onCommand(TOGGLE))
        assertFalse(mic.fromApi)
    }

    @Test
    fun unmuteNamesEveryActionItWroteTo() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(MUTE)
        button.onScreen = true
        assertEquals(MuteCoordinator.Outcome(UNMUTED, listOf("button", "api")), both.onCommand(UNMUTE))
    }

    @Test
    fun buttonClaimOutOfReachIsDroppedAtReleaseBecauseTheMeetingTookItsMuteAlong() {
        both.onCommand(MUTE)
        button.onScreen = false
        assertEquals(setOf("button"), both.release()?.pending)
        assertEquals(emptySet<String>(), store.saved)
        assertNull(both.release())
    }

    @Test
    fun apiClaimOutOfReachSurvivesTheRelease() {
        button.onScreen = false
        both.onCommand(MUTE)
        mic.unavailable = true
        both.release()
        assertEquals(setOf("api"), store.saved)
    }

    @Test
    fun buttonClaimSurvivesStoppingListeningDuringTheCall() {
        both.onCommand(MUTE)
        button.onScreen = false
        assertEquals(setOf("button"), both.release(callOver = false)?.pending)
        assertEquals(setOf("button"), store.saved)
    }

    @Test
    fun lateLabelConfirmsTheMuteSoALaterUnmuteInTheMeetingDropsTheClaim() {
        button.late = true
        assertEquals(FAILED, both.run(MUTE))
        // Meet updates its label after the poll gave up.
        button.showsMuted = true
        both.onMuteChanged()
        // The user unmutes with Meet's own button: the mute is no longer the app's, so it must not show as muted.
        button.showsMuted = false
        both.onMuteChanged()
        assertEquals(emptySet<String>(), store.saved)
        button.onScreen = false
        assertFalse(both.isMuted())
    }

    // An unmute that cannot reach the meeting's button waits for the meeting to be back on screen.

    @Test
    fun unmuteOutOfReachWaitsAndHappensWhenTheMeetingIsBack() {
        both.onCommand(MUTE)
        button.onScreen = false
        assertEquals(MuteCoordinator.Outcome(UNAVAILABLE, pending = setOf("button")), both.onCommand(UNMUTE))
        assertEquals(setOf("button"), both.waiting)
        // Still out of reach: nothing happens.
        assertEquals(MuteCoordinator.Change(muted = true), both.onMuteChanged())
        button.onScreen = true
        val change = both.onMuteChanged()
        assertEquals(MuteCoordinator.Outcome(UNMUTED, listOf("button")), change.lifted)
        assertFalse(change.muted)
        assertFalse(button.showsMuted)
        assertEquals(emptySet<String>(), both.waiting)
        assertEquals(emptySet<String>(), store.saved)
    }

    @Test
    fun swipeDownCancelsTheWaitingUnmute() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(UNMUTE)
        assertEquals(MuteCoordinator.Outcome(UNCHANGED), both.onCommand(MUTE))
        assertEquals(emptySet<String>(), both.waiting)
        assertEquals(emptyList<Boolean>(), mic.calls)
        button.onScreen = true
        assertNull(both.onMuteChanged().lifted)
        assertTrue(button.showsMuted)
    }

    @Test
    fun meetingUnmutedByHandWhileAwayLeavesNothingToDo() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(UNMUTE)
        button.showsMuted = false
        button.onScreen = true
        assertEquals(MuteCoordinator.Change(muted = false), both.onMuteChanged())
        assertEquals(emptyList<Boolean>(), button.clicks.drop(1))
        assertEquals(emptySet<String>(), both.waiting)
        assertEquals(emptySet<String>(), store.saved)
    }

    @Test
    fun bubbleTapWhileAnUnmuteWaitsMeansStayMuted() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(TOGGLE)
        assertEquals(setOf("button"), both.waiting)
        assertEquals(MuteCoordinator.Outcome(UNCHANGED), both.onCommand(TOGGLE))
        assertEquals(emptySet<String>(), both.waiting)
        // No hidden system mute on top: unmuting in the meeting by hand must open the microphone.
        assertEquals(emptyList<Boolean>(), mic.calls)
        button.onScreen = true
        assertNull(both.onMuteChanged().lifted)
        assertTrue(button.showsMuted)
    }

    @Test
    fun failedDeferredUnmuteIsReportedAndNotRetried() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(UNMUTE)
        button.late = true
        button.onScreen = true
        assertEquals(FAILED, both.onMuteChanged().lifted?.result)
        assertEquals(emptySet<String>(), both.waiting)
        assertNull(both.onMuteChanged().lifted)
        assertEquals(listOf(true, false), button.clicks)
    }

    @Test
    fun releaseForgetsTheWaitingUnmute() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.onCommand(UNMUTE)
        both.release()
        assertEquals(emptySet<String>(), both.waiting)
    }

    @Test
    fun stoppingListeningDuringTheCallDoesNotStartAWait() {
        both.onCommand(MUTE)
        button.onScreen = false
        both.release(callOver = false)
        assertEquals(emptySet<String>(), both.waiting)
    }
}
