package app.swipemute

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One audio broadcast as the listener saw it; null fields were absent from the intent. */
data class AudioEvent(
    val timeMillis: Long,
    val action: String,
    val streamType: Int? = null,
    val previous: Int? = null,
    val value: Int? = null,
    val scoState: Int? = null,
    val scoPrevious: Int? = null,
    val mode: Int,
    /** Sticky state the system replays on registration, not a new transition. */
    val replay: Boolean = false,
    /** Monotonic time (SystemClock.elapsedRealtime) for the gesture windows; the wall clock can jump. */
    val elapsedMillis: Long,
) {
    fun toLine(zone: ZoneId = ZoneId.systemDefault()): String {
        val details = when (action) {
            VOLUME_CHANGED -> "volume t=${streamType ?: "?"} p=${previous ?: "?"} v=${value ?: "?"}"
            SCO_STATE -> "sco ${scoPrevious ?: "?"}>${scoState ?: "?"}"
            else -> action
        } + if (replay) " (replay)" else ""
        return "${format(timeMillis, zone)} $details mode=$mode"
    }

    companion object {
        // Hidden in the SDK, stable since Android 4.
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        const val EXTRA_PREVIOUS = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
        const val SCO_STATE = "android.media.ACTION_SCO_AUDIO_STATE_UPDATED"

        private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

        fun format(timeMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            TIME.format(Instant.ofEpochMilli(timeMillis).atZone(zone))

        fun now() = format(System.currentTimeMillis())
    }
}
