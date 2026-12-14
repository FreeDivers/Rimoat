package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.components.TOUCHPAD_TEST_TAG
import org.qinyan.rimoat.ui.components.supportsTouchpad
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RemoteTouchpadRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )
    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        app.getSharedPreferences("rimoat_touchpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun necKey(id: String, label: String, command: Int, key: ButtonKey, icon: String? = null) =
        RemoteButton(
            id = id,
            label = label,
            iconName = icon,
            signalType = SignalType.NEC,
            necAddress = 0x00FF,
            necCommand = command,
            builtinLabel = key.name,
            key = key
        )

    private fun tvProfile(
        id: String = "tv_living",
        name: String = "客厅电视",
        category: DeviceCategory = DeviceCategory.TV,
        applianceType: ApplianceType = ApplianceType.STREAMING_BOX,
        includeBack: Boolean = true
    ): RemoteProfile {
        val buttons = buildList {
            add(necKey("power", "电源", 0x01, ButtonKey.POWER, "power"))
            add(necKey("tv_up", "上", 0x11, ButtonKey.UP))
            add(necKey("tv_down", "下", 0x12, ButtonKey.DOWN))
            add(necKey("tv_left", "左", 0x13, ButtonKey.LEFT))
            add(necKey("tv_right", "右", 0x14, ButtonKey.RIGHT))
            add(necKey("tv_ok", "OK", 0x15, ButtonKey.OK))
            if (includeBack) add(necKey("back", "返回", 0x16, ButtonKey.BACK))
            add(necKey("home", "主页", 0x17, ButtonKey.HOME))
            add(necKey("menu", "菜单", 0x18, ButtonKey.MENU))
            add(necKey("vol_down", "音量-", 0x21, ButtonKey.VOLUME_DOWN))
            add(necKey("mute", "静音", 0x22, ButtonKey.MUTE))
            add(necKey("vol_up", "音量+", 0x23, ButtonKey.VOLUME_UP))
        }
        return RemoteProfile(
            id = id,
            name = name,
            category = category,
            applianceType = applianceType,
            buttons = buttons
        )
    }

    private fun capture(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

    private fun sentCommands(signals: List<IrSignal>): List<Int> =
        signals.filterIsInstance<IrSignal.Nec>().map { it.command }

    @Test
    fun eligibilityMatchesTvAndProjectorWithDirectionsOnly() {
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.TV).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.PROJECTOR, applianceType = ApplianceType.PROJECTOR).supportsTouchpad())

        assertFalse(tvProfile(category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD).supportsTouchpad())
        assertFalse(tvProfile(category = DeviceCategory.CUSTOM, applianceType = ApplianceType.CUSTOM).supportsTouchpad())
        assertFalse(tvProfile(category = DeviceCategory.FAN, applianceType = ApplianceType.FAN).supportsTouchpad())
        assertFalse(
            RemoteProfile("tv_no_dpad", "极简电视", category = DeviceCategory.TV, buttons = listOf(
                necKey("power", "电源", 0x01, ButtonKey.POWER, "power")
            )).supportsTouchpad()
        )
    }

    @Test
    fun portraitTouchpadGesturesRepeatRestCancelAndPersistence() {
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile()
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            val enterLabel = app.getString(R.string.control_enter_touchpad)
            val leaveLabel = app.getString(R.string.control_leave_touchpad)
            compose.onNodeWithContentDescription(enterLabel).assertIsDisplayed()
            capture("touchpad_tv_portrait_before")

            compose.onNodeWithContentDescription(enterLabel).performClick()
            compose.waitForIdle()

            assertTrue(RemoteTouchpadPreferences.get(app).isEnabled(profile.id))
            assertFalse(RemoteTouchpadPreferences.get(app).isEnabled("other_remote"))
            compose.onNodeWithContentDescription(leaveLabel).assertIsDisplayed()
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).assertIsDisplayed()
            // Power is intentionally excluded from blind touchpad quick keys.
            compose.onNodeWithContentDescription("电源").assertDoesNotExist()
            compose.onNode(hasContentDescription("返回") and hasAnyAncestor(hasTestTag("touchpad_quick_keys"))).assertIsDisplayed()
            compose.onNodeWithContentDescription("主页").assertIsDisplayed()
            compose.onNodeWithContentDescription("菜单").assertIsDisplayed()
            compose.onNodeWithContentDescription("音量-").assertIsDisplayed()
            compose.onNodeWithContentDescription("静音").assertIsDisplayed()
            compose.onNodeWithContentDescription("音量+").assertIsDisplayed()
            capture("touchpad_tv_portrait_active")

            val pad = compose.onNodeWithTag(TOUCHPAD_TEST_TAG)
            // Single-finger directional swipes fire exactly once per swipe.
            pad.performTouchInput { swipeUp(startY = centerY, endY = centerY - 120f, durationMillis = 120) }
            pad.performTouchInput { swipeDown(startY = centerY, endY = centerY + 120f, durationMillis = 120) }
            pad.performTouchInput { swipeLeft(startX = centerX, endX = centerX - 120f, durationMillis = 120) }
            pad.performTouchInput { swipeRight(startX = centerX, endX = centerX + 120f, durationMillis = 120) }
            compose.waitForIdle()
            assertEquals(listOf(0x11, 0x12, 0x13, 0x14), sentCommands(sent))

            // Quick tap fires OK.
            sent.clear()
            pad.performTouchInput { click(center) }
            compose.waitForIdle()
            assertEquals(listOf(0x15), sentCommands(sent))

            // Resting thumb longer than longPressTimeout does not accidentally fire OK.
            sent.clear()
            pad.performTouchInput {
                down(center)
                advanceEventTime(650)
                up()
            }
            compose.waitForIdle()
            assertTrue("Resting finger must not send OK", sent.isEmpty())

            // Resting thumb then swiping still triggers the direction.
            pad.performTouchInput {
                down(center)
                advanceEventTime(650)
                moveTo(Offset(center.x + 120f, center.y))
                advanceEventTime(40)
                up()
            }
            compose.waitForIdle()
            assertEquals(listOf(0x14), sentCommands(sent))

            // Swipe and hold repeats automatically after ~450ms + 180ms intervals.
            sent.clear()
            compose.mainClock.autoAdvance = false
            pad.performTouchInput {
                down(center)
                moveTo(Offset(center.x + 100f, center.y))
            }
            compose.mainClock.advanceTimeBy(16)
            assertEquals(listOf(0x14), sentCommands(sent))
            compose.mainClock.advanceTimeBy(460)
            compose.mainClock.advanceTimeBy(200)
            assertTrue("Holding after swipe should repeat direction", sentCommands(sent).size >= 2)
            assertTrue(sentCommands(sent).all { it == 0x14 })
            pad.performTouchInput { up() }
            val countAfterRelease = sent.size
            compose.mainClock.advanceTimeBy(400)
            assertEquals("Repeat must stop on release", countAfterRelease, sent.size)
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()

            // Two-finger tap fires Back.
            sent.clear()
            pad.performTouchInput {
                down(0, Offset(center.x - 40f, center.y))
                down(1, Offset(center.x + 40f, center.y))
                advanceEventTime(80)
                up(0)
                up(1)
            }
            compose.waitForIdle()
            assertEquals(listOf(0x16), sentCommands(sent))

            // Two-finger swipe left also fires Back.
            sent.clear()
            pad.performTouchInput {
                down(0, Offset(center.x + 60f, center.y - 20f))
                down(1, Offset(center.x + 60f, center.y + 20f))
                advanceEventTime(40)
                moveTo(0, Offset(center.x - 60f, center.y - 20f))
                moveTo(1, Offset(center.x - 60f, center.y + 20f))
                advanceEventTime(40)
                up(0)
                up(1)
            }
            compose.waitForIdle()
            assertEquals(listOf(0x16), sentCommands(sent))

            // Quick key row works directly.
            sent.clear()
            compose.onNodeWithContentDescription("音量+").performClick()
            compose.waitForIdle()
            assertEquals(listOf(0x23), sentCommands(sent))

            // TalkBack custom accessibility actions dispatch directions and back.
            sent.clear()
            val semantics = pad.fetchSemanticsNode().config
            val actions = semantics[SemanticsActions.CustomActions]
            assertEquals(listOf("上", "下", "左", "右", "返回"), actions.map { it.label })
            compose.runOnUiThread {
                actions.first { it.label == "上" }.action()
                actions.first { it.label == "返回" }.action()
                semantics[SemanticsActions.OnClick].action?.invoke()
            }
            compose.waitForIdle()
            assertEquals(listOf(0x11, 0x16, 0x15), sentCommands(sent))
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    fun darkPureBlackTouchpadShowsGlowAndLearningModeExitsTouchpad() {
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile(id = "box_dark", name = "卧室电视盒子")
        RemoteTouchpadPreferences.get(app).setEnabled(profile.id, true)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).assertIsDisplayed()
            capture("touchpad_dark_pure_black_idle")

            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).performTouchInput {
                swipeRight(startX = centerX, endX = centerX + 120f, durationMillis = 60)
            }
            compose.mainClock.advanceTimeBy(80)
            capture("touchpad_dark_pure_black_glow")
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            assertEquals(listOf(0x14), sentCommands(sent))

            // Entering learning mode exits touchpad and restores D-pad for button learning.
            compose.onNodeWithContentDescription(app.getString(R.string.control_enter_learning)).performClick()
            compose.waitForIdle()
            assertFalse(RemoteTouchpadPreferences.get(app).isEnabled(profile.id))
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).assertDoesNotExist()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_learning_mode_banner)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_learning_mode_banner)).assertIsDisplayed()
            capture("touchpad_learning_exit")
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    fun projectorMissingBackExplainsUnavailabilityAfterThreeAttempts() {
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile(
            id = "pjt_room",
            name = "卧室投影仪",
            category = DeviceCategory.PROJECTOR,
            applianceType = ApplianceType.PROJECTOR,
            includeBack = false
        )
        RemoteTouchpadPreferences.get(app).setEnabled(profile.id, true)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            val pad = compose.onNodeWithTag(TOUCHPAD_TEST_TAG)
            pad.assertIsDisplayed()
            repeat(3) {
                pad.performTouchInput {
                    down(0, Offset(center.x - 40f, center.y))
                    down(1, Offset(center.x + 40f, center.y))
                    advanceEventTime(60)
                    up(0)
                    up(1)
                }
                compose.waitForIdle()
            }
            assertTrue("Missing back signal must not transmit", sent.isEmpty())
            compose.onNodeWithText(app.getString(R.string.control_unavailable_tapped, "返回")).assertIsDisplayed()
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi", application = Application::class)
    fun landscapeTouchpadUsesTwoPanes() {
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile(id = "tv_land", name = "客厅电视")
        RemoteTouchpadPreferences.get(app).setEnabled(profile.id, true)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            val padBounds = compose.onNodeWithTag(TOUCHPAD_TEST_TAG).fetchSemanticsNode().boundsInRoot
            val quickBounds = compose.onNodeWithTag("touchpad_quick_pane").fetchSemanticsNode().boundsInRoot
            assertTrue("Touchpad should sit in the left pane", padBounds.right <= quickBounds.left)
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).performTouchInput { click(center) }
            compose.onNodeWithContentDescription("主页").performClick()
            compose.waitForIdle()
            assertEquals(listOf(0x15, 0x17), sentCommands(sent))
            capture("touchpad_tv_landscape_active")
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h640dp-mdpi", application = Application::class)
    fun narrowScreenWithDoubleFontScaleKeepsTouchpadAndQuickKeysAccessible() {
        RuntimeEnvironment.setFontScale(2f)
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile(id = "tv_narrow", name = "客厅电视盒子")
        RemoteTouchpadPreferences.get(app).setEnabled(profile.id, true)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            val padNode = compose.onNodeWithTag(TOUCHPAD_TEST_TAG)
            padNode.assertIsDisplayed()
            assertTrue(padNode.fetchSemanticsNode().boundsInRoot.height >= 230f)
            padNode.performTouchInput { swipeUp(startY = centerY, endY = centerY - 100f, durationMillis = 100) }
            compose.onNode(hasContentDescription("返回") and hasAnyAncestor(hasTestTag("touchpad_quick_keys")))
                .performScrollTo()
                .performClick()
            compose.waitForIdle()
            assertEquals(listOf(0x11, 0x16), sentCommands(sent))
            capture("touchpad_narrow_200_font")
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            compose.runOnIdle { store.clear() }
        }
    }
}
