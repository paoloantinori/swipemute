package app.swipemute

import android.app.NotificationManager
import android.media.AudioManager

/** The notice that a mute in the meeting is still on, and the action whose meeting a tap opens. */
data class Notice(val kind: Kind, val actionId: String) {
    enum class Kind {
        /** An unmute waits for the meeting to be back on screen. */
        WAITING,
        /** An unmute waits, but the accessibility service is off, so opening the meeting cannot unmute it. */
        UNREACHABLE,
        /** The unmute was tried when the meeting came back and did not take. */
        LIFT_FAILED,
        /** Listening stopped during the call while the meeting's own mute was out of reach: nothing will lift it. */
        STOPPED,
    }

    companion object {
        /**
         * A waiting unmute comes first; [stopped] is the mute out of reach when listening stopped mid-call. Null when
         * there is nothing to tell.
         */
        fun pick(waiting: String?, serviceOn: Boolean, liftFailed: String?, stopped: String? = null) = when {
            waiting != null -> Notice(if (serviceOn) Kind.WAITING else Kind.UNREACHABLE, waiting)
            stopped != null -> Notice(Kind.STOPPED, stopped)
            liftFailed != null -> Notice(Kind.LIFT_FAILED, liftFailed)
            else -> null
        }

        /**
         * Whether the app vibrates for a new notice itself: Android plays no notification vibration while the audio mode
         * is a call, a meeting's included (isInCall, in NotificationAttentionHelper or on Android 12 and 13 in
         * NotificationManagerService). Only where the notice would have vibrated otherwise: notifications allowed, the
         * channel alerting and vibrating, and Do Not Disturb letting it through. Ringer and vibration settings are left
         * to the vibration itself, which is a notification vibration.
         */
        fun vibratesForCall(mode: Int, notificationsOn: Boolean, importance: Int, channelVibrates: Boolean, dndLetsThrough: Boolean) =
            (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) &&
                notificationsOn && importance >= NotificationManager.IMPORTANCE_DEFAULT && channelVibrates && dndLetsThrough
    }
}
