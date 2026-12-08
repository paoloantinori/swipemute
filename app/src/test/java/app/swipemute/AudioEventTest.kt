package app.swipemute

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class AudioEventTest {
    private val noon = 12 * 3600 * 1000L + 345

    @Test
    fun volumeLineShowsStreamPreviousAndNewValue() {
        val event = AudioEvent(noon, AudioEvent.VOLUME_CHANGED, streamType = 0, previous = 7, value = 6, mode = 3, elapsedMillis = 0)
        assertEquals("12:00:00.345 volume t=0 p=7 v=6 mode=3", event.toLine(ZoneOffset.UTC))
    }

    @Test
    fun scoLineShowsTransition() {
        val event = AudioEvent(noon, AudioEvent.SCO_STATE, scoPrevious = 0, scoState = 1, mode = 3, elapsedMillis = 0)
        assertEquals("12:00:00.345 sco 0>1 mode=3", event.toLine(ZoneOffset.UTC))
    }

    @Test
    fun replayedStickyStateIsMarked() {
        val event = AudioEvent(noon, AudioEvent.SCO_STATE, scoPrevious = 0, scoState = 1, mode = 3, replay = true, elapsedMillis = 0)
        assertEquals("12:00:00.345 sco 0>1 (replay) mode=3", event.toLine(ZoneOffset.UTC))
    }

    @Test
    fun missingExtrasShowAsQuestionMarks() {
        val event = AudioEvent(noon, AudioEvent.VOLUME_CHANGED, mode = 0, elapsedMillis = 0)
        assertEquals("12:00:00.345 volume t=? p=? v=? mode=0", event.toLine(ZoneOffset.UTC))
    }
}
