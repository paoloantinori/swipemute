package app.swipemute

import android.media.AudioDeviceInfo
import android.media.AudioManager.MODE_IN_CALL
import android.media.AudioManager.MODE_IN_COMMUNICATION
import android.media.AudioManager.MODE_NORMAL
import android.media.AudioManager.SCO_AUDIO_STATE_CONNECTED
import android.media.AudioManager.SCO_AUDIO_STATE_DISCONNECTED
import android.media.AudioManager.STREAM_VOICE_CALL

enum class Gesture { DOWN, UP }

/** What happens to a recognized gesture. */
enum class Verdict { SWIPE, PHONE_KEY, NOT_EARBUDS }

/**
 * Turns the volume broadcasts of a call into swipe gestures: one step down is DOWN, one step up is UP.
 *
 * A swipe changes the call volume, which Android reports once per linked stream (8, 6, 0 within a few
 * milliseconds on Android 16), so streams 0 and 6 with the same values count once. When the call audio
 * opens, the earbuds reset the volume, sometimes by a single step, so nothing counts for [settleMillis]
 * after the audio mode enters a call or the Bluetooth SCO link opens. All times are monotonic.
 */
class GestureRecognizer(
    private val settleMillis: Long = 1500,
    private val duplicateMillis: Long = 1000,
    private val phoneKeyMillis: Long = 500,
    includePhoneCalls: Boolean = false,
) {
    private class Step(val previous: Int, val value: Int, val elapsedMillis: Long)
    private class Key(val direction: Gesture, val elapsedMillis: Long)

    private val callModes = if (includePhoneCalls) setOf(MODE_IN_COMMUNICATION, MODE_IN_CALL) else setOf(MODE_IN_COMMUNICATION)
    private var mode: Int? = null
    // Normal mode reached straight from a tracked call. A phone call taken during a meeting goes
    // IN_CALL then NORMAL then back to the meeting: that NORMAL must not lift the user's mute.
    private var normalAfterCall = false
    private var settledAt = Long.MIN_VALUE
    private var lastStep: Step? = null
    private var volumeKey: Key? = null

    /**
     * A volume key pressed on the phone, as the accessibility service sees it before Android changes the volume:
     * [direction] is the gesture the same change would read as. Each repeat of a held key counts as a press.
     */
    fun onVolumeKey(elapsedMillis: Long, direction: Gesture) {
        volumeKey = Key(direction, elapsedMillis)
    }

    /**
     * True when [gesture] at [elapsedMillis] is a phone volume key: Android reports the key and an earbud swipe
     * with the same broadcasts, so only a key in the same direction seen just before tells them apart.
     */
    fun fromPhoneKey(elapsedMillis: Long, gesture: Gesture) = volumeKey?.let {
        it.direction == gesture && elapsedMillis - it.elapsedMillis in 0..phoneKeyMillis
    } ?: false

    /**
     * Whether [gesture] is acted on. [deviceType] is the call's audio device type, read only when the phone's keys
     * do not explain the change.
     */
    fun judge(elapsedMillis: Long, gesture: Gesture, deviceType: () -> Int?) = when {
        fromPhoneKey(elapsedMillis, gesture) -> Verdict.PHONE_KEY
        deviceType() !in EARBUD_TYPES -> Verdict.NOT_EARBUDS
        else -> Verdict.SWIPE
    }

    /**
     * Mode changes as AudioManager reports them, so the window opens even when no broadcast comes with the change.
     * True when the change ends a call: Meet sends no SCO broadcast at call end, so the mode is the reliable signal.
     */
    fun onModeChanged(elapsedMillis: Long, mode: Int): Boolean {
        trackMode(elapsedMillis, mode, opensWindow = true)
        return normalAfterCall && mode == MODE_NORMAL
    }

    /**
     * True when a Bluetooth SCO link closes after the call is over. SCO also drops mid-call (earbuds out, audio
     * moved to the speaker), and registering replays the last state, so neither of those ends anything.
     */
    fun endsCall(event: AudioEvent) = event.action == AudioEvent.SCO_STATE && event.scoState == SCO_AUDIO_STATE_DISCONNECTED &&
        !event.replay && event.mode == MODE_NORMAL && normalAfterCall

    /** The mode when listening starts, possibly mid-call: it is not the moment the call started. */
    fun seedMode(mode: Int) = trackMode(0, mode, opensWindow = false)

    fun onEvent(event: AudioEvent): Gesture? {
        val time = event.elapsedMillis
        // A replayed sticky broadcast tells the current mode but is not the moment the call started.
        trackMode(time, event.mode, opensWindow = !event.replay)
        if (event.action == AudioEvent.SCO_STATE && event.scoState == SCO_AUDIO_STATE_CONNECTED && !event.replay) {
            settledAt = time + settleMillis
        }

        if (mode !in callModes || event.action != AudioEvent.VOLUME_CHANGED) return null
        if (event.streamType != STREAM_VOICE_CALL && event.streamType != STREAM_BLUETOOTH_SCO) return null
        val previous = event.previous ?: return null
        val value = event.value ?: return null
        // A repeat of the same pair needs a different step in between, so the window can be generous.
        val duplicate = lastStep?.let {
            it.previous == previous && it.value == value && time - it.elapsedMillis < duplicateMillis
        } ?: false
        lastStep = Step(previous, value, time)
        // Checked after recording the step, so the linked copy of a suppressed change is suppressed too.
        if (duplicate || time < settledAt) return null
        return when (value - previous) {
            -1 -> Gesture.DOWN
            1 -> Gesture.UP
            else -> null
        }
    }

    /** Entering a call mode, or moving between two of them, reroutes the audio and may reset the volume. */
    private fun trackMode(elapsedMillis: Long, newMode: Int, opensWindow: Boolean) {
        if (newMode in callModes && newMode != mode && opensWindow) settledAt = elapsedMillis + settleMillis
        if (newMode != mode) normalAfterCall = newMode == MODE_NORMAL && mode in callModes
        mode = newMode
    }

    private companion object {
        // Earbuds or a hearing aid: a swipe can only come from there, so this narrows when another app's change of
        // the call volume can pass for one.
        val EARBUD_TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)

        // Hidden in the SDK, unlike the other AudioManager values used here.
        const val STREAM_BLUETOOTH_SCO = 6
    }
}
