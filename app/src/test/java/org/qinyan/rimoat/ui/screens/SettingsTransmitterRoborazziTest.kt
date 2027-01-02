package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.ui.components.SettingsAction
import org.qinyan.rimoat.ui.components.UpdateSettingsRow
import org.qinyan.rimoat.ui.components.shortLabelRes
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AppUpdateState
import org.qinyan.rimoat.ui.viewmodel.UpdatePhase

import android.app.Application
import android.content.Context
import android.hardware.ConsumerIrManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.ChannelChoice
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class,
    shadows = [FakeConsumerIrManager::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class SettingsTransmitterRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule val screenshotChecks = ErrorCollector()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun automaticChannelPrefersBuiltInWithHeadsetAndPreservesManualAudioSelection() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        Shadow.extract<FakeConsumerIrManager>(consumerIr).hasEmitter = true
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setOutputDevices(
            listOf(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_WIRED_HEADSET).build())
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        manager.setForceMockMode(false)
        manager.selectTransmitterType(null)

        try {
            runBlocking { manager.refreshHardware() }
            composeRule.waitUntil(10_000) {
                manager.transmitterType.value == TransmitterType.BUILT_IN &&
                    manager.audioTransmitter.output.value.connection != null
            }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(
                        transmitterManager = manager,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        onDismissRequest = {}
                    )
                }
            }

            val autoLabel = app.getString(R.string.control_auto_select)
            val builtInLabel = app.getString(R.string.control_builtin_ir)
            val audioLabel = app.getString(R.string.control_audio_ir)
            composeRule.onNode(hasText(app.getString(R.string.control_available_devices)) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            composeRule.onNode(hasText(autoLabel) and hasClickAction()).assertIsSelected()
            composeRule.onNode(hasText(builtInLabel) and !hasClickAction()).assertIsDisplayed()
            assertEquals(TransmitterType.BUILT_IN, manager.currentTransmitterType())
            capture("transmitter_auto_builtin_with_headset", dialog = true)

            val audioOption = composeRule.onNode(hasText(audioLabel) and hasClickAction())
            val confirmLabel = app.getString(R.string.audio_ir_confirm)
            audioOption.assertIsNotSelected().performScrollTo().performClick()
            composeRule.onNodeWithText(app.getString(R.string.audio_ir_message)).assertIsDisplayed()
            captureConfirmation(app, "transmitter_audio_confirmation")
            composeRule.onNodeWithText(app.getString(R.string.control_cancel)).performClick()
            assertEquals(ChannelChoice.Auto, manager.channelChoice.value)
            assertFalse(manager.audioTransmitter.isReady.value)
            audioOption.performClick()
            composeRule.onNodeWithText(confirmLabel).assertIsEnabled().performTouchInput { click() }
            composeRule.waitUntil(10_000) { manager.transmitterType.value == TransmitterType.AUDIO }
            audioOption.assertIsSelected().assert(hasText(app.getString(R.string.audio_ir_confirmed)))
            assertTrue(manager.audioTransmitter.isReady.value)
            composeRule.onNode(hasText(audioLabel) and !hasClickAction()).assertIsDisplayed()
            assertEquals(TransmitterType.AUDIO, manager.currentTransmitterType())
            capture("transmitter_manual_audio_with_builtin", dialog = true)

            composeRule.onNode(hasText(autoLabel) and hasClickAction()).performClick()
            composeRule.waitUntil(10_000) { manager.transmitterType.value == TransmitterType.BUILT_IN }
            composeRule.onNode(hasText(autoLabel) and hasClickAction()).assertIsSelected()
            composeRule.onNode(hasText(builtInLabel) and !hasClickAction()).assertIsDisplayed()
            assertNull(manager.selectedTransmitterType.value)
            assertFalse(manager.audioTransmitter.isReady.value)
            assertEquals(TransmitterType.BUILT_IN, manager.currentTransmitterType())
            audioOption.performScrollTo().performClick()
            shadowOf(audioManager).setOutputDevices(
                listOf(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_HEADSET).build())
            )
            runBlocking { manager.refreshHardware() }
            composeRule.onNodeWithText(confirmLabel).assertIsNotEnabled().performTouchInput { click() }
            composeRule.onNodeWithText(app.getString(R.string.audio_ir_route_changed)).assertIsDisplayed()
            assertEquals(ChannelChoice.Auto, manager.channelChoice.value)
            captureConfirmation(app, "transmitter_audio_connection_changed")
            composeRule.onNodeWithText(app.getString(R.string.control_cancel)).performClick()
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun settingsShowsTransmitterChannelPickerInsteadOfMockModeSwitch() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val previousOutputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        transmitterManager.setForceMockMode(false)
        transmitterManager.selectTransmitterType(null)
        val themePreferences = ThemePreferences(app)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            composeRule.waitUntil(10_000) { transmitterManager.serialSettingsLoaded.value }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(viewModel = viewModel.settings, onBack = {}, backupViewModel = viewModel.backup)
                }
            }

            val channelTitle = app.getString(R.string.control_ir_channel)
            val autoLabel = app.getString(R.string.control_auto_select)
            val demoLabel = app.getString(R.string.control_demo_mode)
            val doneLabel = app.getString(R.string.control_done)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(channelTitle))
            composeRule.waitForIdle()

            composeRule.onNodeWithText("模拟模式").assertDoesNotExist()
            composeRule.onNodeWithText(channelTitle).assertIsDisplayed()
            composeRule.onNodeWithText(autoLabel).assertIsDisplayed()

            capture("settings_transmitter_before", dialog = false)

            composeRule.onNodeWithText(channelTitle).performClick()
            composeRule.waitForIdle()

            composeRule.onNode(isDialog()).assertIsDisplayed()
            composeRule.onNodeWithText("无可用硬件", substring = true).assertDoesNotExist()
            composeRule.onNodeWithText("不发射红外").assertDoesNotExist()
            val demoOption = composeRule.onNode(
                hasText(demoLabel) and hasClickAction() and hasAnyAncestor(isDialog())
            )
            demoOption.assertIsDisplayed()
            composeRule.onAllNodesWithText(demoLabel).fetchSemanticsNodes().let { nodes ->
                assertEquals(2, nodes.size)
            }
            capture("settings_transmitter_sheet", dialog = true)

            composeRule.onNodeWithText(app.getString(R.string.control_auto_demo_fallback)).assertIsDisplayed()
            assertEquals(ChannelChoice.Auto, transmitterManager.channelChoice.value)
            demoOption.performClick()
            composeRule.waitForIdle()
            assertEquals(ChannelChoice.Demo, transmitterManager.channelChoice.value)
            assertTrue(transmitterManager.forceMockMode.value)
            assertNull(transmitterManager.selectedTransmitterType.value)

            composeRule.onNode(hasText(doneLabel) and hasAnyAncestor(isDialog())).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText(demoLabel).assertIsDisplayed()
            capture("settings_transmitter_after", dialog = false)

            // Settings must keep the previous choice until explicit confirmation.
            shadowOf(audioManager).setOutputDevices(
                listOf(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_WIRED_HEADSET).build())
            )
            runBlocking { transmitterManager.refreshHardware() }
            composeRule.waitUntil(10_000) {
                transmitterManager.audioTransmitter.output.value.connection != null
            }
            composeRule.onNodeWithText(channelTitle).performClick()
            composeRule.waitForIdle()

            val audioChannelTitle = app.getString(R.string.control_audio_ir)
            val audioOptionMatcher = hasText(audioChannelTitle) and hasClickAction() and
                hasAnyAncestor(isDialog())
            composeRule.waitUntil(10_000) {
                composeRule.onAllNodes(audioOptionMatcher).fetchSemanticsNodes().size == 1
            }
            composeRule.onNode(audioOptionMatcher)
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            assertEquals(ChannelChoice.Demo, transmitterManager.channelChoice.value)
            composeRule.onNodeWithText(app.getString(R.string.audio_ir_confirm)).performClick()
            composeRule.waitUntil(10_000) {
                transmitterManager.transmitterType.value == TransmitterType.AUDIO
            }
            composeRule.waitForIdle()
            composeRule.onNode(audioOptionMatcher).assertIsSelected()
            assertEquals(ChannelChoice.Hardware(TransmitterType.AUDIO), transmitterManager.channelChoice.value)
            assertFalse(transmitterManager.forceMockMode.value)
            assertEquals(TransmitterType.AUDIO, transmitterManager.selectedTransmitterType.value)

            composeRule.onNode(hasText(doneLabel) and hasAnyAncestor(isDialog())).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.control_audio_ir)).assertIsDisplayed()
        } finally {
            shadowOf(audioManager).setOutputDevices(previousOutputDevices)
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun hardwareStatusButtonUsesDemoModeTextInsteadOfSimulationMode() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val demoLabel = app.getString(R.string.control_demo_mode)
        val contentDesc = app.getString(R.string.control_channel_settings)

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                HardwareStatusButton(
                    transmitterType = TransmitterType.MOCK,
                    isReady = true,
                    forceMock = false,
                    onClick = {}
                )
            }
        }

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, demoLabel)
        ).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(contentDesc).assertIsDisplayed()
    }

    private fun capture(name: String, dialog: Boolean = false) {
        screenshotChecks.checkSucceeds {
            (if (dialog) composeRule.onNode(isDialog()) else composeRule.onRoot()).captureRoboImage(
                "src/test/screenshots/$name.webp", roborazziOptions = screenshotOptions
            )
        }
    }

    private fun captureConfirmation(app: Application, name: String) {
        screenshotChecks.checkSucceeds {
            composeRule.onNode(isDialog() and hasAnyDescendant(hasText(app.getString(R.string.audio_ir_title))))
                .captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = screenshotOptions)
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    @OptIn(ExperimentalMaterial3Api::class)
    fun narrowLargeAudioConfirmationStaysReachableAfterReconnectingUsb() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val headset = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_USB_HEADSET).build()
        shadowOf(am).setOutputDevices(listOf(headset))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        manager.selectTransmitterType(TransmitterType.AUDIO)
        try {
            runBlocking { manager.refreshHardware() }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(manager, rememberModalBottomSheetState(skipPartiallyExpanded = true), {})
                }
            }
            assertEquals(2f, app.resources.configuration.fontScale)
            val pending = composeRule.onNodeWithText(app.getString(R.string.audio_ir_pending))
            pending.performScrollTo().assertIsDisplayed().assertIsSelected()
            capture("transmitter_audio_pending_dark_320_200", dialog = true)
            pending.performClick()
            composeRule.onNodeWithText(app.getString(R.string.audio_ir_message)).assertIsDisplayed()
            val confirm = composeRule.onNodeWithText(app.getString(R.string.audio_ir_confirm))
            confirm.assertIsDisplayed().assertIsEnabled()
            composeRule.onNodeWithText(app.getString(R.string.control_cancel)).assertIsDisplayed()
            captureConfirmation(app, "transmitter_audio_confirmation_dark_320_200")
            confirm.performClick()
            composeRule.waitUntil(10_000) { manager.audioTransmitter.isReady.value }
            composeRule.onNodeWithText(app.getString(R.string.audio_ir_confirmed)).performScrollTo().assertIsSelected()
            capture("transmitter_audio_confirmed_dark_320_200", dialog = true)
            shadowOf(am).setOutputDevices(emptyList())
            runBlocking { manager.refreshHardware() }
            assertFalse(manager.audioTransmitter.isReady.value)
            composeRule.waitUntil(10_000) { !manager.isReady.value }
            composeRule.onNodeWithText(app.getString(R.string.control_current_not_ready)).performScrollTo().assertIsDisplayed()
            capture("transmitter_audio_unplugged_dark_320_200", dialog = true)
            shadowOf(am).setOutputDevices(listOf(headset))
            runBlocking { manager.refreshHardware() }
            pending.performScrollTo().assertIsDisplayed()
            assertFalse(manager.audioTransmitter.isReady.value)
            assertNull(manager.lastTransmitLog.value)
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun lightNarrowLargeTextChannelChoice() = themedChannelChoice("light", dark = false)

    @Test @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun darkNarrowLargeTextChannelChoice() = themedChannelChoice("dark", dark = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun amoledNarrowLargeTextChannelChoice() = themedChannelChoice("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "ja-w320dp-h891dp-mdpi")
    fun dynamicLightNarrowLargeTextChannelChoice() = themedChannelChoice("dynamic_light", dark = false, dynamic = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h891dp-mdpi")
    fun dynamicDarkNarrowLargeTextChannelChoice() = themedChannelChoice("dynamic_dark", dark = true, dynamic = true)

    private fun themedChannelChoice(name: String, dark: Boolean, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope)
        manager.setChannelChoice(ChannelChoice.Auto)
        val vm = PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
        var actualFontScale = 0f
        try {
            composeRule.setContent {
                actualFontScale = LocalDensity.current.fontScale
                IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                    SettingsScreen(vm.settings, {}, backupViewModel = vm.backup)
                }
            }
            assertEquals(2f, app.resources.configuration.fontScale)
            composeRule.waitForIdle()
            assertEquals(2f, actualFontScale)
            val title = app.getString(R.string.control_ir_channel)
            val demo = app.getString(R.string.control_demo_mode)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            val row = composeRule.onNode(hasText(title) and hasClickAction()).fetchSemanticsNode()
            assertFalse(row.config.contains(SemanticsProperties.StateDescription))
            assertEquals(1, row.config[SemanticsProperties.Text].count { it.text == app.getString(R.string.control_auto_select) })
            capture("settings_transmitter_${name}_320_200_before")
            composeRule.onNodeWithText(title).performClick()
            composeRule.waitForIdle()
            composeRule.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.control_auto_demo_fallback)).assertExists()
            composeRule.onNode(hasText(app.getString(R.string.control_demo_heading)) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
            val demoOption = composeRule.onNode(hasText(demo) and hasClickAction() and hasAnyAncestor(isDialog()))
            demoOption.performScrollTo().assertIsDisplayed()
            capture("transmitter_${name}_320_200_before", dialog = true)
            demoOption.performClick().assertIsSelected()
            assertEquals(ChannelChoice.Demo, manager.channelChoice.value)
            composeRule.onNodeWithText(app.getString(R.string.control_auto_demo_fallback)).assertDoesNotExist()
            capture("transmitter_${name}_320_200_after", dialog = true)
            composeRule.onNodeWithText(app.getString(R.string.control_done)).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(demo).assertIsDisplayed()
            capture("settings_transmitter_${name}_320_200_after")
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun physicalChannelStatusAnnouncesReadinessWithoutChangingItsName() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val ready = mutableStateOf(false)
        val types = TransmitterType.entries.filter { it.isPhysical }
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(color = ExpressiveSurface.canvas) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            types.forEach { type ->
                                Text(app.getString(type.shortLabelRes()))
                                HardwareStatusButton(type, ready.value, false, {}, contentDescription = type.name)
                            }
                        }
                    }
                }
            }
        }
        types.forEach { type ->
            composeRule.onNodeWithContentDescription(type.name).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                    app.getString(R.string.control_channel_not_ready, app.getString(type.shortLabelRes()))))
        }
        capture("transmitter_status_not_ready")
        composeRule.runOnIdle { ready.value = true }
        types.forEach { type ->
            composeRule.onNodeWithContentDescription(type.name).assert(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(type.shortLabelRes())))
        }
        capture("transmitter_status_ready")
    }

    @Test
    fun actionsStopAcceptingClicksAsSoonAsSettingsExits() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val active = mutableStateOf(true)
        val ids = listOf(R.string.settings_rooms, R.string.settings_trash, R.string.settings_about)
        val counts = IntArray(5)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    ProvideScopedLifecycle(active = active.value) {
                        Surface(color = ExpressiveSurface.canvas) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                ids.forEachIndexed { index, id ->
                                    SettingsAction(app.getString(id), Icons.Rounded.Info, index = index, count = 5) { counts[index]++ }
                                }
                                UpdateSettingsRow(AppUpdateState(), 3, 5) { counts[3]++ }
                                UpdateSettingsRow(AppUpdateState(phase = UpdatePhase.DOWNLOADED, minimized = true), 4, 5) { counts[4]++ }
                            }
                        }
                    }
                }
            }
        }
        val actions = composeRule.onAllNodes(hasClickAction())
        actions.assertCountEquals(5)
        repeat(5) { actions[it].assertIsEnabled().performTouchInput { click() } }
        assertTrue(counts.all { it == 1 })
        capture("settings_actions_active")
        composeRule.runOnIdle { active.value = false }
        repeat(5) { actions[it].assertIsNotEnabled().performTouchInput { click() } }
        assertTrue(counts.all { it == 1 })
        capture("settings_actions_exiting")
    }

    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun unavailableManualChannelKeepsItsNameAndCanReturnToAutomatic() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        manager.setChannelChoice(ChannelChoice.Hardware(TransmitterType.USB_TIQIAA))
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(manager,
                        rememberModalBottomSheetState(skipPartiallyExpanded = true), {})
                }
            }
            composeRule.waitUntil(5_000) { manager.transmitterType.value == TransmitterType.USB_TIQIAA && !manager.isReady.value }
            composeRule.onNodeWithText(app.getString(R.string.control_current_not_ready)).assertIsDisplayed()
            composeRule.onNode(hasText(app.getString(R.string.control_pending_devices)) and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
            val unavailable = composeRule.onNodeWithText(app.getString(R.string.control_unavailable_count, 4))
            unavailable.performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.control_elksmart)).performScrollTo().assertIsDisplayed()
            capture("transmitter_unavailable_manual", dialog = true)
            composeRule.onNodeWithText(app.getString(R.string.control_auto_select)).performScrollTo().performClick().assertIsSelected()
            assertEquals(ChannelChoice.Auto, manager.channelChoice.value)
            composeRule.waitUntil(5_000) { manager.transmitterType.value == TransmitterType.MOCK }
            composeRule.onNodeWithText(app.getString(R.string.control_auto_demo_fallback)).assertExists()
            capture("transmitter_unavailable_auto", dialog = true)
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun unavailableSectionExpandAndCollapseDoesNotSnapSheetPosition() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        manager.setChannelChoice(ChannelChoice.Auto)
        lateinit var sheetState: androidx.compose.material3.SheetState
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                    TransmitterSelectionBottomSheet(manager, sheetState, {})
                }
            }
            composeRule.waitForIdle()
            val unavailableText = app.getString(R.string.control_unavailable_count, 5)
            val toggleMatcher = hasText(unavailableText)
            val initialOffset = sheetState.requireOffset()

            composeRule.mainClock.autoAdvance = false
            composeRule.onNode(toggleMatcher).performClick()
            val expandOffsets = mutableListOf(initialOffset)
            repeat(40) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                expandOffsets += sheetState.requireOffset()
            }
            // Sheet moves upward monotonically on expand without an initial layout-spacing jump.
            for (i in 1 until expandOffsets.size) {
                assertTrue(
                    "Expand offset should not reverse at frame $i: ${expandOffsets[i - 1]} -> ${expandOffsets[i]}",
                    expandOffsets[i] <= expandOffsets[i - 1]
                )
            }
            assertTrue("Sheet should expand upward", expandOffsets.last() < initialOffset)

            composeRule.onNode(toggleMatcher).performClick()
            val collapseOffsets = mutableListOf(expandOffsets.last())
            repeat(45) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                collapseOffsets += sheetState.requireOffset()
            }
            // Sheet moves downward monotonically back to its exact initial offset without an unmount snap.
            var enteredTail = false
            for (i in 1 until collapseOffsets.size) {
                val delta = collapseOffsets[i] - collapseOffsets[i - 1]
                assertTrue(
                    "Collapse offset should not reverse at frame $i: ${collapseOffsets[i - 1]} -> ${collapseOffsets[i]}",
                    delta >= 0f
                )
                if (i > 10 && delta <= 1f) {
                    enteredTail = true
                }
                if (enteredTail) {
                    assertTrue(
                        "Unexpected end-of-collapse snap at frame $i: ${collapseOffsets[i - 1]} -> ${collapseOffsets[i]}",
                        delta <= 2f
                    )
                }
            }
            assertEquals(initialOffset, collapseOffsets.last(), 0.5f)
            composeRule.mainClock.autoAdvance = true
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun darkTransmitterSheetShowsCardAndUnavailableHierarchy() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        Shadow.extract<FakeConsumerIrManager>(consumerIr).hasEmitter = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        manager.setChannelChoice(ChannelChoice.Auto)
        try {
            runBlocking { manager.refreshHardware() }
            composeRule.waitUntil(10_000) {
                manager.transmitterType.value == TransmitterType.BUILT_IN
            }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(
                        transmitterManager = manager,
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        onDismissRequest = {}
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNode(hasText(app.getString(R.string.control_auto_select)) and hasClickAction()).assertIsSelected()
            val unavailableToggle = composeRule.onNodeWithText(app.getString(R.string.control_unavailable_count, 4))
            unavailableToggle.performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.control_elksmart)).performScrollTo().assertIsDisplayed()
            capture("transmitter_dark_expanded", dialog = true)
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun settingsScreenRendersCleanlyInRtlLayout() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope)
        manager.setChannelChoice(ChannelChoice.Auto)
        val vm = PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        SettingsScreen(vm.settings, {}, backupViewModel = vm.backup)
                    }
                }
            }
            composeRule.waitForIdle()
            val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
            val backBounds = composeRule.onNodeWithContentDescription(app.getString(R.string.screen_back))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Back button moves to the right side in RTL", backBounds.center.x > rootBounds.center.x)
            val channelTitle = app.getString(R.string.control_ir_channel)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(channelTitle))
            composeRule.onNodeWithText(channelTitle).assertIsDisplayed()
            capture("settings_transmitter_rtl")
        } finally {
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            repository.close()
        }
    }

    @Test
    fun pureBlackRowHidesInLightModeAndAppearsInSystemOrDarkMode() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope)
        val prefs = ThemePreferences(app)
        prefs.setColorMode(org.qinyan.rimoat.data.AppColorMode.LIGHT)
        val vm = PageViewModelFixture(repository, manager, prefs, BackupFileStore(app))
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(vm.settings, {}, backupViewModel = vm.backup)
                }
            }
            composeRule.waitForIdle()
            val pureBlack = app.getString(R.string.settings_switch_pure_black)
            composeRule.onNodeWithText(pureBlack).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.settings_usb_permission_mode)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.settings_group_controls)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.settings_group_rotation)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.settings_auto_rotate_screen)).assertDoesNotExist()
            capture("settings_pure_black_hidden_light")

            composeRule.runOnIdle { prefs.setColorMode(org.qinyan.rimoat.data.AppColorMode.DARK) }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(pureBlack).assertIsDisplayed()

            composeRule.runOnIdle { prefs.setColorMode(org.qinyan.rimoat.data.AppColorMode.SYSTEM) }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(pureBlack).assertIsDisplayed()
        } finally {
            prefs.setColorMode(org.qinyan.rimoat.data.AppColorMode.SYSTEM)
            manager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            repository.close()
        }
    }
}
