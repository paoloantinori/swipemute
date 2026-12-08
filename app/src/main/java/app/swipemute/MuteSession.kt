package app.swipemute

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** What the listening service asks of the microphone mute. Reached only through [MuteSession.post]. */
interface MuteOps {
    /** One command line and one mic line with the outcome, both written here so the log keeps its order. */
    fun command(command: Command, time: String, source: Source)

    /**
     * A mute changed outside a command: the system broadcast, logged every time because each one is a real
     * change of the system flag, or the meeting's screen, logged only when the shown state changes.
     */
    fun micChanged(logAlways: Boolean)

    /** Takes back the app's mutes: at call end, when listening stops, at start after a dead process. */
    fun release(refresh: Boolean = true, callOver: Boolean = true)

    /** Writes how many times the meeting's window was searched since the last count, if any. */
    fun countSearches()

    /** One notify per real change: a swipe and the broadcast it causes both land here. */
    fun showMuteState()
}

/**
 * The mute coordinator and the notices about it, on one thread of their own: pressing a meeting's button
 * reads other apps' windows and waits for the label, which must not freeze the bubble or the broadcasts. One
 * thread keeps the commands in order and the coordinator free of locks; the operations exist only inside
 * [post], so the main thread cannot call them by mistake. The thread is the process's, shared by every
 * session: a session that is still finishing and the next one never run at the same time.
 */
