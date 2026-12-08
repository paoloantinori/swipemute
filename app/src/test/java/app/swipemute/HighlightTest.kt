package app.swipemute

import app.swipemute.Highlight.CALL_ENDED
import app.swipemute.Highlight.CALL_STARTED
import app.swipemute.Highlight.LIFT_FAILED
import app.swipemute.Highlight.LISTENING_REFUSED
import app.swipemute.Highlight.LISTENING_STARTED
import app.swipemute.Highlight.LISTENING_STOPPED
import app.swipemute.Highlight.MUTED
import app.swipemute.Highlight.MUTE_LIFTED
import app.swipemute.Highlight.STILL_MUTED
import app.swipemute.Highlight.UNMUTED_LATER
import app.swipemute.Highlight.FAILED
import app.swipemute.Highlight.UNMUTED
import org.junit.Assert.assertEquals
import org.junit.Test

class HighlightTest {

    private fun highlights(vararg lines: String) = Highlight.fromLog(lines.toList()).map { it.highlight }

    @Test
    fun meetCallRecordedOn20261206() {
        val entries = Highlight.fromLog(
            listOf(
                "09:02:05.488 service started",
                "09:02:05.898 sco 1>0 (replay) mode=0",
                "09:03:36.562 mode 3",
                "09:03:37.998 mic changed muted=false",
                "09:04:01.347 volume t=8 p=11 v=10 mode=3",
                "09:04:01.367 gesture DOWN",
                "09:04:01.367 mic MUTED",
                "09:04:14.002 gesture DOWN",
                "09:04:14.002 mic UNCHANGED",
                "09:05:20.868 gesture UP",
                "09:05:20.868 mic UNMUTED",
                "09:15:33.154 mode 0",
                "09:15:33.280 mic released UNCHANGED",
            )
        )
        assertEquals(
            listOf(
                Highlight.Entry("09:02:05", LISTENING_STARTED),
                Highlight.Entry("09:03:36", CALL_STARTED),
                Highlight.Entry("09:04:01", MUTED),
                Highlight.Entry("09:05:20", UNMUTED),
                Highlight.Entry("09:15:33", CALL_ENDED),
            ),
            entries,
        )
    }

