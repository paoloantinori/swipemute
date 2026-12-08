package app.swipemute

import android.media.AudioManager

/** The system microphone mute: always reachable, invisible to the meeting app, which keeps showing its mic on. */
class ApiMuteAction(private val audio: AudioManager) : MuteAction {
    override val id = ID
    override fun read() = audio.isMicrophoneMute
    override fun setMuted(muted: Boolean) = audio.setMicrophoneMute(muted)

    companion object {
        /** Written to disk with the claims: never rename. */
        const val ID = "api"
    }
}
