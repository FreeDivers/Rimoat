package org.qinyan.rimoat.ui.motion

import android.app.Application
import android.view.animation.AnimationSet
import android.view.animation.AnimationUtils
import android.view.animation.PathInterpolator
import android.view.animation.Transformation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.design.R
import org.qinyan.rimoat.cardFlightLayer
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class MotionPrimitivesAnimationTest {

    @get:Rule
    val compose = createComposeRule()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun motionAlertDialogEntersWithComposeAlphaTransition() {
        compose.mainClock.autoAdvance = false
        var confirmed by mutableStateOf(false)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                if (confirmed) {
                    Surface(Modifier.size(200.dp, 64.dp).testTag("dialog_result")) {
                        Box(contentAlignment = Alignment.Center) { Text("Confirmed") }
                    }
                } else {
                    MotionAlertDialog(
                        onDismissRequest = {},
                        title = { Text("Confirm") },
                        text = { Text("Dialog content") },
                        confirmButton = { TextButton(onClick = { confirmed = true }) { Text("OK") } }
                    )
                }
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

        settleAnimations()
        val settledBitmap = compose.onNode(isDialog()).captureToImage().asAndroidBitmap()
        val settledMaxAlpha = maxPixelAlpha(settledBitmap)
        assertEquals("Settled dialog should reach full opacity", 255, settledMaxAlpha)
        compose.onNode(isDialog()).captureRoboImage(
            "src/test/screenshots/motion_dialog_confirm.webp", roborazziOptions = screenshotOptions
        )

        compose.onNodeWithText("OK").performTouchInput { click() }
        settleAnimations()
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Confirmed").assertExists()
        compose.onNodeWithTag("dialog_result").captureRoboImage(
            "src/test/screenshots/motion_dialog_confirmed.webp", roborazziOptions = screenshotOptions
        )
    }

    @Test
    fun dialogWindowExitUsesSharedEasingForFadeAndScale() {
        val animation = AnimationUtils.loadAnimation(RuntimeEnvironment.getApplication(), R.anim.dialog_exit) as AnimationSet
        assertEquals(150L, animation.duration)
        assertTrue(animation.interpolator is PathInterpolator)

        animation.initialize(200, 100, 200, 100)
        animation.startTime = 0L
        val frame = Transformation()
        animation.getTransformation(75L, frame)
        assertEquals(1f - animation.interpolator.getInterpolation(0.5f), frame.alpha, 0.001f)

        frame.clear()
        animation.getTransformation(150L, frame)
        val edges = floatArrayOf(0f, 0f, 200f, 100f)
        frame.matrix.mapPoints(edges)
        assertEquals(0f, frame.alpha, 0.001f)
        assertEquals(0.96f, (edges[2] - edges[0]) / 200f, 0.001f)
        assertEquals(0.96f, (edges[3] - edges[1]) / 100f, 0.001f)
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
                            color = Color.Red,
                            contentColor = Color.Black
                        ) {
                            Box(contentAlignment = Alignment.Center) { Text(value.toString()) }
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

        settleAnimations()
        val settledBitmap = compose.onNode(isPopup()).captureToImage().asAndroidBitmap()
        assertEquals(255, maxRedOverGreen(settledBitmap))
        compose.onNodeWithTag("motion_popup_content").captureRoboImage(
            "src/test/screenshots/motion_popup_shown.webp", roborazziOptions = screenshotOptions
        )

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
        compose.onNodeWithTag("motion_popup_content").captureRoboImage(
            "src/test/screenshots/motion_popup_exiting.webp", roborazziOptions = screenshotOptions
        )

        settleAnimations()
        assertTrue(compose.onAllNodesWithTag("motion_popup_content").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun stateSwapAnimatesContainerHeightSmoothlyBetweenStates() {
        compose.mainClock.autoAdvance = false
        var expanded by mutableStateOf(false)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                val slowEffects = AppMotion.current.slowEffectsSpec<Float>()
                Box(Modifier.testTag("swap_container")) {
                    StateSwap(expanded, enterSpec = slowEffects, exitSpec = slowEffects) { isExpanded ->
                        Box(Modifier.width(120.dp).height(if (isExpanded) 180.dp else 40.dp))
                    }
                }
            }
        }

        settleAnimations()
        val collapsedHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height

        expanded = true
        compose.mainClock.advanceTimeByFrame()
        val frameOneHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height
        assertTrue("First frame should not jump straight to expanded height", frameOneHeight < collapsedHeight * 2f)

        compose.mainClock.advanceTimeBy(96L)
        val midHeight = compose.onNodeWithTag("swap_container").fetchSemanticsNode().boundsInRoot.height

        settleAnimations()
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
        settleAnimations()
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

        settleAnimations()
        val collapsedHeight = compose.onNodeWithTag("notice_host").fetchSemanticsNode().boundsInRoot.height
        assertEquals(0f, collapsedHeight, 0.5f)
        assertTrue(compose.onAllNodesWithText("Invalid remote name").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun motionAlertDialogKeepsWindowBoundsInvariantDuringDownwardExpansion() {
        verifyDialogWindowBoundsStayInvariantDuringExpansion(useBasicDialog = false)
    }

    @Test
    fun motionBasicAlertDialogKeepsWindowBoundsInvariantDuringDownwardExpansion() {
        verifyDialogWindowBoundsStayInvariantDuringExpansion(useBasicDialog = true)
    }

    private fun verifyDialogWindowBoundsStayInvariantDuringExpansion(useBasicDialog: Boolean) {
        var expanded by mutableStateOf(false)
        var dismissed by mutableStateOf(false)
        val bodyHeights = mutableListOf<Int>()
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                if (!dismissed) {
                    if (!useBasicDialog) {
                        MotionAlertDialog(
                            onDismissRequest = { dismissed = true },
                            title = { Text("Expandable Dialog", Modifier.testTag("exp_dialog_title")) },
                            text = {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .onSizeChanged { bodyHeights += it.height }
                                ) {
                                    Text("Summary line")
                                    ExpandSection(visible = expanded) {
                                        Box(Modifier.fillMaxWidth().height(180.dp).testTag("exp_dialog_body"))
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = { expanded = !expanded },
                                    modifier = Modifier.testTag("exp_dialog_confirm")
                                ) { Text("Toggle") }
                            }
                        )
                    } else {
                        MotionBasicAlertDialog(onDismissRequest = { dismissed = true }) {
                            Surface(
                                shape = AlertDialogDefaults.shape,
                                color = AlertDialogDefaults.containerColor,
                                modifier = Modifier.onSizeChanged { bodyHeights += it.height }
                            ) {
                                Column(Modifier.fillMaxWidth().padding(24.dp)) {
                                    Text("Expandable Basic Dialog", Modifier.testTag("exp_dialog_title"))
                                    StateSwap(
                                        target = expanded,
                                        enterSpec = AppMotion.current.fastEffectsSpec(),
                                        crossfade = false
                                    ) { isExpanded ->
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .height(if (isExpanded) 200.dp else 40.dp)
                                        )
                                    }
                                    TextButton(
                                        onClick = { expanded = !expanded },
                                        modifier = Modifier.testTag("exp_dialog_confirm")
                                    ) { Text("Toggle") }
                                }
                            }
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
        val initialWindowWidth = window.decorView.width
        val initialWindowHeight = window.decorView.height
        val titleNode = compose.onNodeWithTag("exp_dialog_title")
        val confirmNode = compose.onNodeWithTag("exp_dialog_confirm")
        val initialConfirmBottom = confirmNode.fetchSemanticsNode().boundsInRoot.bottom
        val initialBodyHeight = bodyHeights.last()
        bodyHeights.clear()

        compose.mainClock.autoAdvance = false
        try {
            Snapshot.withMutableSnapshot { expanded = true }
            repeat(24) {
                compose.mainClock.advanceTimeByFrame()
                assertEquals(
                    "Dialog window width must stay invariant during expansion (basic=$useBasicDialog)",
                    initialWindowWidth,
                    window.decorView.width
                )
                assertEquals(
                    "Dialog window height must stay invariant during expansion (basic=$useBasicDialog)",
                    initialWindowHeight,
                    window.decorView.height
                )
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        val settledConfirmBottom = confirmNode.fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(
            "Dialog should pass through smooth intermediate frames (basic=$useBasicDialog, heights=${bodyHeights.distinct()})",
            bodyHeights.distinct().size > 2 &&
                bodyHeights.last() > initialBodyHeight + 40 &&
                settledConfirmBottom > initialConfirmBottom + 40f
        )

        // Tapping in the transparent margin above the centered card dismisses the dialog.
        val dialogRoot = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val settledTitleTop = titleNode.fetchSemanticsNode().boundsInRoot.top
        if (settledTitleTop - dialogRoot.top > 32f) {
            compose.onNode(isDialog()).performTouchInput {
                click(Offset(center.x, 8f))
            }
            compose.waitForIdle()
            assertTrue("Outside tap should dismiss dialog (basic=$useBasicDialog)", dismissed)
        }
    }

    @Test
    fun cardFlightChangesVisualBoundsWithoutRemeasuringItsContents() {
        var progress by mutableStateOf(0f)
        var measurements = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Box(Modifier.size(280.dp, 240.dp).testTag("flight_host")) {
                    Surface(
                        Modifier.cardFlightLayer(
                            start = Rect(16f, 16f, 144f, 64f),
                            target = Rect(48f, 120f, 208f, 184f),
                            targetTopRadius = 20.dp,
                            targetBottomRadius = 4.dp,
                            progress = { progress },
                            shadow = { progress },
                            opacity = { 1f }
                        ).size(160.dp, 64.dp).testTag("flight_card")
                    ) {
                        Box(
                            Modifier.layout { measurable, constraints ->
                                measurements++
                                val child = measurable.measure(constraints)
                                layout(child.width, child.height) { child.place(0, 0) }
                            },
                            contentAlignment = Alignment.Center
                        ) { Text("Living room remote") }
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("flight_card")
        val host = compose.onNodeWithTag("flight_host")
        val start = card.fetchSemanticsNode().boundsInRoot
        val before = compose.runOnIdle { measurements }
        compose.runOnIdle { progress = 0.5f }
        val intermediate = card.fetchSemanticsNode().boundsInRoot
        assertEquals(start.left + 16f, intermediate.left, 1f)
        assertEquals(start.top + 52f, intermediate.top, 1f)
        assertEquals(start.width + 16f, intermediate.width, 1f)
        host.captureRoboImage("src/test/screenshots/motion_card_in_flight.webp", roborazziOptions = screenshotOptions)
        compose.runOnIdle { progress = 1f }
        assertEquals(start.top + 104f, card.fetchSemanticsNode().boundsInRoot.top, 1f)
        assertEquals(before, compose.runOnIdle { measurements })
        host.captureRoboImage("src/test/screenshots/motion_card_landed.webp", roborazziOptions = screenshotOptions)
    }

    @Test
    fun reversingPageTransitionKeepsMovingThenRestoresInteraction() {
        var page by mutableStateOf(0)
        var homeClicks = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(page, contentKey = Int::toString, isBack = { from, to -> to < from }) {
                    Surface(Modifier.testTag("motion_page_$it"), color = if (it == 0) Color.Blue else Color.Red) {
                        TextButton(onClick = { homeClicks++ }) { Text("Page $it") }
                    }
                }
            }
        }
        compose.onNodeWithTag("motion_page_0").assertExists()
        compose.runOnIdle { page = 1 }
        compose.mainClock.advanceTimeUntil(1_000) {
            compose.onAllNodesWithTag("motion_page_1", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { page = 0 }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("motion_page_1", useUnmergedTree = true).assertExists()
        settleAnimations()
        compose.onNodeWithTag("motion_page_1", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Page 0").performClick()
        assertEquals(1, compose.runOnIdle { homeClicks })
    }

    @Test
    fun rapidMultiStepPageSwitchesNeverExposeEmptyCanvasGap() {
        var page by mutableStateOf(0)
        compose.mainClock.autoAdvance = false
        val gapColor = Color(0xFF00FFFF)
        val pageColors = listOf(Color(0xFFD32F2F), Color(0xFF2E7D32), Color(0xFF1976D2))
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface(
                    modifier = Modifier.size(240.dp, 180.dp).testTag("rapid_motion_host"),
                    color = gapColor
                ) {
                    MotionContent(
                        targetState = page,
                        contentKey = Int::toString,
                        isBack = { from, to -> to < from },
                        modifier = Modifier.size(240.dp, 180.dp)
                    ) { index ->
                        Surface(
                            modifier = Modifier.size(240.dp, 180.dp).testTag("rapid_page_$index"),
                            color = pageColors[index]
                        ) {
                            Box(contentAlignment = Alignment.Center) { Text("Scheme ${index + 1}") }
                        }
                    }
                }
            }
        }
        val host = compose.onNodeWithTag("rapid_motion_host")
        assertEquals(0, countCyanPixels(host.captureToImage().asAndroidBitmap()))

        // Forward rapid switch: 0 -> 1 interrupted mid-flight by 2.
        compose.runOnIdle { page = 1 }
        compose.mainClock.advanceTimeUntil(1_000L) {
            val bmp = host.captureToImage().asAndroidBitmap()
            countColorPixels(bmp, pageColors[0]) > 0 && countColorPixels(bmp, pageColors[1]) > 0
        }
        compose.runOnIdle { page = 2 }
        compose.mainClock.advanceTimeUntil(1_000L) {
            val bmp = host.captureToImage().asAndroidBitmap()
            countColorPixels(bmp, pageColors[2]) > 0
        }
        val forwardMid = host.captureToImage().asAndroidBitmap()
        assertEquals("Forward rapid switch should never reveal empty canvas gap", 0, countCyanPixels(forwardMid))
        assertTrue("Forward rapid switch should show incoming page 3", countColorPixels(forwardMid, pageColors[2]) > 0)
        assertTrue(
            "Forward rapid switch should still show carried/outgoing pages while sliding",
            countColorPixels(forwardMid, pageColors[0]) + countColorPixels(forwardMid, pageColors[1]) > 0
        )
        host.captureRoboImage("src/test/screenshots/motion_rapid_switch_forward.webp", roborazziOptions = screenshotOptions)

        settleAnimations()
        compose.onNodeWithText("Scheme 3").assertExists()

        // Backward rapid switch: 2 -> 1 interrupted mid-flight by 0.
        compose.runOnIdle { page = 1 }
        compose.mainClock.advanceTimeUntil(1_000L) {
            val bmp = host.captureToImage().asAndroidBitmap()
            countColorPixels(bmp, pageColors[2]) > 0 && countColorPixels(bmp, pageColors[1]) > 0
        }
        compose.runOnIdle { page = 0 }
        compose.mainClock.advanceTimeUntil(1_000L) {
            val bmp = host.captureToImage().asAndroidBitmap()
            countColorPixels(bmp, pageColors[0]) > 0
        }
        val backwardMid = host.captureToImage().asAndroidBitmap()
        assertEquals("Backward rapid switch should never reveal empty canvas gap", 0, countCyanPixels(backwardMid))
        assertTrue("Backward rapid switch should show incoming page 1", countColorPixels(backwardMid, pageColors[0]) > 0)
        assertTrue(
            "Backward rapid switch should still show carried/outgoing pages while sliding",
            countColorPixels(backwardMid, pageColors[1]) + countColorPixels(backwardMid, pageColors[2]) > 0
        )
        host.captureRoboImage("src/test/screenshots/motion_rapid_switch_backward.webp", roborazziOptions = screenshotOptions)

        settleAnimations()
        compose.onNodeWithText("Scheme 1").assertExists()
    }

    private fun countColorPixels(bitmap: android.graphics.Bitmap, target: Color): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val tr = (target.red * 255f).toInt()
        val tg = (target.green * 255f).toInt()
        val tb = (target.blue * 255f).toInt()
        var count = 0
        for (pixel in pixels) {
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            if (kotlin.math.abs(r - tr) <= 20 && kotlin.math.abs(g - tg) <= 20 && kotlin.math.abs(b - tb) <= 20) count++
        }
        return count
    }

    private fun countCyanPixels(bitmap: android.graphics.Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var count = 0
        for (pixel in pixels) {
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            if (r < 20 && g > 235 && b > 235) count++
        }
        return count
    }

    @Test
    fun compactSectionCollapsesFasterThanDefaultAfterTap() {
        compose.mainClock.autoAdvance = false
        var visible by mutableStateOf(true)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Surface(Modifier.width(240.dp).testTag("section_host")) {
                    Column {
                        TextButton(onClick = { visible = false }, enabled = visible) { Text("Hide details") }
                        Box(Modifier.testTag("default_section")) {
                            ExpandSection(visible) { Text("Details", Modifier.height(72.dp)) }
                        }
                        Box(Modifier.testTag("compact_section")) {
                            InlineNotice("Invalid remote name".takeIf { visible }) { message ->
                                Text(message, Modifier.height(72.dp))
                            }
                        }
                    }
                }
            }
        }
        val defaultSection = compose.onNodeWithTag("default_section")
        val compactSection = compose.onNodeWithTag("compact_section")
        val fullHeight = defaultSection.fetchSemanticsNode().boundsInRoot.height
        assertEquals(fullHeight, compactSection.fetchSemanticsNode().boundsInRoot.height, 0.5f)
        compose.onNodeWithTag("section_host").captureRoboImage(
            "src/test/screenshots/motion_sections_shown.webp", roborazziOptions = screenshotOptions
        )

        val hideButton = compose.onNodeWithText("Hide details")
        hideButton.performClick()
        compose.mainClock.advanceTimeUntil(250L) {
            defaultSection.fetchSemanticsNode().boundsInRoot.height < fullHeight
        }
        hideButton.assertIsNotEnabled()
        val defaultHeight = defaultSection.fetchSemanticsNode().boundsInRoot.height
        val compactHeight = compactSection.fetchSemanticsNode().boundsInRoot.height
        assertTrue(
            "Compact section should shrink faster ($compactHeight < $defaultHeight < $fullHeight)",
            compactHeight > 0f && compactHeight < defaultHeight
        )

        settleAnimations()
        compose.onNodeWithText("Details").assertDoesNotExist()
        compose.onNodeWithText("Invalid remote name").assertDoesNotExist()
        compose.onNodeWithTag("section_host").captureRoboImage(
            "src/test/screenshots/motion_sections_hidden.webp", roborazziOptions = screenshotOptions
        )
    }

    private fun settleAnimations() {
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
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
