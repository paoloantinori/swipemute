package app.swipemute

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_LOW
import android.media.AudioManager.MODE_IN_CALL
import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import android.media.AudioManager.MODE_RINGTONE
import app.swipemute.Notice.Kind.LIFT_FAILED
import app.swipemute.Notice.Kind.STOPPED
import app.swipemute.Notice.Kind.UNREACHABLE
import app.swipemute.Notice.Kind.WAITING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeTest {

    @Test
    fun waitingUnmutePromisesTheUnmuteOnlyWithTheServiceOn() {
        assertEquals(Notice(WAITING, "button:meet"), Notice.pick("button:meet", serviceOn = true, liftFailed = null))
        assertEquals(Notice(UNREACHABLE, "button:meet"), Notice.pick("button:meet", serviceOn = false, liftFailed = null))
    }

    @Test
    fun failedLiftOpensTheMeetingThatFailed() {
        assertEquals(Notice(LIFT_FAILED, "button:teams"), Notice.pick(null, serviceOn = true, liftFailed = "button:teams"))
    }

    @Test
    fun aNewWaitComesBeforeAnOldFailure() {
        assertEquals(Notice(WAITING, "button:meet"), Notice.pick("button:meet", serviceOn = true, liftFailed = "button:teams"))
    }

    @Test
    fun nothingToTell() {
        assertNull(Notice.pick(null, serviceOn = true, liftFailed = null))
    }

    @Test
    fun stopMidCallWithTheMeetingStillMutedIsTold() {
        // Phone test 2026-12-07 17:22:35: stopped from SwipeMute's screen, Meet's button out of reach.
        assertEquals(Notice(STOPPED, "button:meet"), Notice.pick(null, serviceOn = true, liftFailed = null, stopped = "button:meet"))
        // The stop's release clears any wait; an older failure on another meeting is the lesser news.
        assertEquals(Notice(STOPPED, "button:meet"), Notice.pick(null, serviceOn = true, liftFailed = "button:teams", stopped = "button:meet"))
    }

    @Test
    fun theAppVibratesOnlyInACallWhereTheNoticeWouldHave() {
        fun vibrates(mode: Int = MODE_IN_COMMUNICATION, on: Boolean = true, importance: Int = IMPORTANCE_DEFAULT,
                     channelVibrates: Boolean = true, dnd: Boolean = true) =
            Notice.vibratesForCall(mode, on, importance, channelVibrates, dnd)
        assertTrue(vibrates())
        assertTrue(vibrates(mode = MODE_IN_CALL))
        // Outside a call the notice vibrates by itself.
        assertFalse(vibrates(mode = MODE_NORMAL))
        assertFalse(vibrates(mode = MODE_RINGTONE))
        assertFalse(vibrates(on = false))
        assertFalse(vibrates(importance = IMPORTANCE_LOW))
        assertFalse(vibrates(channelVibrates = false))
        assertFalse(vibrates(dnd = false))
    }
}
