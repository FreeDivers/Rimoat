package org.qinyan.rimoat.ui.motion

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.hardware.ConsumerIrManager
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.screens.tvRemoteItems
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h840dp-port-mdpi",
    application = Application::class,
    shadows = [FakeConsumerIrManager::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class, ExperimentalMaterial3Api::class)
class ExpandScrollRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun scrollStateExpandsInSyncAndRestoresOnCollapse() {
        compose.mainClock.autoAdvance = false
        var expanded by mutableStateOf(false)
        lateinit var scrollState: ScrollState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                scrollState = rememberScrollState()
                val host = rememberExpandScrollHost(scrollState, topMargin = 8.dp, bottomMargin = 12.dp)
                val anchor = rememberExpandScrollAnchor()
                Column(
                    Modifier
                        .size(300.dp, 320.dp)
                        .testTag("viewport")
                        .expandScrollViewport(host)
                        .verticalScroll(scrollState)
                ) {
                    ProvideExpandScrollHost(host) {
                        Box(Modifier.fillMaxWidth().height(250.dp))
                        Button(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor).testTag("toggle")
                        ) { Text("Toggle") }
                        ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
                            Box(Modifier.fillMaxWidth().height(160.dp).testTag("expanded_body")) {
                                Text("Expanded")
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(200.dp))
                    }
                }
            }
        }

        settleAnimations()
        assertEquals(0, scrollState.value)

        compose.onNodeWithTag("toggle").performClick()
        advanceFrames(6)
        val midExpandScroll = scrollState.value
        assertTrue("Expected scroll to advance synchronously during expand, was $midExpandScroll", midExpandScroll > 0)

        settleAnimations()
        val expandedScroll = scrollState.value
        val viewportBounds = compose.onNodeWithTag("viewport").fetchSemanticsNode().boundsInRoot
        val bodyBounds = compose.onNodeWithTag("expanded_body").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected final expanded scroll ($expandedScroll) > mid ($midExpandScroll)", expandedScroll > midExpandScroll)
        assertTrue(
            "Expanded bottom (${bodyBounds.bottom}) should sit inside viewport bottom (${viewportBounds.bottom}) with margin",
            bodyBounds.bottom <= viewportBounds.bottom - 11f
        )
        assertTrue(
            "Should not over-scroll past the expanded block into unrelated trailing content (scroll=$expandedScroll)",
            expandedScroll < 200
        )

        compose.onNodeWithTag("toggle").performClick()
        advanceFrames(5)
        val midCollapseScroll = scrollState.value
        assertTrue(
            "Expected scroll to retract synchronously during collapse (mid=$midCollapseScroll vs peak=$expandedScroll)",
            midCollapseScroll < expandedScroll
        )

        settleAnimations()
        assertEquals("Collapse without manual scroll must restore exact initial offset", 0, scrollState.value)
    }

    @Test
    fun lazyColumnExpandsInSyncAndRestoresOnCollapse() {
        compose.mainClock.autoAdvance = false
        var expanded by mutableStateOf(false)
        lateinit var listState: LazyListState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                listState = rememberLazyListState()
                val host = rememberExpandScrollHost(listState, topMargin = 8.dp, bottomMargin = 12.dp)
                ProvideExpandScrollHost(host) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.size(300.dp, 320.dp).testTag("lazy_viewport").expandScrollViewport(host)
                    ) {
                        item("spacer_top") { Box(Modifier.fillMaxWidth().height(250.dp)) }
                        item("foldable") {
                            val anchor = rememberExpandScrollAnchor()
                            Column(Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = { expanded = !expanded },
                                    modifier = Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor).testTag("lazy_toggle")
                                ) { Text("Toggle") }
                                ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
                                    Box(Modifier.fillMaxWidth().height(150.dp).testTag("lazy_expanded")) {
                                        Text("Lazy Body")
                                    }
                                }
                            }
                        }
                        item("trailing") { Box(Modifier.fillMaxWidth().height(240.dp).testTag("lazy_trailing")) }
                    }
                }
            }
        }

        settleAnimations()
        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals(0, listState.firstVisibleItemScrollOffset)

        compose.onNodeWithTag("lazy_toggle").performClick()
        advanceFrames(6)
        assertTrue(
            "LazyColumn should scroll down synchronously during expand",
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        )

        settleAnimations()
        val viewport = compose.onNodeWithTag("lazy_viewport").fetchSemanticsNode().boundsInRoot
        val body = compose.onNodeWithTag("lazy_expanded").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expanded body bottom (${body.bottom}) must be completely inside LazyColumn viewport (${viewport.bottom})",
            body.bottom <= viewport.bottom - 11f
        )

        compose.onNodeWithTag("lazy_toggle").performClick()
        settleAnimations()
        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals(0, listState.firstVisibleItemScrollOffset)
    }

    @Test
    fun manualDragCancelsRestoreAndRespectsUserPosition() {
        var expanded by mutableStateOf(false)
        lateinit var scrollState: ScrollState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                scrollState = rememberScrollState()
                val host = rememberExpandScrollHost(scrollState, topMargin = 8.dp, bottomMargin = 12.dp)
                val anchor = rememberExpandScrollAnchor()
                Column(
                    Modifier
                        .size(300.dp, 320.dp)
                        .testTag("drag_viewport")
                        .expandScrollViewport(host)
                        .verticalScroll(scrollState)
                ) {
                    ProvideExpandScrollHost(host) {
                        Box(Modifier.fillMaxWidth().height(250.dp))
                        Button(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor).testTag("drag_toggle")
                        ) { Text("Toggle") }
                        ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
                            Box(Modifier.fillMaxWidth().height(160.dp))
                        }
                        Box(Modifier.fillMaxWidth().height(240.dp))
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("drag_toggle").performClick()
        compose.waitForIdle()
        val autoScrolled = scrollState.value
        assertTrue("Expected auto-scroll after expand, got $autoScrolled", autoScrolled > 80)

        // User manually scrolls down further while expanded.
        compose.onNodeWithTag("drag_viewport").performTouchInput {
            down(Offset(150f, 260f))
            moveBy(Offset(0f, -90f))
            up()
        }
        compose.waitForIdle()
        val afterUserDrag = scrollState.value
        assertTrue("Expected manual drag to move scroll position (was $autoScrolled, now $afterUserDrag)", afterUserDrag > autoScrolled)

        compose.onNodeWithTag("drag_toggle").performClick()
        compose.waitForIdle()
        assertTrue(
            "Collapse after manual drag must NOT snap back to 0 (got ${scrollState.value})",
            scrollState.value >= autoScrolled
        )
    }

    @Test
    fun tallExpandedContentKeepsAnchorToggleVisibleAtTop() {
        var expanded by mutableStateOf(false)
        lateinit var scrollState: ScrollState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                scrollState = rememberScrollState()
                val host = rememberExpandScrollHost(scrollState, topMargin = 8.dp, bottomMargin = 12.dp)
                val anchor = rememberExpandScrollAnchor()
                Column(
                    Modifier
                        .size(300.dp, 260.dp)
                        .testTag("tall_viewport")
                        .expandScrollViewport(host)
                        .verticalScroll(scrollState)
                ) {
                    ProvideExpandScrollHost(host) {
                        Box(Modifier.fillMaxWidth().height(180.dp))
                        Button(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor).testTag("tall_toggle")
                        ) { Text("Toggle") }
                        ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
                            Box(Modifier.fillMaxWidth().height(420.dp))
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithTag("tall_toggle").performClick()
        compose.waitForIdle()

        val viewport = compose.onNodeWithTag("tall_viewport").fetchSemanticsNode().boundsInRoot
        val toggle = compose.onNodeWithTag("tall_toggle").fetchSemanticsNode().boundsInRoot
        assertTrue("Expected scroll down for oversized content (scroll=${scrollState.value})", scrollState.value > 100)
        assertTrue(
            "Anchor toggle top (${toggle.top}) must stay visible near viewport top (${viewport.top})",
            toggle.top >= viewport.top + 6f
        )

        compose.onNodeWithTag("tall_toggle").performClick()
        compose.waitForIdle()
        assertEquals(0, scrollState.value)
    }

    @Test
    fun rapidToggleMidExpandRestoresOriginalPosition() {
        compose.mainClock.autoAdvance = false
        var expanded by mutableStateOf(false)
        lateinit var scrollState: ScrollState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                scrollState = rememberScrollState()
                val host = rememberExpandScrollHost(scrollState, topMargin = 8.dp, bottomMargin = 12.dp)
                val anchor = rememberExpandScrollAnchor()
                Column(
                    Modifier
                        .size(300.dp, 320.dp)
                        .expandScrollViewport(host)
                        .verticalScroll(scrollState)
                ) {
                    ProvideExpandScrollHost(host) {
                        Box(Modifier.fillMaxWidth().height(250.dp))
                        Button(
                            onClick = { expanded = !expanded },
                            modifier = Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor).testTag("rapid_toggle")
                        ) { Text("Toggle") }
                        ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
                            Box(Modifier.fillMaxWidth().height(180.dp))
                        }
                        Box(Modifier.fillMaxWidth().height(200.dp))
                    }
                }
            }
        }

        settleAnimations()
        compose.onNodeWithTag("rapid_toggle").performClick()
        advanceFrames(5)
        assertTrue("Should have started scrolling mid-expand (value=${scrollState.value})", scrollState.value > 0)

        // Immediately collapse mid-expand while the spring is still in flight.
        compose.runOnIdle { expanded = false }
        settleAnimations()
        assertEquals("Rapid collapse mid-expand must restore initial pre-expand offset", 0, scrollState.value)
    }

    @Test
    fun initiallyExpandedDoesNotAutoScroll() {
        lateinit var scrollState: ScrollState

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                scrollState = rememberScrollState()
                val host = rememberExpandScrollHost(scrollState)
                val anchor = rememberExpandScrollAnchor()
                Column(
                    Modifier
                        .size(300.dp, 320.dp)
                        .expandScrollViewport(host)
                        .verticalScroll(scrollState)
                ) {
                    ProvideExpandScrollHost(host) {
                        Box(Modifier.fillMaxWidth().height(250.dp))
                        Box(Modifier.fillMaxWidth().height(48.dp).expandScrollAnchor(anchor))
                        ExpandSection(visible = true, revealOnExpand = true, anchor = anchor) {
                            Box(Modifier.fillMaxWidth().height(180.dp))
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        assertEquals("Initially expanded section must not auto-scroll on mount", 0, scrollState.value)
    }

    @Test
    fun tvRemoteNumpadExpandsIntoViewAndRestoresOnCollapse() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        lateinit var listState: LazyListState
        val profile = tvProfile()

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        listState = rememberLazyListState()
                        val host = rememberExpandScrollHost(listState, topMargin = 8.dp, bottomMargin = 16.dp)
                        ProvideExpandScrollHost(host) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize().testTag("tv_list").expandScrollViewport(host),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                tvRemoteItems(profile = profile, onSendButton = {})
                            }
                        }
                    }
                }
            }
        }

        compose.waitForIdle()
        val initialIndex = listState.firstVisibleItemIndex
        val initialOffset = listState.firstVisibleItemScrollOffset
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/expand_scroll_tv_numpad_before.webp",
            roborazziOptions = screenshotOptions
        )

        val expandNumpad = compose.onNodeWithText(app.getString(R.string.screen_expand_numbers))
        expandNumpad.performClick()
        compose.waitForIdle()

        compose.onRoot().captureRoboImage(
            "src/test/screenshots/expand_scroll_tv_numpad_expanded.webp",
            roborazziOptions = screenshotOptions
        )
        val listBounds = compose.onNodeWithTag("tv_list").fetchSemanticsNode().boundsInRoot
        val zeroKey = compose.onNodeWithContentDescription("0")
        val zeroBounds = zeroKey.fetchSemanticsNode().boundsInRoot
        assertTrue(
            "TV numpad bottom key '0' ($zeroBounds) must be scrolled fully into view ($listBounds), " +
                "scroll=(idx=${listState.firstVisibleItemIndex}, off=${listState.firstVisibleItemScrollOffset})",
            zeroBounds.bottom <= listBounds.bottom && zeroBounds.top >= listBounds.top
        )
        zeroKey.assertIsDisplayed()
        assertTrue(
            "TV list should have scrolled down to reveal numpad",
            listState.firstVisibleItemIndex > initialIndex || listState.firstVisibleItemScrollOffset > initialOffset
        )

        compose.onNodeWithText(app.getString(R.string.screen_collapse_numbers)).performClick()
        compose.waitForIdle()
        assertEquals(initialIndex, listState.firstVisibleItemIndex)
        assertEquals(initialOffset, listState.firstVisibleItemScrollOffset)
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/expand_scroll_tv_numpad_collapsed.webp",
            roborazziOptions = screenshotOptions
        )
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h740dp-port-mdpi")
    fun transmitterBottomSheetUnavailableDevicesRevealAndRestoreOnCollapse() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        Shadow.extract<FakeConsumerIrManager>(consumerIr).hasEmitter = true
        val job = SupervisorJob()
        val manager = IrTransmitterManager(app, CoroutineScope(job + Dispatchers.IO))
        try {
            runBlocking { manager.refreshHardware() }
            compose.waitUntil(10_000) { manager.serialSettingsLoaded.value }
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(
                        transmitterManager = manager,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        onDismissRequest = {}
                    )
                }
            }
            compose.waitForIdle()
            val summaryTitle = compose.onNodeWithText(app.getString(R.string.control_current_output))
            val initialSummaryTop = summaryTitle.fetchSemanticsNode().boundsInRoot.top
            compose.onNode(isDialog()).captureRoboImage(
                "src/test/screenshots/expand_scroll_transmitter_before.webp",
                roborazziOptions = screenshotOptions
            )

            compose.onNode(hasStateDescription(app.getString(R.string.control_collapsed))).performClick()
            compose.waitForIdle()

            // Verify the last unavailable channel is visible above the bottom serial button without manual scrolling.
            val footerTop = compose.onNodeWithText(app.getString(R.string.control_serial_config))
                .fetchSemanticsNode().boundsInRoot.top
            val audioLabel = compose.onNodeWithText(app.getString(R.string.control_audio_ir))
            audioLabel.assertIsDisplayed()
            assertTrue(
                "Expanded unavailable device must be visible above footer button",
                audioLabel.fetchSemanticsNode().boundsInRoot.bottom <= footerTop
            )
            compose.onNode(isDialog()).captureRoboImage(
                "src/test/screenshots/expand_scroll_transmitter_expanded.webp",
                roborazziOptions = screenshotOptions
            )

            compose.onNode(hasStateDescription(app.getString(R.string.control_expanded))).performClick()
            compose.waitForIdle()
            val restoredSummaryTop = summaryTitle.fetchSemanticsNode().boundsInRoot.top
            assertEquals(
                "Collapsing unavailable devices must restore original sheet scroll position",
                initialSummaryTop,
                restoredSummaryTop,
                2f
            )
            compose.onNode(isDialog()).captureRoboImage(
                "src/test/screenshots/expand_scroll_transmitter_collapsed.webp",
                roborazziOptions = screenshotOptions
            )
        } finally {
            manager.release()
            runBlocking { job.cancelAndJoin() }
        }
    }

    private fun advanceFrames(count: Int) {
        repeat(count) {
            compose.mainClock.advanceTimeByFrame()
        }
        compose.waitForIdle()
    }

    private fun settleAnimations() {
        repeat(80) {
            compose.mainClock.advanceTimeByFrame()
        }
        compose.waitForIdle()
    }

    private fun tvProfile(): RemoteProfile {
        fun btn(id: String, label: String, key: ButtonKey? = null) =
            RemoteButton(id = id, label = label, key = key, rawPattern = listOf(9000, 4500, 560))

        val buttons = listOf(
            btn("power", "电源", ButtonKey.POWER),
            btn("source", "信源", ButtonKey.SOURCE),
            btn("mute", "静音", ButtonKey.MUTE),
            btn("up", "上", ButtonKey.UP),
            btn("down", "下", ButtonKey.DOWN),
            btn("left", "左", ButtonKey.LEFT),
            btn("right", "右", ButtonKey.RIGHT),
            btn("ok", "OK", ButtonKey.OK),
            btn("back", "返回", ButtonKey.BACK),
            btn("home", "主页", ButtonKey.HOME),
            btn("menu", "菜单", ButtonKey.MENU),
            btn("vol_up", "音量+", ButtonKey.VOLUME_UP),
            btn("vol_down", "音量-", ButtonKey.VOLUME_DOWN),
            btn("ch_up", "频道+", ButtonKey.CHANNEL_UP),
            btn("ch_down", "频道-", ButtonKey.CHANNEL_DOWN)
        ) + (0..9).map { btn("num_$it", "$it") }
        return RemoteProfile(id = "test_tv", name = "客厅电视", category = DeviceCategory.TV, buttons = buttons)
    }
}