class MuteSession(
    private val context: Context,
    private val notifications: NotificationManager,
    private val micMuted: MutableStateFlow<Boolean>,
    private val stateNotification: (Boolean) -> Notification,
    private val openApp: PendingIntent,
) {
    private val ops: MuteOps = Ops()
    // Set when listening stops: work still queued updates the mute but posts no notification any more.
    @Volatile private var closing = false
    // The notice on screen; the stop leaves a STOPPED one in place. Mute thread only.
    private var noticeShown: Notice? = null
    private val screenChangePending = AtomicBoolean()

    fun post(work: MuteOps.() -> Unit) = thread.execute(guarded { ops.work() })

    /**
     * The meeting's screen changed. Coalesced: while one read is queued, more changes add nothing, so a slow
     * window search cannot pile reads up in front of a swipe. Cleared before the read, so a change during it counts.
     */
    fun meetingScreenChanged() {
        if (screenChangePending.compareAndSet(false, true)) post {
            screenChangePending.set(false)
            micChanged(logAlways = false)
        }
    }

    /** Clears a notice an earlier session left, after that session's queued work, which may still post one. */
    fun clearNotice() = post { notifications.cancel(NOTICE_ID) }

    /** From now on queued work still changes the mute but posts no notification: listening is ending. */
    fun close() {
        closing = true
    }

    /**
     * Ends the session after what is already queued, then runs [last] there, so its log line follows the release.
     * Never waits: a window search may ask this app's own screen, which the main thread answers. The thread is
     * shared, so a next session's work still runs after this one's.
     */
    fun stop(last: () -> Unit) {
        close()
        post {
            // Notices of a session that is gone, the listening one included in case a late task posted it again.
            guarded(last).run()
            if (noticeShown?.kind != Notice.Kind.STOPPED) notifications.cancel(NOTICE_ID)
            notifications.cancel(STATE_ID)
        }
    }

    private fun guarded(work: () -> Unit) = Runnable {
        // The executor would swallow an exception: put it in the log, where the phone test looks.
        try {
            work()
        } catch (e: Throwable) {
            EventLog.append(context, LogLine.muteError(AudioEvent.now(), e.javaClass.simpleName))
            // An Error leaves the coordinator in an unknown state: crash on the main thread, where it is not swallowed,
            // so the restart reloads the claims from disk.
            if (e is Error) Handler(Looper.getMainLooper()).post { throw e }
        }
    }

    private inner class Ops : MuteOps {
        // Lazy because the prefs need the base context; first touched on this thread, not on a swipe.
        // The meeting's own button first, so everyone sees the mute; the system mute when the button is out of reach.
        private val finder by lazy { AccessibilityButtonFinder(context) }
        private val buttons by lazy { ButtonMuteAction.forApps(MeetingApps.load(context), finder) }
        private val audio by lazy { context.getSystemService(AudioManager::class.java) }
        private val vibrator by lazy { context.getSystemService(Vibrator::class.java) }
        private val mute by lazy {
            MuteCoordinator(buttons + ApiMuteAction(audio), PrefsClaimStore(context))
        }

        // The action whose deferred unmute was refused: its meeting stays muted, so the user is told while the app holds it.
        private var liftFailed: String? = null
        private var liftFailedAt = 0L
        // The meeting's mute left out of reach when listening stopped mid-call: nothing will lift it any more.
        private var stopped: String? = null

        override fun command(command: Command, time: String, source: Source) {
            EventLog.append(context, LogLine.command(time, command, source))
            EventLog.append(context, LogLine.mic(time, mute.onCommand(command), source))
            liftFailed = null
            showMuteState()
            showNotice()
        }

        override fun countSearches() {
            finder.takeSearches().takeIf { it > 0 }?.let { EventLog.append(context, LogLine.buttonSearches(AudioEvent.now(), it)) }
        }

        override fun release(refresh: Boolean, callOver: Boolean) {
            val outcome = mute.release(callOver)
            liftFailed = null
            if (closing && !callOver) stopped = outcome?.pending?.firstOrNull()
            showNotice()
            if (outcome == null) return
            EventLog.append(context, LogLine.released(AudioEvent.now(), outcome))
            if (refresh) showMuteState()
        }

        override fun micChanged(logAlways: Boolean) {
            val (muted, lifted) = mute.onMuteChanged()
            val time = AudioEvent.now()
            lifted?.let { EventLog.append(context, LogLine.liftedLater(time, it)) }
            if (lifted?.result == MuteCoordinator.Result.FAILED) {
                liftFailed = lifted.acted.firstOrNull()
                liftFailedAt = SystemClock.elapsedRealtime()
                // A late label also reads as a failure: look again after a while before alarming the user.
                thread.schedule(guarded(::showNotice), FAILED_GRACE_MILLIS, TimeUnit.MILLISECONDS)
            }
            // The failed mute is gone once the app no longer holds it: lifted by hand in the meeting, or read open late.
            if (liftFailed?.let(mute::holds) == false) liftFailed = null
            // A closing session's shown state is the next session's now: only a real broadcast is logged.
            if (logAlways || (!closing && muted != micMuted.value)) EventLog.append(context, LogLine.micChanged(time, muted))
            show(muted)
            showNotice()
        }

        override fun showMuteState() = show(mute.isMuted())

        private fun show(muted: Boolean) {
            // The listening notification went with the service: posting it again would leave an orphan.
            if (closing || muted == micMuted.value) return
            micMuted.value = muted
            notifications.notify(STATE_ID, stateNotification(muted))
        }

        /** Tells the user a mute in the meeting is still on: while an unmute waits for the meeting, or after it failed. */
        private fun showNotice() {
            // A closing session tells only what outlives it; the stop clears the rest.
            if (closing && stopped == null) return
            val failed = liftFailed?.takeIf { SystemClock.elapsedRealtime() - liftFailedAt >= FAILED_GRACE_MILLIS }
            val notice = Notice.pick(mute.waiting.firstOrNull(), MeetButtonService.instance.value != null, failed, stopped)
            if (notice == noticeShown) return
            noticeShown = notice
            if (notice == null) return notifications.cancel(NOTICE_ID)
            val (kind, actionId) = notice
            // Read before the post, which Android checks against the mode it reads afterwards.
            val mode = audio.mode
            val (title, text) = when (kind) {
                Notice.Kind.WAITING -> R.string.waiting_title to R.string.waiting_text
                Notice.Kind.UNREACHABLE -> R.string.lift_failed_title to R.string.unreachable_text
                Notice.Kind.LIFT_FAILED -> R.string.lift_failed_title to R.string.lift_failed_text
                Notice.Kind.STOPPED -> R.string.waiting_title to R.string.stopped_text
            }
            notifications.notify(
                NOTICE_ID,
                Notification.Builder(context, NOTICE_CHANNEL)
                    .setSmallIcon(R.drawable.ic_mic_off)
                    .setContentTitle(context.getString(title))
                    .setContentText(context.getString(text))
                    .setStyle(Notification.BigTextStyle().bigText(context.getString(text)))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(openMeeting(actionId))
                    .build(),
            )
            if (vibratesForCall(mode)) @Suppress("DEPRECATION") vibrator.vibrate(VIBRATION, NOTIFICATION_VIBRATION)
        }

        /** In a call Android drops the notice's own vibration: the app vibrates where the notice would have. */
        private fun vibratesForCall(mode: Int): Boolean {
            val channel = notifications.getNotificationChannel(NOTICE_CHANNEL) ?: return false
            val filter = notifications.currentInterruptionFilter
            return Notice.vibratesForCall(
                mode,
                notifications.areNotificationsEnabled(),
                channel.importance,
                channel.shouldVibrate(),
                // Unknown counts as no Do Not Disturb.
                dndLetsThrough = filter <= NotificationManager.INTERRUPTION_FILTER_ALL || channel.canBypassDnd(),
            )
        }

        /** The meeting an unmute waits for, so a tap brings the button back on screen; this app when unknown. */
        private fun openMeeting(actionId: String): PendingIntent {
            val app = buttons.find { it.id == actionId }?.app ?: return openApp
            val launch = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return openApp
            return PendingIntent.getActivity(context, 1, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }

    companion object {
        /** The listening notification, shared with the service that starts it in the foreground. */
        const val STATE_ID = 1
        const val NOTICE_CHANNEL = "notice"
        /** The first notice channel, created without vibration (2026-12-06 build); deleted at start. */
        const val OLD_NOTICE_CHANNEL = "waiting"
        const val NOTICE_ID = 2
        private const val FAILED_GRACE_MILLIS = 1500L
        private val VIBRATION = VibrationEffect.createWaveform(longArrayOf(0, 200, 200, 200), -1)
        // A notification vibration, so the ringer on silent and the user's vibration settings apply as to the notice; the
        // audio form, because the vibration form needs Android 13.
        private val NOTIFICATION_VIBRATION = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()

        private val thread = ScheduledThreadPoolExecutor(1) { work -> Thread(work, "mute") }
    }
}
