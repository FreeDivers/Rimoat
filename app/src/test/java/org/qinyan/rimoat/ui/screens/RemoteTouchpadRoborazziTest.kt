package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Looper
import android.os.ThrowingVibrator
import android.os.ThrowingVibratorManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.NavEntryTailSettlingTracker
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.ControllerTestUsbManagerShadow
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.components.TOUCHPAD_BACK_TEST_TAG
import org.qinyan.rimoat.ui.components.TOUCHPAD_TEST_TAG
import org.qinyan.rimoat.ui.components.supportsTouchpad
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers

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
    fun eligibilityMatchesAllAppliancesWithFourCardinalDirections() {
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.TV).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.IPTV).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.PROJECTOR, applianceType = ApplianceType.PROJECTOR).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.AUDIO, applianceType = ApplianceType.AUDIO).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.CUSTOM, applianceType = ApplianceType.ROBOT_VACUUM).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.CUSTOM, applianceType = ApplianceType.CUSTOM).supportsTouchpad())
        assertTrue(tvProfile(category = DeviceCategory.FAN, applianceType = ApplianceType.FAN).supportsTouchpad())

        assertFalse(
            RemoteProfile("tv_no_dpad", "极简电视", category = DeviceCategory.TV, buttons = listOf(
                necKey("power", "电源", 0x01, ButtonKey.POWER, "power")
            )).supportsTouchpad()
        )
        assertFalse(
            RemoteProfile("amp_partial_dpad", "功放", category = DeviceCategory.AUDIO, applianceType = ApplianceType.AUDIO, buttons = listOf(
                necKey("up", "上", 0x11, ButtonKey.UP),
                necKey("down", "下", 0x12, ButtonKey.DOWN),
                necKey("left", "左", 0x13, ButtonKey.LEFT)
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

            // One-hand thumb-reachable Back corner button meets >= 48dp touch target and sends Back without firing OK.
            sent.clear()
            val backCorner = compose.onNodeWithTag(TOUCHPAD_BACK_TEST_TAG).assertIsDisplayed()
            val backCornerBounds = backCorner.fetchSemanticsNode().boundsInRoot
            assertTrue("Touchpad Back button width must be >= 48dp", backCornerBounds.width >= 48f)
            assertTrue("Touchpad Back button height must be >= 48dp", backCornerBounds.height >= 48f)
            backCorner.performClick()
            compose.waitForIdle()
            assertEquals(listOf(0x16), sentCommands(sent))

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
            compose.onAllNodesWithTag(TOUCHPAD_BACK_TEST_TAG).assertCountEquals(0)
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

    @Test
    fun amplifierWithFourDirectionsSupportsOneHandTouchpadAndBackCorner() {
        val sent = mutableListOf<IrSignal>()
        val amp = tvProfile(
            id = "amp_denon",
            name = "客厅功放",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(amp.id, initialProfile = amp, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_enter_touchpad))
                .assertIsDisplayed()
                .performClick()
            compose.waitForIdle()

            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).assertIsDisplayed()
            compose.onNodeWithTag(TOUCHPAD_BACK_TEST_TAG).assertIsDisplayed().performClick()
            compose.onNodeWithTag(TOUCHPAD_TEST_TAG).performTouchInput { click(center) }
            compose.waitForIdle()
            assertEquals(listOf(0x16, 0x15), sentCommands(sent))
            capture("touchpad_amplifier_portrait_active")
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    fun scrollableRemoteKeyDoesNotVibrateOnCancelledScrollAndAlignsHapticOneToOneWithTransmit() {
        Settings.System.putInt(app.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        val vibrator = object : ThrowingVibrator(throwOnVibrate = false) {
            override fun areEffectsSupported(vararg effectIds: Int): IntArray =
                IntArray(effectIds.size) { Vibrator.VIBRATION_EFFECT_SUPPORT_YES }
            override fun vibrate(effect: VibrationEffect, attributes: VibrationAttributes) = vibrate(effect)
        }
        val manager = ThrowingVibratorManager(vibrator)
        val hapticContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == Context.VIBRATOR_MANAGER_SERVICE) manager else super.getSystemService(name)
        }
        val sent = mutableListOf<IrSignal>()
        val profile = tvProfile(id = "tv_haptic_scroll", name = "书房电视")
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, onTransmitSignal = { sent += it })
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalContext provides hapticContext) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        RemoteControlScreen(vm, onBack = {})
                    }
                }
            }
            compose.waitForIdle()
            val powerKey = compose.onNodeWithContentDescription("电源").assertIsDisplayed()

            // Pointer-down followed by vertical scroll / cancel must neither vibrate nor transmit.
            powerKey.performTouchInput {
                down(center)
                moveBy(Offset(0f, -140f))
                up()
            }
            compose.waitForIdle()
            assertEquals("Cancelled scroll gesture must not emit false-positive haptic", 0, vibrator.vibrateEffectCallCount)
            assertTrue("Cancelled scroll gesture must not transmit IR", sent.isEmpty())

            // Clean tap vibrates once in strict 1:1 lockstep with actual IR transmit.
            powerKey.performTouchInput { click(center) }
            compose.waitForIdle()
            assertEquals(1, vibrator.vibrateEffectCallCount)
            assertEquals(listOf(0x01), sentCommands(sent))
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(
        sdk = [35],
        qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
        application = Application::class,
        shadows = [ControllerTestUsbManagerShadow::class]
    )
    fun controlLearningGatesDisableEntriesShowReasonHintsAndAllowMidSessionExit() {
        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val shadowUsb = Shadow.extract<ControllerTestUsbManagerShadow>(usbManager)
        shadowUsb.reset()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val availableFlow = MutableStateFlow(false)
        val fakeBuiltIn = object : IrLearner {
            override val type: LearnerType = LearnerType.HUAWEI_OEM
            override val isAvailable: StateFlow<Boolean> = availableFlow
            override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
            override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> =
                Result.success(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
            override fun cancel() {}
        }
        val tx = IrTransmitterManager(app, scope)
        val rx = IrLearnerManager(app, scope) { fakeBuiltIn }
        val base = tvProfile(id = "tv_gate", name = "客厅电视")
        val seeded = base.copy(
            buttons = base.buttons.map { btn ->
                if (btn.key == ButtonKey.HOME) {
                    btn.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = ButtonKey.HOME.name,
                            signalVersion = base.signalVersionFor(btn),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                } else btn
            }
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = seeded.id,
            transmitterManager = tx,
            learnerManager = rx,
            initialProfile = seeded
        ).also { store.put("remote", it) }

        val reasonActionLabel = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonActionLabel } == true
        }
        val noReceiverMsg = app.getString(R.string.home_learn_unavailable_no_receiver)
        val usbPermMsg = app.getString(R.string.home_learn_unavailable_usb_permission_required)

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.receiveCapability.value == ControlReceiveCapability.DemoNoHardware
            }
            compose.waitForIdle()

            // The first tap on the disabled learning toggle explains the restriction.
            val topToggle = compose.onNodeWithTag("control_learning_toggle")
                .assertIsDisplayed()
                .assertIsNotEnabled()
                .assert(hasReasonAction)

            topToggle.performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertFalse(vm.isLearningMode.value)
            compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
            capture("control_learning_gate_no_receiver")
            compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
            compose.waitForIdle()

            fun openMatchLearnButton(): SemanticsNodeInteraction {
                compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
                compose.waitForIdle()
                compose.onNodeWithText(app.getString(R.string.match_control_menu_status)).performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("match_row_home").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("match_row_home").performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("match_key_learn_button").fetchSemanticsNodes().isNotEmpty()
                }
                return compose.onNodeWithTag("match_key_learn_button")
                    .assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction)
            }

            openMatchLearnButton().performTouchInput { click() }
            compose.waitForIdle()
            compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
            compose.onAllNodesWithTag("match_key_learn_button").assertCountEquals(0)
            assertNull(vm.learningDialogButton.value)
            capture("control_match_learn_no_receiver")
            compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
            compose.waitForIdle()

            val matchLearnNode = openMatchLearnButton().fetchSemanticsNode()
            val matchReasonAction = matchLearnNode.config[SemanticsActions.CustomActions]
                .first { it.label == reasonActionLabel }
            compose.runOnIdle { assertTrue(matchReasonAction.action()) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
            }
            assertNull(vm.learningDialogButton.value)
            compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
            compose.waitForIdle()

            // A single tap also explains the restriction in the layout editor.
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.control_edit_panel)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("panel_tile_menu_home").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("panel_tile_menu_home").performClick()
            compose.waitForIdle()
            val tileLearn = compose.onNodeWithTag("panel_tile_action_learn_home")
                .assertIsDisplayed()
                .assertIsNotEnabled()
                .assert(hasReasonAction)
            tileLearn.performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
            }
            assertNull(vm.learningDialogButton.value)
            compose.waitForIdle()
            compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
            capture("control_panel_learn_no_receiver")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("control_learning_toggle").fetchSemanticsNodes().isNotEmpty()
            }

            // 4. Attach USB receiver awaiting authorization -> TalkBack action shows USB-permission reason.
            val tiqiaa = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
                ReflectionHelpers.setField(dev, "mName", "/dev/bus/usb/001/007")
                ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
                ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
                ReflectionHelpers.setField(dev, "mProductName", "Tiqiaa IR")
            }
            shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
            shadowUsb.permissions[tiqiaa.deviceName] = false
            runBlocking { tx.refreshHardware() }
            rx.scanUsbDevices()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.receiveCapability.value == ControlReceiveCapability.UsbPermissionRequired
            }
            compose.waitForIdle()
            val usbToggleNode = compose.onNodeWithTag("control_learning_toggle")
                .assertIsNotEnabled()
                .assert(hasReasonAction)
                .fetchSemanticsNode()
            val usbReasonAction = usbToggleNode.config[SemanticsActions.CustomActions]
                .first { it.label == reasonActionLabel }
            compose.runOnIdle { assertTrue(usbReasonAction.action()) }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(usbPermMsg).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(usbPermMsg).assertIsDisplayed()
            assertTrue(shadowUsb.requested.isEmpty())

            // 5. Receiver ready -> enter learning mode -> unplug mid-session -> toggle stays enabled to EXIT.
            shadowUsb.reset()
            availableFlow.value = true
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                vm.receiveCapability.value.isLearningHardwareReady
            }
            compose.waitForIdle()
            compose.onAllNodesWithText(usbPermMsg).assertCountEquals(0)
            compose.runOnIdle { assertFalse(usbReasonAction.action()) }
            compose.onNodeWithTag("control_learning_toggle").assertIsEnabled().performTouchInput { click() }
            compose.waitForIdle()
            assertTrue(vm.isLearningMode.value)

            availableFlow.value = false
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !vm.receiveCapability.value.isLearningHardwareReady
            }
            compose.waitForIdle()
            // Still enabled while isLearningMode == true so the user can exit learning mode cleanly!
            compose.onNodeWithTag("control_learning_toggle").assertIsEnabled().performClick()
            compose.waitForIdle()
            assertFalse(vm.isLearningMode.value)
            compose.onNodeWithTag("control_learning_toggle").assertIsNotEnabled()
        } finally {
            shadowUsb.reset()
            tx.release()
            rx.unregisterReceiver()
            compose.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        }
    }

    @Test
    fun navEntryTailSettlingTrackerUnlocksEnteringTailAndBlocksExitingOrPaused() {
        val tracker = NavEntryTailSettlingTracker(settleThresholdPx = 12f)

        // Entering STARTED screen starts displaced off-screen -> blocked while visibly sliding.
        assertFalse(tracker.onLifecycleState(Lifecycle.State.STARTED, hostResumed = true))
        assertFalse(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = 400f, offsetY = 0f))
        assertFalse(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = 25f, offsetY = 0f))

        // Arrives within sub-threshold tail window -> unlocks immediately before spring finishes!
        assertTrue(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = 6f, offsetY = 0f))
        assertTrue(tracker.isEnteringTailSettled)
        assertTrue(tracker.onLifecycleState(Lifecycle.State.STARTED, hostResumed = true))

        // Host Activity pauses mid-tail -> immediately re-blocks.
        assertFalse(tracker.onLifecycleState(Lifecycle.State.STARTED, hostResumed = false))
        assertFalse(tracker.isEnteringTailSettled)

        // Transition completes -> RESUMED is interactive.
        assertTrue(tracker.onLifecycleState(Lifecycle.State.RESUMED, hostResumed = true))

        // Exiting transition (RESUMED -> STARTED at x=0) must remain strictly blocked.
        assertFalse(tracker.onLifecycleState(Lifecycle.State.STARTED, hostResumed = true))
        assertFalse(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = 0f, offsetY = 0f))
        assertFalse(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = 2f, offsetY = 0f))

        // Backgrounded (CREATED) resets state so a later pop-back re-entry can unlock at its tail too.
        assertFalse(tracker.onLifecycleState(Lifecycle.State.CREATED, hostResumed = true))
        assertFalse(tracker.onLifecycleState(Lifecycle.State.STARTED, hostResumed = true))
        assertFalse(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = -100f, offsetY = 0f))
        assertTrue(tracker.onPositionInRoot(Lifecycle.State.STARTED, hostResumed = true, offsetX = -3f, offsetY = 0f))
    }
}
