package app.swipemute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/** Foreground service that keeps the app alive in calls and records the audio broadcasts. */
class ListenerService : Service() {

    // Broadcasts and mode changes both arrive on the main thread, so the recognizer needs no locking.
    private val recognizer = GestureRecognizer()
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    // Brings back the open screen instead of stacking a second one.
    private fun mainScreen() = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    private val openApp by lazy { PendingIntent.getActivity(this, 0, mainScreen(), PendingIntent.FLAG_IMMUTABLE) }
    private val scope = MainScope()
    private val session by lazy {
        MuteSession(this, notifications, _micMuted, ::notification, openApp)
    }
    // Built on the first call that shows it, not at every start of listening.
    private var bubble: MicBubble? = null
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        val callEnded = recognizer.onModeChanged(SystemClock.elapsedRealtime(), mode)
        _inCall.value = LogLine.isCall(mode)
        // The permission may have changed since the screen last read it; the call is when the bubble needs it.
        if (_inCall.value) BubbleSettings.refresh(this)
        log(LogLine.mode(AudioEvent.now(), mode))
        // The mode is the call's end the meeting cost is counted on; the SCO end below may follow it.
        if (callEnded) {
            session.post { release() }
            // Its own post: a failing release must not move this call's count onto the next one.
            session.post { countSearches() }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            fun extra(name: String) = if (intent.hasExtra(name)) intent.getIntExtra(name, 0) else null
            val event = AudioEvent(
                timeMillis = System.currentTimeMillis(),
                elapsedMillis = SystemClock.elapsedRealtime(),
                action = intent.action ?: return,
                streamType = extra(AudioEvent.EXTRA_STREAM_TYPE),
                previous = extra(AudioEvent.EXTRA_PREVIOUS),
                value = extra(AudioEvent.EXTRA_VALUE),
                scoState = extra(AudioManager.EXTRA_SCO_AUDIO_STATE),
                scoPrevious = extra(AudioManager.EXTRA_SCO_AUDIO_PREVIOUS_STATE),
                mode = audio.mode,
                // The SCO state is sticky: registering replays the last one.
                replay = isInitialStickyBroadcast,
            )
            log(event.toLine())
            val time = AudioEvent.format(event.timeMillis)
            recognizer.onEvent(event)?.let { gesture ->
                when (recognizer.judge(event.elapsedMillis, gesture) { audio.communicationDevice?.type }) {
                    Verdict.PHONE_KEY -> log(LogLine.phoneKey(time, gesture))
                    Verdict.NOT_EARBUDS -> log(LogLine.notEarbuds(time, gesture))
                    Verdict.SWIPE -> {
                        log(LogLine.gesture(time, gesture))
                        apply(if (gesture == Gesture.DOWN) Command.MUTE else Command.UNMUTE, time, Source.SWIPE)
                    }
                }
            }
            if (recognizer.endsCall(event)) session.post { release() }
        }
    }

    // Sent on every effective change of the system mute, from any source; it carries no extras.
    private val muteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = session.post { micChanged(logAlways = true) }
    }

    override fun onCreate() {
        super.onCreate()
        EventLog.load(this)
        // A notice left by a process that died, or by a stop mid-call: this session holds the claims again, and a
        // swipe up lifts the mute or posts a new notice.
        session.clearNotice()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_listener), NotificationManager.IMPORTANCE_LOW)
        )
        // High importance pops it up; vibration is off by default on a channel, and a phone set to vibrate plays
        // no sound, so it is turned on to reach a user with the phone in a pocket. A channel cannot change once
        // created: the first one, without vibration, is replaced by a new id.
        notifications.deleteNotificationChannel(MuteSession.OLD_NOTICE_CHANNEL)
        notifications.createNotificationChannel(
            NotificationChannel(MuteSession.NOTICE_CHANNEL, getString(R.string.channel_waiting), NotificationManager.IMPORTANCE_HIGH)
                .apply { enableVibration(true) }
        )
        // The system mute alone, read at once: the full state needs the button and comes from the mute thread below.
        _micMuted.value = audio.isMicrophoneMute
        try {
            startForeground(MuteSession.STATE_ID, notification(_micMuted.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            // A restart from the background, or a revoked Bluetooth permission, is refused by Android.
            log(LogLine.refused(AudioEvent.now(), e.javaClass.simpleName))
            // A mute claimed by a process that died is still lifted: the mute thread needs no foreground state.
            if (audio.mode == AudioManager.MODE_NORMAL) session.post { release(refresh = false) }
            session.stop {}
            stopSelf()
            return
        }
        val filter = IntentFilter().apply {
            addAction(AudioEvent.VOLUME_CHANGED)
            addAction(AudioEvent.SCO_STATE)
        }
        // Not exported: broadcasts from the system still arrive, other apps cannot fake a volume change.
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            this, muteReceiver, IntentFilter(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        audio.addOnModeChangedListener(mainExecutor, modeListener)
        // The meeting's button changes without any system broadcast, for example when the user taps it.
        MeetButtonService.onChange = session::meetingScreenChanged
        // The listener reports changes only: a service restarted mid-call must still know it is in a call.
        recognizer.seedMode(audio.mode)
        _inCall.value = LogLine.isCall(audio.mode)
        _running.value = true
        BubbleSettings.refresh(this)
        scope.launch {
            combine(_inCall, _micMuted, BubbleSettings.enabled, BubbleSettings.allowed) { inCall, muted, enabled, allowed ->
                if (BubbleRules.visible(inCall, enabled, allowed)) muted else null
            }.collect { muted -> showBubble(muted) }
        }
        // Only a call needs the phone's keys: outside one, every key press would detour through this app for nothing.
        scope.launch { _inCall.collect { MeetButtonService.onVolumeKey = if (it) recognizer::onVolumeKey else null } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!_running.value) return START_NOT_STICKY
        // A null intent means Android restarted the service after killing the process.
        val state = if (intent == null) LogLine.Service.RESTARTED else LogLine.Service.STARTED
        val now = AudioEvent.now()
        log(LogLine.service(now, state))
        // The mode listener reports changes only: record the mode listening starts in, possibly mid-call.
        log(LogLine.mode(now, audio.mode))
        if (!startupDone) {
            startupDone = true
            // After the start lines, so the log says which session lifted it. The mode is read when the release runs,
            // which may be after a previous session's stop work.
            session.post {
                // A mute claimed by a process that died before its call ended: no call now, so nothing will end it.
                if (audio.mode == AudioManager.MODE_NORMAL) release(refresh = false)
            }
            // Its own post, so a failing release cannot skip it: corrects a mute change between the first read for
            // the notification and the receiver registration, and adds the button's state.
            session.post { showMuteState() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (_running.value) {
            // First: a task already queued must not post the listening notification Android has just removed.
            session.close()
            unregisterReceiver(receiver)
            unregisterReceiver(muteReceiver)
            audio.removeOnModeChangedListener(modeListener)
            MeetButtonService.onChange = null
            MeetButtonService.onVolumeKey = null
            scope.cancel()
            bubble?.hide()
            // The notification goes away with the service, so there is nothing to refresh. Queued commands run
            // first, and the stop line follows the release in the log.
            val callOver = audio.mode == AudioManager.MODE_NORMAL
            session.post { release(refresh = false, callOver = callOver) }
            session.post { countSearches() }
            session.stop { EventLog.append(this, LogLine.service(AudioEvent.now(), LogLine.Service.STOPPED)) }
            _running.value = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private var startupDone = false

    /**
     * Every line the service writes goes through the mute thread, queued in the order the events happen; the
     * mute thread writes its own lines while it handles those events, so the log keeps one order.
     */
    private fun log(line: String) = session.post { EventLog.append(this@ListenerService, line) }

    /** Every trigger ends here: one command line, one mic line with the outcome. */
    private fun apply(command: Command, time: String, source: Source) {
        session.post { this.command(command, time, source) }
    }

    private var bubbleRefused = false

    /** Null hides the bubble. A refused window is logged once, until the bubble is hidden again. */
    private fun showBubble(muted: Boolean?) {
        if (muted == null) {
            bubble?.hide()
            bubbleRefused = false
            return
        }
        val refusal = (bubble ?: MicBubble(this, ::onBubbleTap, ::openFromBubble).also { bubble = it }).show(muted)
        if (refusal != null && !bubbleRefused) log(LogLine.bubbleRefused(AudioEvent.now(), refusal))
        bubbleRefused = refusal != null
    }

    private fun onBubbleTap() = apply(Command.TOGGLE, AudioEvent.now(), Source.TAP)

    // Holding the overlay permission lets the service open a screen from the background.
    private fun openFromBubble() = startActivity(mainScreen().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun notification(muted: Boolean): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        .setContentTitle(getString(R.string.notification_listening))
        .setContentText(getString(if (muted) R.string.mic_muted else R.string.mic_on))
        .setContentIntent(openApp)
        .setOngoing(true)
        .build()

    companion object {
        private const val CHANNEL = "listener"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        // Meaningful only while running: the screen shows "not listening" otherwise.
        private val _micMuted = MutableStateFlow(false)
        val micMuted: StateFlow<Boolean> = _micMuted
        private val _inCall = MutableStateFlow(false)
        val inCall: StateFlow<Boolean> = _inCall
    }
}
