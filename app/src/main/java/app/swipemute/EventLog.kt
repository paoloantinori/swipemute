package app.swipemute

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors

/** Event lines kept in memory for the screen and appended to a file that survives restarts. */
object EventLog {
    private const val KEEP = 300
    private const val MAX_BYTES = 512 * 1024

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    // One writer thread keeps file I/O off the receiver and preserves the line order.
    private val writer = Executors.newSingleThreadExecutor()

    private fun file(context: Context) = File(context.filesDir, "events.log")

    /** Fills the in-memory list from the file after the process restarts. */
    fun load(context: Context) {
        if (_lines.value.isNotEmpty()) return
        // Right after a rotation the current file is short: the rotated one holds the rest.
        val files = file(context).let { listOf(File(it.path + ".1"), it) }
        _lines.value = files.filter { it.exists() }.flatMap { it.readLines() }.takeLast(KEEP)
    }

    // The listening service and the mute thread both append: the memory list and the file keep one order.
    @Synchronized
    fun append(context: Context, line: String) {
        _lines.update { (it + line).takeLast(KEEP) }
        val f = file(context)
        writer.execute {
            // A failed write costs one line on disk, never the listener.
            runCatching {
                if (f.length() > MAX_BYTES) f.renameTo(File(f.path + ".1"))
                f.appendText(line + "\n")
            }
        }
    }
}
