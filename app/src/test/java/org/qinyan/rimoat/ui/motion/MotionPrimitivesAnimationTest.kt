package org.qinyan.rimoat.ui.motion

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MotionPrimitivesAnimationTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun motionAlertDialogEntersWithComposeAlphaTransition() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionAlertDialog(
                    onDismissRequest = {},
                    title = { Text("Confirm") },
                    text = { Text("Dialog content") },
                    confirmButton = { TextButton(onClick = {}) { Text("OK") } }
                )
            }
        }

        val initialBitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val initialMaxAlpha = maxPixelAlpha(initialBitmap)
        assertEquals("Frame zero should start invisible before entry fades in", 0, initialMaxAlpha)

        compose.mainClock.advanceTimeBy(48L)
        val midBitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val midMaxAlpha = maxPixelAlpha(midBitmap)
        assertTrue(
            "Intermediate frame should be partially faded in (alpha=$midMaxAlpha)",
            midMaxAlpha in 1..254
        )

        compose.mainClock.advanceTimeBy(1_000L)
        val settledBitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val settledMaxAlpha = maxPixelAlpha(settledBitmap)
        assertEquals("Settled dialog should reach full opacity", 255, settledMaxAlpha)
    }

    @Test
    fun motionPopupAnimatesEntryAndDelaysUnmountUntilExitFinishes() {
        compose.mainClock.autoAdvance = false
        var letter by mutableStateOf<Char?>(null)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Box(Modifier.size(200.dp)) {
                    MotionPopup(
                        value = letter,
                        offset = IntOffset(0, 0),
                        properties = PopupProperties(focusable = false)
                    ) { value ->
                        Surface(
                            modifier = Modifier.size(56.dp).testTag("motion_popup_content"),
                            color = Color.Red
                        ) {
                            Text(value.toString())
                        }
                    }
                }
            }
        }

        assertTrue(compose.onAllNodesWithTag("motion_popup_content").fetchSemanticsNodes().isEmpty())

        Snapshot.withMutableSnapshot { letter = 'A' }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val popupNodes = compose.onAllNodesWithTag("motion_popup_content").fetchSemanticsNodes()
        assertTrue("Expected popup node after setting letter='A', got ${popupNodes.size}", popupNodes.isNotEmpty())
        val initialBitmap = compose.onNode(isPopup()).captureToImage().asAndroidBitmap()
        val initialRedness = maxRedOverGreen(initialBitmap)
        assertTrue(
            "Popup entry should start faded out (redness=$initialRedness, center=0x${Integer.toHexString(initialBitmap.getPixel(initialBitmap.width / 2, initialBitmap.height / 2))})",
            initialRedness < 255
        )

        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        val settledBitmap = compose.onNode(isPopup()).captureToImage().asAndroidBitmap()
        assertEquals(255, maxRedOverGreen(settledBitmap))

        Snapshot.withMutableSnapshot { letter = null }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48L)
        compose.waitForIdle()
        compose.onNodeWithTag("motion_popup_content").assertExists()
        val exitingBitmap = compose.onNode(isPopup()).captureToImage().asAndroidBitmap()
        val exitingRedness = maxRedOverGreen(exitingBitmap)
        assertTrue(
            "Exiting popup should fade smoothly instead of snapping (redness=$exitingRedness)",
            exitingRedness in 1..254
        )

        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithTag("motion_popup_content").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun stateSwapAnimatesContainerHeightSmoothlyBetweenStates() {
        compose.mainClock.autoAdvance = false
        var expanded by mutableStateOf(false)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Box(Modifier.testTag("swap_container")) {
                    StateSwap(expanded) { isExpanded ->
                        Box(Modifier.width(120.dp).height(if (isExpanded) 180.dp else 40.dp))
                    }
                }
            }
        }

        compose.mainClock.advanceTimeBy(1_000L)
        val collapsedHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height

        expanded = true
        compose.mainClock.advanceTimeByFrame()
        val frameOneHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height
        assertTrue("First frame should not jump straight to expanded height", frameOneHeight < collapsedHeight * 2f)

        compose.mainClock.advanceTimeBy(96L)
        val midHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height

        compose.mainClock.advanceTimeBy(1_000L)
        val expandedHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height

        assertTrue(
            "StateSwap should interpolate height ($collapsedHeight < $midHeight < $expandedHeight)",
            midHeight > collapsedHeight && midHeight < expandedHeight
        )
    }

    @Test
    fun inlineNoticeRetainsLastMessageAndCollapsesHeightSmoothly() {
        compose.mainClock.autoAdvance = false
        var errorMessage by mutableStateOf<String?>(null)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Column(Modifier.width(240.dp).testTag("notice_host")) {
                    InlineNotice(errorMessage) { message ->
                        Text(message, Modifier.height(48.dp))
                    }
                }
            }
        }

        val initialHeight = compose.onNodeWithTag("notice_host").fetchSemanticsNode().boundsInRoot.height
        assertEquals(0f, initialHeight, 0.5f)

        Snapshot.withMutableSnapshot { errorMessage = "Invalid remote name" }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        val shownHeight = compose.onNodeWithTag("notice_host").fetchSemanticsNode().boundsInRoot.height
        val noticeNodes = compose.onAllNodesWithText("Invalid remote name").fetchSemanticsNodes().size
        assertTrue("Expanded notice should have positive height (shownHeight=$shownHeight, noticeNodes=$noticeNodes)", shownHeight > 10f)
        compose.onAllNodesWithText("Invalid remote name").fetchSemanticsNodes().let {
            assertEquals(1, it.size)
        }

        Snapshot.withMutableSnapshot { errorMessage = null }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(48L)
        compose.waitForIdle()
        assertEquals(
            "Notice text must stay mounted while collapsing",
            1,
            compose.onAllNodesWithText("Invalid remote name").fetchSemanticsNodes().size
        )
        val collapsingHeight = compose.onNodeWithTag("notice_host").fetchSemanticsNode().boundsInRoot.height
        assertTrue(
            "Collapsing height should be between 0 and full height ($collapsingHeight vs $shownHeight)",
            collapsingHeight > 0f && collapsingHeight < shownHeight
        )

        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        val collapsedHeight = compose.onNodeWithTag("notice_host").fetchSemanticsNode().boundsInRoot.height
        assertEquals(0f, collapsedHeight, 0.5f)
        assertTrue(compose.onAllNodesWithText("Invalid remote name").fetchSemanticsNodes().isEmpty())
    }

    private fun maxRedOverGreen(bitmap: android.graphics.Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var maxDiff = 0
        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 0) continue
            val red = (pixel ushr 16) and 0xFF
            val green = (pixel ushr 8) and 0xFF
            val diff = ((red - green).coerceAtLeast(0) * alpha) / 255
            if (diff > maxDiff) {
                maxDiff = diff
                if (maxDiff == 255) break
            }
        }
        return maxDiff
    }

    private fun maxPixelAlpha(bitmap: android.graphics.Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var maxAlpha = 0
        for (pixel in pixels) {
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha > maxAlpha) {
                maxAlpha = alpha
                if (maxAlpha == 255) break
            }
        }
        return maxAlpha
    }
}
