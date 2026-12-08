package app.swipemute

import android.media.AudioDeviceInfo
import app.swipemute.AudioEvent.Companion.SCO_STATE
import app.swipemute.AudioEvent.Companion.VOLUME_CHANGED
import app.swipemute.Gesture.DOWN
import app.swipemute.Gesture.UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureRecognizerTest {

    private companion object {
        const val WALL = 1_764_936_000_000L
    }

    private val recognizer = GestureRecognizer()

    // The wall clock is far from the monotonic one, so a recognizer reading the wrong field fails the tests.
    private fun volume(time: Long, stream: Int, previous: Int, value: Int, mode: Int = 3) =
        AudioEvent(WALL - time, VOLUME_CHANGED, streamType = stream, previous = previous, value = value, mode = mode, elapsedMillis = time)

    private fun sco(time: Long, replay: Boolean = false) =
        AudioEvent(WALL - time, SCO_STATE, scoState = 1, scoPrevious = 0, mode = 3, replay = replay, elapsedMillis = time)

    private fun GestureRecognizer.feed(vararg events: AudioEvent) = events.mapNotNull(::onEvent)

    private fun feed(vararg events: AudioEvent) = recognizer.feed(*events)

    /** Puts the recognizer in a call that started long ago, so the settle window is over. */
    private fun inCall() = feed(volume(0, 8, 16, 11))

    @Test
    fun singleStepDownAndUp() {
        inCall()
        assertEquals(listOf(DOWN, UP), feed(volume(10_000, 0, 10, 9), volume(20_000, 0, 9, 10)))
    }

    @Test
    fun burstOfLinkedStreamsIsOneGesture() {
        inCall()
        // Recorded 2026-12-05 11:47:54 and 11:47:55, screen off: two swipes one second apart.
        val gestures = feed(
            volume(10_000, 8, 11, 10), volume(10_009, 6, 10, 9), volume(10_011, 0, 10, 9),
            volume(11_018, 8, 10, 11), volume(11_024, 6, 9, 10), volume(11_026, 0, 9, 10),
        )
        assertEquals(listOf(DOWN, UP), gestures)
    }

    @Test
    fun onlyTheBluetoothStreamAsOnOlderAndroid() {
        inCall()
        assertEquals(listOf(DOWN), feed(volume(10_000, 6, 10, 9)))
    }

    @Test
    fun jumpFromTheEarbudsResetIsIgnored() {
        inCall()
        assertEquals(emptyList<Gesture>(), feed(volume(10_000, 6, 7, 14), volume(10_002, 0, 7, 14)))
    }

    @Test
    fun stepRightAfterEnteringCallModeIsIgnored() {
        // Recorded 2026-12-05 11:46:06: the call audio opens and the earbuds move the volume by one step.
        feed(volume(0, 8, 14, 1, mode = 0))
        val gestures = feed(
            volume(60_000, 10, 10, 15), volume(60_005, 8, 16, 11),
            volume(60_010, 6, 9, 10), volume(60_020, 0, 9, 10),
        )
        assertEquals(emptyList<Gesture>(), gestures)
        assertEquals(listOf(DOWN), feed(volume(70_000, 0, 10, 9)))
    }

    @Test
    fun stepRightAfterScoOpensIsIgnored() {
        inCall()
        feed(sco(10_000))
        assertEquals(emptyList<Gesture>(), feed(volume(10_500, 0, 9, 10)))
        assertEquals(listOf(UP), feed(volume(12_000, 0, 10, 11)))
    }

    @Test
    fun replayedScoStateDoesNotOpenTheWindow() {
        inCall()
        feed(sco(10_000, replay = true))
        assertEquals(listOf(UP), feed(volume(10_500, 0, 9, 10)))
    }

    @Test
    fun firstSwipeCountsWhenTheCallStartedWithoutABroadcast() {
        // The earbuds kept the same volume when the call audio opened, so only the mode listener saw the start.
        recognizer.onModeChanged(0, 3)
        assertEquals(listOf(DOWN), feed(volume(120_000, 6, 10, 9), volume(120_002, 0, 10, 9)))
    }

    @Test
    fun callEndWithoutBroadcastRearmsTheWindowForTheNextCall() {
        inCall()
        recognizer.onModeChanged(50_000, 0)
        recognizer.onModeChanged(60_000, 3)
        assertEquals(emptyList<Gesture>(), feed(volume(60_010, 6, 9, 10), volume(60_012, 0, 9, 10)))
    }

    @Test
    fun replayAsFirstEventInACallDoesNotOpenTheWindow() {
        // Android restarted the service mid-call: the sticky SCO state is replayed on registration.
        feed(sco(10_000, replay = true))
        assertEquals(listOf(UP), feed(volume(10_500, 0, 9, 10)))
    }

    @Test
    fun eventExactlyAtTheEndOfTheSettleWindowCounts() {
        inCall()
        feed(sco(10_000))
        assertEquals(listOf(UP), feed(volume(11_500, 0, 9, 10)))
    }

    @Test
    fun linkedStreamsDelayedByAStalledMainThreadStillCountOnce() {
        inCall()
        assertEquals(listOf(DOWN), feed(volume(10_000, 6, 10, 9), volume(10_300, 0, 10, 9)))
    }

    @Test
    fun samePairAfterTheDuplicateWindowCountsAgain() {
        inCall()
        assertEquals(listOf(DOWN, DOWN), feed(volume(10_000, 0, 10, 9), volume(11_000, 0, 10, 9)))
    }

    @Test
    fun restartMidCallWithoutReplaySparesTheFirstSwipe() {
        recognizer.seedMode(3)
        assertEquals(listOf(DOWN), feed(volume(10_000, 6, 10, 9), volume(10_002, 0, 10, 9)))
    }

    @Test
    fun lateModeCallbackForTheCurrentCallKeepsTheWindowClosed() {
        inCall()
        recognizer.onModeChanged(10_000, 3)
        assertEquals(listOf(DOWN), feed(volume(10_500, 0, 10, 9)))
    }

    @Test
    fun replayAfterTheCallEndedDoesNotReopenTheWindow() {
        inCall()
        recognizer.onModeChanged(10_000, 0)
        feed(sco(20_000, replay = true))
        assertEquals(listOf(UP), feed(volume(20_500, 0, 9, 10)))
    }

    @Test
    fun linkedCopyOfASuppressedChangeIsSuppressedToo() {
        inCall()
        feed(sco(10_000))
        assertEquals(emptyList<Gesture>(), feed(volume(11_499, 6, 9, 10), volume(11_520, 0, 9, 10)))
    }

    @Test
    fun movingFromAPhoneCallToAMeetingReopensTheWindow() {
        val recognizer = GestureRecognizer(includePhoneCalls = true)
        recognizer.feed(volume(0, 8, 1, 2, mode = 2))
        recognizer.onModeChanged(60_000, 3)
        assertEquals(emptyList<Gesture>(), recognizer.feed(volume(60_010, 0, 9, 10)))
    }

    @Test
    fun normalModeIsIgnored() {
        assertEquals(emptyList<Gesture>(), feed(volume(10_000, 0, 10, 9, mode = 0)))
    }

    @Test
    fun phoneCallModeOnlyWhenEnabled() {
        val events = arrayOf(volume(0, 8, 1, 2, mode = 2), volume(10_000, 0, 10, 9, mode = 2))
        assertEquals(emptyList<Gesture>(), feed(*events))
        assertEquals(listOf(DOWN), GestureRecognizer(includePhoneCalls = true).feed(*events))
    }

    @Test
    fun foreignStreamsAreIgnored() {
        inCall()
        val gestures = feed(volume(10_000, 3, 5, 4), volume(20_000, 8, 11, 10), volume(30_000, 10, 10, 11))
        assertEquals(emptyList<Gesture>(), gestures)
    }

    @Test
    fun eventsWithMissingExtrasAreIgnored() {
        inCall()
        val gestures = feed(AudioEvent(WALL, VOLUME_CHANGED, streamType = 0, value = 9, mode = 3, elapsedMillis = 10_000))
        assertEquals(emptyList<Gesture>(), gestures)
    }

    private fun scoClosed(mode: Int, replay: Boolean = false) =
        AudioEvent(WALL, SCO_STATE, scoState = 0, scoPrevious = 1, mode = mode, replay = replay, elapsedMillis = 0)

    @Test
    fun scoClosingAfterTheCallEndsIt() {
        recognizer.onModeChanged(0, 3)
        recognizer.onEvent(scoClosed(mode = 0))
        assertTrue(recognizer.endsCall(scoClosed(mode = 0)))
    }

    @Test
    fun scoClosingWithoutACallEndsNothing() {
        recognizer.onEvent(scoClosed(mode = 0))
        assertFalse(recognizer.endsCall(scoClosed(mode = 0)))
    }

    @Test
    fun scoClosingMidCallDoesNotEndIt() {
        // Earbuds taken out, or the audio moved to the speaker: the meeting goes on.
        assertFalse(recognizer.endsCall(scoClosed(mode = 3)))
    }

    @Test
    fun replayedScoStateAtStartDoesNotEndACall() {
        assertFalse(recognizer.endsCall(scoClosed(mode = 0, replay = true)))
    }

    @Test
    fun leavingTheMeetingForNormalEndsTheCall() {
        assertFalse(recognizer.onModeChanged(0, 3))
        assertTrue(recognizer.onModeChanged(10, 0))
        // A ringtone that stops is not a call ending.
        assertFalse(recognizer.onModeChanged(20, 1))
        assertFalse(recognizer.onModeChanged(30, 0))
    }

    @Test
    fun phoneCallTakenDuringAMeetingDoesNotEndIt() {
        recognizer.onModeChanged(0, 3)
        recognizer.onModeChanged(10, 2)
        assertFalse(recognizer.onModeChanged(20, 0))
        assertFalse(recognizer.onModeChanged(30, 3))
    }

    @Test
    fun volumeKeyJustBeforeTheBurstMarksItAsThePhoneKey() {
        inCall()
        // Recorded 2026-12-07 17:31:36: one press of the phone's volume up, the same three broadcasts as a swipe.
        recognizer.onVolumeKey(10_000, UP)
        assertEquals(listOf(UP), feed(volume(10_040, 8, 15, 16), volume(10_042, 6, 13, 14), volume(10_043, 0, 13, 14)))
        assertTrue(recognizer.fromPhoneKey(10_042, UP))
    }

    @Test
    fun swipeWithoutAnyKeyIsNotThePhoneKey() {
        inCall()
        assertEquals(listOf(DOWN), feed(volume(10_000, 6, 10, 9)))
        assertFalse(recognizer.fromPhoneKey(10_000, DOWN))
    }

    @Test
    fun swipeWellAfterAKeyIsASwipe() {
        recognizer.onVolumeKey(10_000, DOWN)
        assertTrue(recognizer.fromPhoneKey(10_500, DOWN))
        assertFalse(recognizer.fromPhoneKey(10_501, DOWN))
    }

    @Test
    fun keyAfterTheBurstDoesNotReachBack() {
        recognizer.onVolumeKey(10_100, UP)
        assertFalse(recognizer.fromPhoneKey(10_000, UP))
    }

    @Test
    fun swipeAgainstTheKeyIsASwipe() {
        // Volume up held at the top changes nothing; a swipe down right after it is the user's.
        recognizer.onVolumeKey(10_000, UP)
        assertFalse(recognizer.fromPhoneKey(10_100, DOWN))
    }

    @Test
    fun heldKeyKeepsEveryRepeatMarked() {
        // Synthetic spacing: each repeat renews the window, so a burst long after the first press still counts.
        recognizer.onVolumeKey(10_000, UP)
        recognizer.onVolumeKey(10_400, UP)
        recognizer.onVolumeKey(10_800, UP)
        assertTrue(recognizer.fromPhoneKey(11_200, UP))
    }

    @Test
    fun aSwipeCountsOnlyWithTheCallOnEarbuds() {
        fun judge(type: Int?) = recognizer.judge(10_000, UP) { type }
        // Meet on the FreeBuds Pro 4, 2026-12-08: dumpsys audio showed the communication device as bt_sco.
        assertEquals(Verdict.SWIPE, judge(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(Verdict.SWIPE, judge(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals(Verdict.NOT_EARBUDS, judge(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals(Verdict.NOT_EARBUDS, judge(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(Verdict.NOT_EARBUDS, judge(AudioDeviceInfo.TYPE_BLE_SPEAKER))
        // Outside a call the media route, A2DP, is not a call on earbuds.
        assertEquals(Verdict.NOT_EARBUDS, judge(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals(Verdict.NOT_EARBUDS, judge(null))
    }

    @Test
    fun aPhoneKeyIsJudgedWithoutReadingTheRoute() {
        recognizer.onVolumeKey(10_000, UP)
        assertEquals(Verdict.PHONE_KEY, recognizer.judge(10_042, UP) { error("route read for a phone key") })
    }
}
