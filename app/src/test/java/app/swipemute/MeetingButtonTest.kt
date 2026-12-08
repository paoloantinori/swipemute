package app.swipemute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class MeetingButtonTest {

    private val meet = MeetingApp("com.google.android.apps.tachyon", "majorca_audio_input", setOf("Turn microphone on"), setOf("Turn microphone off"))

    @Test
    fun definitionsAreReadFromTheDataFile() {
        val apps = MeetingApps.parse(
            """
            # package | resource id | labels while muted | labels while the microphone is on
            com.google.android.apps.tachyon | majorca_audio_input | Turn microphone on | Turn microphone off

            com.microsoft.teams | call_control_mute | Unmute | Mute
            """.trimIndent()
        )
        assertEquals(listOf(meet, MeetingApp("com.microsoft.teams", "call_control_mute", setOf("Unmute"), setOf("Mute"))), apps)
    }

    @Test
    fun malformedLineIsSkippedNotFatal() {
        assertEquals(listOf("p2"), MeetingApps.parse("p1 | id | Unmute\np2 | id | A | B").map { it.packageName })
    }

    @Test
    fun eachMeetingAppIsItsOwnActionSoItsMuteIsLiftedOnlyThere() {
        val teams = MeetingApp("com.microsoft.teams", "call_control_mute", setOf("Unmute"), setOf("Mute"))
        val meetButton = FakeButton(muted = true)
        val teamsButton = FakeButton(muted = true)
        val labels = mapOf(true to "Unmute", false to "Mute")
        val finder = ButtonFinder { app ->
            if (app == meet) MeetingButton(meetButton.label(), meetButton::click)
            else MeetingButton(labels.getValue(teamsButton.muted), teamsButton::click)
        }
        val (meetAction, teamsAction) = ButtonMuteAction.forApps(listOf(meet, teams), finder, waitMillis = 0)
        assertEquals("button:com.google.android.apps.tachyon", meetAction.id)
        teamsAction.setMuted(false)
        assertEquals(1, teamsButton.clicks)
        assertEquals(0, meetButton.clicks)
        assertEquals(true, meetAction.read())
        // An unknown label hides only its own app: the coordinator moves to the next action.
        val foreign = ButtonMuteAction.forApps(listOf(meet.copy(mutedLabels = setOf("x"), unmutedLabels = setOf("y")), teams), finder)
        assertNull(foreign[0].read())
        assertEquals(false, foreign[1].read())
    }

    @Test
    fun severalLabelsPerStateAreSeparatedByCommas() {
        val app = MeetingApps.parse("p | id | A, B | C").single()
        assertEquals(setOf("A", "B"), app.mutedLabels)
    }

    @Test
    fun labelTellsTheState() {
        assertEquals(true, meet.mutedFrom("Turn microphone on"))
        assertEquals(false, meet.mutedFrom("Turn microphone off"))
        assertNull(meet.mutedFrom("Microfono"))
        assertNull(meet.mutedFrom(null))
    }

    /** The meeting app's button: a click flips it, the label follows [lag] reads later, as Meet updates it asynchronously. */
    private class FakeButton(var muted: Boolean = false, val lag: Int = 0) {
        var clicks = 0
        private var readsUntilUpdate = 0
        private var shownMuted = muted

        fun label(): String {
            if (readsUntilUpdate > 0 && --readsUntilUpdate == 0) shownMuted = muted
            return if (shownMuted) "Turn microphone on" else "Turn microphone off"
        }

        fun click() {
            clicks++
            muted = !muted
            if (lag == 0) shownMuted = muted else readsUntilUpdate = lag
        }
    }

    private class FakeFinder(var button: FakeButton?) : ButtonFinder {
        override fun find(app: MeetingApp) = button?.let { b -> MeetingButton(b.label(), b::click) }
    }

    private val button = FakeButton()
    private val finder = FakeFinder(button)
    private val action = ButtonMuteAction(meet, finder, waitMillis = 0)

    @Test
    fun clicksOnlyWhenTheStateMustChange() {
        assertEquals(false, action.read())
        action.setMuted(true)
        action.setMuted(true)
        assertEquals(1, button.clicks)
        assertEquals(true, action.read())
        action.setMuted(false)
        assertEquals(2, button.clicks)
        assertEquals(false, action.read())
    }

    @Test
    fun waitsForTheLabelToFollowTheClick() {
        val slow = FakeButton(lag = 3)
        val slowAction = ButtonMuteAction(meet, FakeFinder(slow), waitMillis = 0)
        slowAction.setMuted(true)
        assertEquals(true, slowAction.read())
        assertEquals(1, slow.clicks)
    }

    @Test
    fun outOfReachWhenNotFoundOrInAnUnknownLanguage() {
        val foreign = ButtonMuteAction(meet.copy(mutedLabels = setOf("x"), unmutedLabels = setOf("y")), FakeFinder(button), waitMillis = 0)
        assertNull(foreign.read())
        foreign.setMuted(true)
        assertEquals(0, button.clicks)
        finder.button = null
        assertNull(action.read())
    }

    @Test
    fun serviceAndManifestNameExactlyTheAppsOfTheDataFile() {
        // Neither the service configuration nor the manifest can read the data file, so the lists are kept equal here.
        val config = File("src/main/res/xml/meet_button_service.xml").readText()
        val declared = Regex("packageNames=\"([^\"]*)\"").find(config)!!.groupValues[1].split(',').map { it.trim() }.toSet()
        val manifest = File("src/main/AndroidManifest.xml").readText().substringAfter("<queries>").substringBefore("</queries>")
        val queried = Regex("package android:name=\"([^\"]*)\"").findAll(manifest).map { it.groupValues[1] }.toSet()
        val listed = MeetingApps.parse(File("src/main/res/raw/meeting_apps.txt").readText()).map { it.packageName }.toSet()
        assertEquals(listed, declared)
        assertEquals(listed, queried)
    }

    @Test
    fun buttonMuteEndsWithTheMeeting() {
        assertFalse(action.outlivesCall)
    }
}
