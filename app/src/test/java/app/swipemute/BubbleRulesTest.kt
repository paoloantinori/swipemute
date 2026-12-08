package app.swipemute

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleRulesTest {

    @Test
    fun visibleOnlyInACallWithTheSwitchOnAndThePermissionGranted() {
        assertTrue(BubbleRules.visible(inCall = true, enabled = true, allowed = true))
        assertFalse(BubbleRules.visible(inCall = false, enabled = true, allowed = true))
        assertFalse(BubbleRules.visible(inCall = true, enabled = false, allowed = true))
        assertFalse(BubbleRules.visible(inCall = true, enabled = true, allowed = false))
    }

    @Test
    fun releasedBubbleSnapsToTheNearerEdge() {
        // 1080 px wide screen, 144 px bubble, 24 px margin.
        assertTrue(BubbleRules.snapsLeft(x = 100, size = 144, screenWidth = 1080))
        assertFalse(BubbleRules.snapsLeft(x = 700, size = 144, screenWidth = 1080))
        // The centre decides: 467 + 72 = 539 is left of 540, 468 + 72 = 540 is not.
        assertTrue(BubbleRules.snapsLeft(x = 467, size = 144, screenWidth = 1080))
        assertFalse(BubbleRules.snapsLeft(x = 468, size = 144, screenWidth = 1080))
        assertEquals(24, BubbleRules.edgeX(left = true, size = 144, screenWidth = 1080, margin = 24))
        assertEquals(912, BubbleRules.edgeX(left = false, size = 144, screenWidth = 1080, margin = 24))
    }

    @Test
    fun bubbleStaysOnScreenVertically() {
        assertEquals(0, BubbleRules.clampY(-50, size = 144, screenHeight = 2400))
        assertEquals(2256, BubbleRules.clampY(3000, size = 144, screenHeight = 2400))
        assertEquals(900, BubbleRules.clampY(900, size = 144, screenHeight = 2400))
    }
}
