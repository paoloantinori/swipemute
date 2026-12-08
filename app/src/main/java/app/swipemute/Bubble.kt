package app.swipemute

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/** The bubble's decisions, apart from the window so they run on the JVM. */
object BubbleRules {
    fun visible(inCall: Boolean, enabled: Boolean, allowed: Boolean) = inCall && enabled && allowed

    /** A released bubble goes to the side its centre is on. */
    fun snapsLeft(x: Int, size: Int, screenWidth: Int) = x + size / 2 < screenWidth / 2

    fun edgeX(left: Boolean, size: Int, screenWidth: Int, margin: Int) = if (left) margin else screenWidth - size - margin

    fun clampY(y: Int, size: Int, screenHeight: Int) = y.coerceIn(0, maxOf(0, screenHeight - size))
}

/** The user's switch and the overlay permission, shared by the screen and the service. */
object BubbleSettings {
    private const val PREFS = "bubble"
    private const val ENABLED = "enabled"

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled
    private val _allowed = MutableStateFlow(false)
    val allowed: StateFlow<Boolean> = _allowed

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The permission is granted or revoked in the system settings, so it is read again at each use. */
    fun refresh(context: Context) {
        _enabled.value = prefs(context).getBoolean(ENABLED, true)
        _allowed.value = Settings.canDrawOverlays(context)
    }

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit { putBoolean(ENABLED, on) }
        _enabled.value = on
    }
}

/**
 * A round button over other apps that shows the microphone state: tap to flip it, hold to open the app,
 * drag to move it. It snaps to the nearer side and keeps its place between calls and across rotations.
 */
class MicBubble(service: Context, onTap: () -> Unit, onHold: () -> Unit) {
    // A window context: the service context is not visual, so its metrics would not follow the display.
    private val context = service.createWindowContext(
        service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        null,
    )
    private val windows = context.getSystemService(WindowManager::class.java)
    private val position = context.getSharedPreferences(POSITION, Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private val size = dp(SIZE_DP)
    private val margin = dp(MARGIN_DP)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val disc = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val icon = ImageView(context).apply { setColorFilter(Color.WHITE) }
    // Tap and hold are the View's own click and long click, so TalkBack can use the bubble too;
    // the touch listener only adds the drag.
    @SuppressLint("ClickableViewAccessibility")
    private val view = FrameLayout(context).apply {
        background = disc
        addView(icon, FrameLayout.LayoutParams(dp(ICON_DP), dp(ICON_DP), Gravity.CENTER))
        setOnClickListener { onTap() }
        setOnLongClickListener { onHold(); true }
        setOnTouchListener { _, event -> drag(event) }
    }
    private val params = WindowManager.LayoutParams(
        size, size,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    // A rotation changes the width and height: put the bubble back on its saved edge.
    private val rotation = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (!shown) return
            place()
            windows.updateViewLayout(view, params)
        }

        @Deprecated("Required by the interface")
        override fun onLowMemory() = Unit
    }

    private var shown = false

    /** Shows the bubble or repaints it. Returns null when shown, or the exception Android refused the window with. */
    fun show(muted: Boolean): String? {
        paint(muted)
        if (shown) return null
        place()
        return try {
            windows.addView(view, params)
            shown = true
            context.registerComponentCallbacks(rotation)
            null
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }
    }

    fun hide() {
        if (!shown) return
        shown = false
        dragging = false
        context.unregisterComponentCallbacks(rotation)
        windows.removeView(view)
    }

    private fun paint(muted: Boolean) {
        disc.setColor(if (muted) MUTED_COLOR else ON_COLOR)
        // A white ring on the muted state, a faint one on the other so the bubble stands out on any video.
        disc.setStroke(dp(if (muted) 3 else 1), if (muted) Color.WHITE else FAINT_WHITE)
        icon.setImageResource(if (muted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        view.contentDescription = context.getString(if (muted) R.string.mic_muted else R.string.mic_on)
    }

    /** The area the overlay is laid out in: the display minus the system bars and the cutout. */
    private fun area(): Rect {
        val metrics = windows.currentWindowMetrics
        val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        val bounds = metrics.bounds
        return Rect(0, 0, bounds.width() - bars.left - bars.right, bounds.height() - bars.top - bars.bottom)
    }

    private fun place() {
        val area = area()
        params.x = BubbleRules.edgeX(position.getBoolean(LEFT, false), size, area.width(), margin)
        params.y = BubbleRules.clampY(position.getInt(Y, area.height() * 2 / 5), size, area.height())
    }

    // Raw screen coordinates: the window moves under the finger, so coordinates relative to it would drift.
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false

    /** True once the finger has moved past the slop: from then on the View sees nothing, so no click or long click. */
    private fun drag(event: MotionEvent): Boolean {
        // Touches already queued when the call ends must not move a window that is gone.
        if (!shown) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0)
                downX = event.rawX; downY = event.rawY
                startX = params.x; startY = params.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                // Follow the finger that started the drag, not whichever finger is first now.
                val index = event.findPointerIndex(pointer).takeIf { it >= 0 } ?: return dragging
                val dx = event.getRawX(index) - downX
                val dy = event.getRawY(index) - downY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    dragging = true
                    view.cancelLongPress()
                    view.isPressed = false
                }
                if (dragging) {
                    params.x = startX + dx.roundToInt()
                    params.y = startY + dy.roundToInt()
                    windows.updateViewLayout(view, params)
                }
            }
            MotionEvent.ACTION_POINTER_UP ->
                if (dragging && event.getPointerId(event.actionIndex) == pointer) settle()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) settle()
        }
        return dragging
    }

    // Keeps dragging set: the gesture is still consumed until the last finger lifts, so no click follows.
    private fun settle() {
        val area = area()
        val left = BubbleRules.snapsLeft(params.x, size, area.width())
        params.x = BubbleRules.edgeX(left, size, area.width(), margin)
        params.y = BubbleRules.clampY(params.y, size, area.height())
        windows.updateViewLayout(view, params)
        position.edit { putBoolean(LEFT, left); putInt(Y, params.y) }
    }

    private fun dp(value: Int) = (value * density).roundToInt()

    private companion object {
        const val SIZE_DP = 48
        const val ICON_DP = 26
        const val MARGIN_DP = 8
        const val POSITION = "bubble_position"
        const val LEFT = "left"
        const val Y = "y"
        // The mockup colours approved on 2026-12-06, fixed so the bubble reads the same over any app.
        val MUTED_COLOR = Color.rgb(0xBA, 0x1A, 0x1A)
        val ON_COLOR = Color.rgb(0x4A, 0x55, 0xA8)
        val FAINT_WHITE = Color.argb(0x66, 0xFF, 0xFF, 0xFF)
    }
}
