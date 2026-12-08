package app.swipemute

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Optional accessibility service that lets SwipeMute press the meeting app's own microphone button. Its
 * configuration limits its window events to the meeting apps; it looks only for the meeting's button (see [find]). It also
 * sees the phone's keys, to tell a volume key from an earbud swipe, and passes every key on untouched.
 */
class MeetButtonService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val notify = Runnable { onChange?.invoke() }

    // Turning the service on or off brings a claimed button in or out of reach: the shown state may change.
    override fun onServiceConnected() {
        _instance.value = this
        filterKeys(onVolumeKey != null)
        handler.post(notify)
    }

    // Android holds each key until every filtering service has answered: filter only while a call needs it.
    private fun filterKeys(on: Boolean) {
        // Null once Android has dropped the connection, before onDestroy: the service is going away anyway.
        val info = serviceInfo ?: return
        val flag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.flags = if (on) info.flags or flag else info.flags and flag.inv()
        serviceInfo = info
    }

    // Meet and Teams send many events while a meeting runs: at most one notice per interval. Not a debounce,
    // because a video meeting changes its screen without pause and would postpone the notice forever.
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!handler.hasCallbacks(notify)) handler.postDelayed(notify, INTERVAL_MILLIS)
    }

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> Gesture.UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> Gesture.DOWN
            else -> null
        }
        if (direction != null && event.action == KeyEvent.ACTION_DOWN) onVolumeKey?.invoke(SystemClock.elapsedRealtime(), direction)
        return false
    }

    override fun onDestroy() {
        handler.removeCallbacks(notify)
        _instance.value = null
        onChange?.invoke()
        super.onDestroy()
    }

    /**
     * Searches every app window, so a meeting is found even when it is not the focused window; keyboards and system
     * windows are skipped. On Android 13 and later only each window's root is fetched until its app matches; before,
     * Android also prefetches some of the nodes below it.
     */
    fun find(app: MeetingApp): AccessibilityNodeInfo? = windows.asSequence()
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) it.getRoot(0) else it.root }
        .filter { it.packageName == app.packageName }
        .flatMap { it.findAccessibilityNodeInfosByViewId("${app.packageName}:id/${app.viewId}") }
        .firstOrNull { it.isVisibleToUser }

    companion object {
        private const val INTERVAL_MILLIS = 300L

        private val _instance = MutableStateFlow<MeetButtonService?>(null)
        /** The connected service, null while the user has it off. */
        val instance: StateFlow<MeetButtonService?> = _instance

        /** Called on the main thread when a meeting app's screen changed, so its button state may have too. */
        var onChange: (() -> Unit)? = null

        /**
         * Called on the main thread with the monotonic time and the direction of each volume key press, repeats
         * included. The keys
         * are filtered only while this is set. Main thread only.
         */
        var onVolumeKey: ((Long, Gesture) -> Unit)? = null
            set(value) {
                field = value
                _instance.value?.filterKeys(value != null)
            }
    }
}

/** Finds the button through [MeetButtonService], when the user has turned it on. */
class AccessibilityButtonFinder(context: Context) : ButtonFinder {
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)

    /** Window searches since the last [takeSearches], to measure what a meeting costs. Mute thread only. */
    private var searches = 0

    fun takeSearches() = searches.also { searches = 0 }

    // With the screen off or locked a press would not reach the meeting, even if the window can be read.
    override fun find(app: MeetingApp): MeetingButton? {
        if (!power.isInteractive || keyguard.isKeyguardLocked) return null
        val service = MeetButtonService.instance.value ?: return null
        searches++
        val node = service.find(app) ?: return null
        return MeetingButton(node.contentDescription?.toString()) { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
    }
}