    @Test
    fun everyLineTheServiceWritesIsReadBack() {
        val t = "10:00:00.000"
        val lines = listOf(
            LogLine.service(t, LogLine.Service.STARTED),
            LogLine.mode(t, 3),
            LogLine.gesture(t, Gesture.DOWN),
            LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.MUTED)),
            LogLine.micChanged(t, true),
            LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.UNCHANGED)),
            LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.UNMUTED)),
            LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.FAILED)),
            LogLine.command(t, Command.TOGGLE, Source.TAP),
            LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.FAILED), Source.TAP),
            LogLine.mode(t, 0),
            LogLine.released(t, MuteCoordinator.Outcome(MuteCoordinator.Result.UNMUTED)),
            LogLine.released(t, MuteCoordinator.Outcome(MuteCoordinator.Result.FAILED)),
            LogLine.service(t, LogLine.Service.STOPPED),
            LogLine.service(t, LogLine.Service.RESTARTED),
            LogLine.refused(t, "ForegroundServiceStartNotAllowedException"),
            // Diagnostics for the phone test: in the raw log only.
            LogLine.buttonSearches(t, 42),
            LogLine.muteError(t, "IllegalStateException"),
            LogLine.phoneKey(t, Gesture.DOWN),
            LogLine.notEarbuds(t, Gesture.UP),
        )
        assertEquals(
            listOf(
                LISTENING_STARTED, CALL_STARTED, MUTED, UNMUTED, FAILED, FAILED, CALL_ENDED,
                MUTE_LIFTED, LIFT_FAILED, LISTENING_STOPPED, LISTENING_STARTED, LISTENING_REFUSED,
            ),
            Highlight.fromLog(lines).map { it.highlight },
        )
    }

    @Test
    fun meetingMovedToAPhoneCallEndsTheCall() {
        assertEquals(listOf(CALL_STARTED, CALL_ENDED), highlights("10:00:00.000 mode 3", "10:00:05.000 mode 2"))
    }

    @Test
    fun listeningStartedMidCallShowsTheCall() {
        assertEquals(
            listOf(LISTENING_STARTED, CALL_STARTED, MUTED, CALL_ENDED),
            highlights("10:00:00.000 service started", "10:00:00.000 mode 3", "10:00:05.000 mic MUTED", "10:01:00.000 mode 0"),
        )
    }

    @Test
    fun callCutShortByStoppingDoesNotHideTheNextOne() {
        assertEquals(
            listOf(CALL_STARTED, LISTENING_STOPPED, LISTENING_STARTED, CALL_STARTED),
            highlights(
                "10:00:00.000 mode 3", "10:00:05.000 service stopped",
                "11:00:00.000 service started", "11:00:00.000 mode 0", "11:05:00.000 mode 3",
            ),
        )
    }

    @Test
    fun releasedMuteIsShownOnlyWhenItChangedSomething() {
        assertEquals(
            listOf(MUTE_LIFTED, LIFT_FAILED),
            highlights("10:00:00.000 mic released UNMUTED", "10:00:01.000 mic released FAILED", "10:00:02.000 mic released UNCHANGED"),
        )
    }

    @Test
    fun phoneCallsAndRingtonesAreNotCalls() {
        assertEquals(emptyList<Highlight>(), highlights("10:00:00.000 mode 1", "10:00:05.000 mode 2", "10:01:00.000 mode 0"))
    }

    @Test
    fun movingFromAPhoneCallToAMeetingStartsACall() {
        assertEquals(listOf(CALL_STARTED, CALL_ENDED), highlights("10:00:00.000 mode 2", "10:00:05.000 mode 3", "10:01:00.000 mode 0"))
    }

    @Test
    fun serviceLifecycle() {
        assertEquals(
            listOf(LISTENING_STARTED, LISTENING_STOPPED, LISTENING_STARTED, LISTENING_REFUSED),
            highlights(
                "10:00:00.000 service started",
                "10:00:01.000 service stopped",
                "10:00:02.000 service restarted",
                "10:00:03.000 service refused: ForegroundServiceStartNotAllowedException",
            ),
        )
    }

    @Test
    fun failedSwipeIsShown() {
        assertEquals(listOf(FAILED), highlights("10:00:00.000 gesture UP", "10:00:00.000 mic FAILED"))
    }

    @Test
    fun shortAndUnknownLinesAreSkipped() {
        assertEquals(emptyList<Highlight>(), highlights("", "10:00:00.000", "10:00:00.000 something else", "10:00:00.000 mic"))
    }

    @Test
    fun tapOnTheBubbleIsToldApartFromASwipe() {
        val entries = Highlight.fromLog(
            listOf(
                "10:00:00.000 mode 3",
                "10:00:01.000 command TOGGLE tap",
                "10:00:01.000 mic MUTED tap",
                "10:00:02.000 gesture UP",
                "10:00:02.000 mic UNMUTED",
                "10:00:03.000 command TOGGLE tap",
                "10:00:03.000 mic FAILED tap",
            )
        )
        assertEquals(listOf(CALL_STARTED, MUTED, UNMUTED, FAILED), entries.map { it.highlight })
        assertEquals(listOf(Source.SWIPE, Source.TAP, Source.SWIPE, Source.TAP), entries.map { it.source })
    }

    @Test
    fun sourceRoundTripsThroughTheLogBuilders() {
        val t = "10:00:00.000"
        for (source in Source.entries) {
            val entries = Highlight.fromLog(listOf(LogLine.mode(t, 3), LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.MUTED), source)))
            assertEquals(source, entries.last().source)
        }
    }

    @Test
    fun unmuteThatLeavesTheMeetingMutedReadsStillMuted() {
        val t = "10:00:00.000"
        val outcome = MuteCoordinator.Outcome(MuteCoordinator.Result.UNMUTED, listOf("api"), setOf("button"))
        assertEquals("$t mic UNMUTED api pending=button tap", LogLine.mic(t, outcome, Source.TAP))
        val entries = Highlight.fromLog(listOf(LogLine.mode(t, 3), LogLine.mic(t, outcome, Source.TAP), LogLine.released(t, outcome)))
        // The system mute was lifted, but the others in the meeting still hear nothing.
        assertEquals(listOf(CALL_STARTED, STILL_MUTED, MUTE_LIFTED), entries.map { it.highlight })
        assertEquals(Source.TAP, entries[1].source)
    }

    @Test
    fun waitingUnmuteDoneLaterIsShownWithTheButton() {
        val t = "10:00:00.000"
        val waiting = MuteCoordinator.Outcome(MuteCoordinator.Result.UNAVAILABLE, pending = setOf(MEET))
        val later = MuteCoordinator.Outcome(MuteCoordinator.Result.UNMUTED, listOf(MEET))
        val entries = Highlight.fromLog(listOf(LogLine.mode(t, 3), LogLine.mic(t, waiting), LogLine.liftedLater(t, later)))
        assertEquals(listOf(CALL_STARTED, STILL_MUTED, UNMUTED_LATER), entries.map { it.highlight })
        // A pending button is not one that acted.
        assertEquals(listOf(false, false, true), entries.map { it.viaButton })
        assertEquals(LIFT_FAILED, highlights(LogLine.liftedLater(t, later.copy(result = MuteCoordinator.Result.FAILED))).single())
    }

    @Test
    fun refusedUnmuteIsShownAsFailedEvenWithAMeetingMuteOutOfReach() {
        val outcome = MuteCoordinator.Outcome(MuteCoordinator.Result.FAILED, listOf("api"), setOf(MEET))
        assertEquals(FAILED, highlights(LogLine.mic("10:00:00.000", outcome)).single())
    }

    private companion object {
        const val MEET = "button:com.google.android.apps.tachyon"
    }

    @Test
    fun muteSaysWhetherTheMeetingButtonDidIt() {
        val t = "10:00:00.000"
        val lines = listOf(MEET, "api", "$MEET,api").map { LogLine.mic(t, MuteCoordinator.Outcome(MuteCoordinator.Result.MUTED, it.split(','))) }
        assertEquals(listOf(true, false, true), Highlight.fromLog(lines).map { it.viaButton })
    }
}
