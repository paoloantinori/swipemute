package app.swipemute

import android.annotation.SuppressLint
import android.content.Context

/** Claims in SharedPreferences, written with commit: the process can be killed right after a mute. */
class PrefsClaimStore(private val context: Context) : ClaimStore {
    private val prefs = context.getSharedPreferences("claims", Context.MODE_PRIVATE)

    override fun load(): Set<String> = prefs.getStringSet(KEY, emptySet()).orEmpty().toSet()

    // The KTX edit {} hides commit's result, which is the one thing this store needs to see.
    @SuppressLint("UseKtx")
    override fun save(ids: Set<String>) {
        // A lost write means a mute no restart will lift: leave a trace in the log.
        if (!prefs.edit().putStringSet(KEY, ids).commit()) EventLog.append(context, LogLine.claimsNotSaved(AudioEvent.now()))
    }

    private companion object {
        const val KEY = "actions"
    }
}
