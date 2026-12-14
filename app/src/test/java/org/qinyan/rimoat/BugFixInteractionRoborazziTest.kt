package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.BackEventCompat
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.*
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.testing.collectScreenshotDifference
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.ui.semantics.SemanticsActions
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.learning.*
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.screens.AcRemoteLayout
import org.qinyan.rimoat.ui.screens.AcLayoutPart
import org.qinyan.rimoat.ui.screens.AddRemoteScreen
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.screens.RemoteListScreen
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ClassName
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemVibrator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class BugFixInteractionRoborazziTest {
    @Implements(className = "android.os.SystemVibrator", isInAndroidSdk = false)
    class CountingSystemVibrator : ShadowSystemVibrator() {
        val effects = mutableListOf<VibrationEffect>()

        @Implementation(minSdk = 31)
        override fun vibrate(
            uid: Int,
            opPkg: String?,
            @ClassName("android.os.VibrationEffect") effect: Any,
            reason: String?,
            @ClassName("android.os.VibrationAttributes") attributes: Any
        ) {
            effects += effect as VibrationEffect
            super.vibrate(uid, opPkg, effect, reason, attributes)
        }
    }

    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
    private val app get() = RuntimeEnvironment.getApplication()
    private fun capture(name: String, dialog: Boolean = false) {
        val root = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        screenshotDifferences.collectScreenshotDifference {
            root.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

    @Test fun extendedNecButtonRetainsAddressFormatWhenPressed() {
        AppStrings.initialize(app)
        val button = RemoteButton("power", "电源", iconName = "power", signalType = SignalType.NEC,
            necAddress = 0x00FE, necCommand = 0x45, necExtended = true, key = ButtonKey.POWER)
        val original = RemoteProfile("tv", "客厅电视", category = DeviceCategory.TV, buttons = listOf(button))
        val profile = Json.decodeFromString(RemoteProfile.serializer(), Json.encodeToString(RemoteProfile.serializer(), original))
        val transmitter = IrTransmitterManager(app).apply {
            setForceMockMode(true)
            mockTransmitter.simulateDelayMs = 0
        }
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile, transmitterManager = transmitter)
            .also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            compose.onNodeWithText(profile.name).assertIsDisplayed()
            capture("nec_extended_before")
            compose.onNodeWithContentDescription(button.label).performClick()
            compose.waitUntil(5_000) { transmitter.mockTransmitter.transmitCount.value == 1 }
            compose.runOnIdle {
                val signal = transmitter.mockTransmitter.lastSignal.value as IrSignal.Nec
                assertEquals(IrSignal.Nec(0x00FE, 0x45, extended = true), signal)
                val raw = IrProtocolEncoder.encodeNec(signal)
                for (bit in 8 until 16) assertEquals(560, raw.patternMicros[3 + bit * 2])
                assertNull(vm.operationError.value)
            }
            capture("nec_extended_after")
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
        }
    }

    @Test fun rapidNavigationAndCancelledBackLeaveFinalPageTouchable() {
        var target by mutableStateOf("客厅电视")
        var clicks = 0
        var interactive = false
        lateinit var dispatcher: OnBackPressedDispatcher
        val action = app.getString(R.string.screen_resend)
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(target, { it }, { _, _ -> false }, backTarget = "首页", onBack = { target = "首页" }) { page ->
                    if (page == target) interactive = isLifecycleResumed()
                    Column {
                        Text(page)
                        Button(onClick = { clicks++ }) { Text(action) }
                    }
                }
            }
        }
        capture("motion_recovery_before")
        compose.mainClock.autoAdvance = false
        repeat(20) { index ->
            compose.runOnUiThread { target = if (index % 2 == 0) "卧室风扇" else "客厅电视" }
            compose.mainClock.advanceTimeBy(32)
        }
        compose.runOnUiThread { target = "卧室风扇" }
        compose.mainClock.advanceTimeBy(400)
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 0f, .5f, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnUiThread {
            dispatcher.dispatchOnBackCancelled()
            target = "书房投影"
        }
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("书房投影").assertIsDisplayed()
        compose.onNodeWithText(action).performTouchInput { click() }
        compose.runOnIdle { assertTrue(interactive); assertEquals(1, clicks) }
        capture("motion_recovery_after")
    }

    @Test fun switchingButtonDuringTestTransmissionClearsFeedbackAndCancelsOldJob() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true); mockLearner.setSimulatedDelayMs(0)
        }
        val transmitter = IrTransmitterManager(app, scope).apply {
            setForceMockMode(true); mockTransmitter.simulateDelayMs = 5_000
        }
        var button by mutableStateOf(RemoteButton("power", "电源"))
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(button, learner, transmitter, {}, { _, _ -> }, autoStart = true)
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_test_transmit)).fetchSemanticsNodes().isNotEmpty()
            }
            capture("learning_button_before", true)
            compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).performClick()
            compose.waitUntil(2_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_testing_transmit)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnIdle { button = RemoteButton("mute", "静音") }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_test_transmit)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_testing_transmit)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_simulated_send)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).assertIsEnabled()
            capture("learning_button_after", true)
        } finally { learner.cancel(); learner.unregisterReceiver(); transmitter.release(); scope.cancel() }
    }

    @Test fun waveformWithNegativePulsesMatchesClampedDuration() {
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                IrWaveformPreview(listOf(9000, -4500, 560, 560, -560, 1690))
            }
        }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_received_waveform)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_duration_ms, "11.8")).assertIsDisplayed()
        capture("waveform_negative_pulses")
    }

    @Test fun wizardBackAndContinueKeepCapturedSignalVisible() {
        AppStrings.initialize(app)
        val original = CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "客厅电视",
            keyQueue = listOf(WizardKeyItem(id = "power", label = "电源", status = KeyLearnStatus.LEARNED,
                capturedSignal = IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)), pulseCount = 3, durationMs = 14.06)))
        val store = ViewModelStore()
        val vm = CustomRemoteWizardViewModel(savedStateHandle = SavedStateHandle(mapOf("wizard_state" to
            Json.encodeToString(CustomRemoteWizardUiState.serializer(), original)))).also { store.put("wizard", it) }
        try {
            compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) { CustomRemoteWizardScreen(vm, {}, {}) } }
            compose.waitForIdle()
            capture("wizard_resume_before")
            compose.runOnIdle { vm.handleBack() }
            compose.waitForIdle()
            compose.runOnIdle { assertTrue(vm.proceedToLearning()) }
            compose.waitForIdle()
            assertEquals(1, vm.uiState.value.learnedCount)
            assertEquals(original.keyQueue.single().capturedSignal, vm.uiState.value.currentKey?.capturedSignal)
            capture("wizard_resume_after")
        } finally { compose.runOnIdle { store.clear() } }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi", shadows = [CountingSystemVibrator::class])
    fun sidePresetsPerformOneHapticPerClick() {
        AppStrings.initialize(app)
        Settings.System.putInt(app.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        val vibrator = app.getSystemService(VibratorManager::class.java).defaultVibrator
        val shadow = Shadow.extract<CountingSystemVibrator>(vibrator)
        shadow.setHasVibrator(true)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel("ac", initialProfile = RemoteProfile("ac", "卧室空调",
            category = DeviceCategory.AC, acProtocolId = 670)).also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            capture("side_presets_before")
            compose.runOnIdle { assertTrue(shadow.effects.isEmpty()) }
            compose.onNodeWithContentDescription(app.getString(R.string.screen_resend)).performTouchInput { click() }
            compose.runOnIdle {
                assertEquals(1, shadow.effects.size)
                val attributes = shadow.vibrationAttributesFromLastVibration as VibrationAttributes
                assertEquals(VibrationAttributes.USAGE_TOUCH, attributes.usage)
            }
            capture("side_presets_after")
        } finally { compose.runOnIdle { store.clear() } }
    }

    @Test fun homeSearchBarClearsFocusAndHidesKeyboardWhenTappingOutside() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val tv = RemoteProfile("living_tv", "客厅电视", category = DeviceCategory.TV, room = "客厅")
        val fan = RemoteProfile("bedroom_fan", "卧室风扇", category = DeviceCategory.FAN, room = "卧室")
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(tv)
            repository.saveRemote(fan)
        }
        val transmitter = IrTransmitterManager(app, scope)
        val store = ViewModelStore()
        val vm = PageViewModelFixture(repository, transmitter, ThemePreferences(app), BackupFileStore(app))
            .also { store.put("home", it) }
        var showCount = 0
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() { showCount++ }
            override fun hide() { hideCount++ }
        }
        try {
            compose.setContent {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteListScreen(vm.home, {}, {}, backupViewModel = vm.homeBackup) }
                }
            }
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
            val searchField = compose.onNode(hasSetTextAction())
            searchField.performTouchInput { click() }
            searchField.assertIsFocused()
            searchField.performTextInput("客厅")
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
            capture("home_search_focused")

            compose.onNodeWithContentDescription(app.getString(R.string.control_clear_search)).performTouchInput { click() }
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
            searchField.assertIsFocused()

            val hidesBeforeOutsideTap = hideCount
            compose.onNodeWithTag("home_results").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.5f, height * 0.8f)) }
            compose.waitForIdle()
            searchField.assertIsNotFocused()
            assertTrue(hideCount > hidesBeforeOutsideTap)

            searchField.performTouchInput { click() }
            searchField.assertIsFocused()
            val hidesBeforeTabTap = hideCount
            compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performTouchInput { click() }
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
            searchField.assertIsNotFocused()
            assertTrue(hideCount > hidesBeforeTabTap)
            capture("home_search_unfocused")
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
            scope.cancel()
        }
    }

    @Test fun leavingRetainedMotionPageClearsSearchFocusAndHidesKeyboard() {
        var page by mutableStateOf("home")
        var query by mutableStateOf("")
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() {}
            override fun hide() { hideCount++ }
        }
        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    MotionContent(
                        targetState = page,
                        contentKey = { it },
                        isBack = { _, to -> to == "home" },
                        retain = { it == "home" }
                    ) { current ->
                        if (current == "home") {
                            androidx.compose.foundation.layout.Column {
                                RemoteSearchBar(query = query, onQueryChange = { query = it }, placeholder = "搜索遥控器")
                                Button(onClick = { page = "settings" }) { Text("设置") }
                            }
                        } else {
                            androidx.compose.foundation.layout.Column {
                                Text("设置页")
                                Button(onClick = { page = "home" }) { Text("返回") }
                            }
                        }
                    }
                }
            }
        }
        val searchField = compose.onNode(hasSetTextAction())
        searchField.performTouchInput { click() }
        searchField.assertIsFocused()
        val hidesBeforeNav = hideCount

        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithText("设置页").assertIsDisplayed()
        compose.runOnIdle { assertTrue(hideCount > hidesBeforeNav) }

        compose.onNodeWithText("返回").performClick()
        compose.waitForIdle()
        searchField.assertIsNotFocused()
    }

    @Test fun predictiveBackRollsBackWhenOnBackDoesNotNavigate() {
        var target by mutableStateOf("确认保存")
        var allowBack by mutableStateOf(false)
        var onBackCalls = 0
        var clicks = 0
        var interactive = false
        lateinit var dispatcher: OnBackPressedDispatcher
        val action = app.getString(R.string.screen_resend)
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(
                    targetState = target,
                    contentKey = { it },
                    isBack = { _, to -> to == "向导步骤" },
                    backTarget = "向导步骤",
                    onBack = {
                        onBackCalls++
                        if (allowBack) target = "向导步骤"
                    }
                ) { page ->
                    if (page == target) interactive = isLifecycleResumed()
                    Column {
                        Text(page)
                        Button(onClick = { clicks++ }) { Text("$action-$page") }
                    }
                }
            }
        }
        compose.onNodeWithText("确认保存").assertIsDisplayed()
        capture("predictive_back_rejected_before")

        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 0f, 0.6f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            dispatcher.onBackPressed()
        }
        compose.waitForIdle()

        compose.onNodeWithText("确认保存").assertIsDisplayed()
        compose.onNodeWithText("向导步骤").assertDoesNotExist()
        compose.onNodeWithText("$action-确认保存").performClick()
        compose.runOnIdle {
            assertEquals(1, onBackCalls)
            assertTrue(interactive)
            assertEquals(1, clicks)
        }
        capture("predictive_back_rejected_after")

        allowBack = true
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 0f, 0.6f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            dispatcher.onBackPressed()
        }
        compose.waitForIdle()

        compose.onNodeWithText("向导步骤").assertIsDisplayed()
        compose.onNodeWithText("$action-向导步骤").performClick()
        compose.runOnIdle {
            assertEquals(2, onBackCalls)
            assertTrue(interactive)
            assertEquals(2, clicks)
        }
    }

    @Test fun predictiveBackRollsBackWhenBackTargetBecomesNullDuringCompletion() {
        var target by mutableStateOf("学习匹配")
        var backTarget by mutableStateOf<String?>("选择品牌")
        var onBackCalls = 0
        var clicks = 0
        var interactive = false
        lateinit var dispatcher: OnBackPressedDispatcher
        val action = app.getString(R.string.screen_resend)
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(
                    targetState = target,
                    contentKey = { it },
                    isBack = { _, to -> to == "选择品牌" },
                    backTarget = backTarget,
                    onBack = {
                        onBackCalls++
                        target = "选择品牌"
                    }
                ) { page ->
                    if (page == target) interactive = isLifecycleResumed()
                    Column {
                        Text(page)
                        Button(onClick = { clicks++ }) { Text(action) }
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(100f, 0f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.mainClock.advanceTimeBy(16)
        compose.runOnUiThread {
            dispatcher.onBackPressed()
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnUiThread {
            backTarget = null
        }
        compose.mainClock.advanceTimeBy(800)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText("学习匹配").assertIsDisplayed()
        compose.onNodeWithText(action).performClick()
        compose.runOnIdle {
            assertEquals(0, onBackCalls)
            assertTrue(interactive)
            assertEquals(1, clicks)
        }
    }

    @Test fun confirmRemoteNameTruncatesOverlongInputAndSaveFailureStaysInlineWithoutSnackbar() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitter = IrTransmitterManager(app, scope)
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(1, "索尼", "Sony", "suoni", 1)
        val model = IrRemoteModel("R_tv_1", 1, "电视", 1, "索尼", "Sony", 1, "方案1", 1)
        val power = RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560))
        var failSave = false
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(model)
            override suspend fun getTestKeysForRemote(remoteId: String) = power to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                if (failSave) throw java.io.IOException("storage full")
                return RemoteProfile(model.remoteId, customName ?: "索尼 电视", category = DeviceCategory.TV, buttons = listOf(power))
            }
        }
        val store = ViewModelStore()
        val vm = AddRemoteViewModel(catalog, repository, transmitter).also { store.put("add", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(viewModel = vm, onBack = {}, onRemoteCreated = {})
                }
            }
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.categories.isNotEmpty()
            }
            compose.runOnIdle { vm.selectCategory(category) }
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.brands.isNotEmpty()
            }
            compose.runOnIdle { vm.selectBrand(brand) }
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.WIZARD
            }
            compose.runOnIdle { vm.proceedToConfirm() }
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.step == AddRemoteStep.CONFIRM
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).assertIsDisplayed()
            capture("confirm_remote_before")

            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.waitForIdle()
            val nameField = compose.onNode(hasSetTextAction())
            val overlong = "A".repeat(90) + "B".repeat(30)
            nameField.performTextReplacement(overlong)
            compose.waitForIdle()

            failSave = true
            compose.onNodeWithText(app.getString(R.string.screen_save)).performScrollTo().performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isSaving && vm.uiState.value.error != null
            }
            compose.waitForIdle()
            assertEquals(100, vm.uiState.value.customRemoteName.length)
            assertEquals("A".repeat(90) + "B".repeat(10), vm.uiState.value.customRemoteName)
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).assertIsDisplayed()
            val expectedError = app.getString(
                R.string.msg_remote_save_failed,
                app.getString(R.string.control_unknown_error)
            )
            compose.onAllNodesWithText(expectedError).assertCountEquals(1)
            capture("confirm_remote_save_error")

            // Advancing well past SnackbarDuration.Long must keep the inline error visible.
            compose.mainClock.advanceTimeBy(15_000)
            compose.waitForIdle()
            compose.onAllNodesWithText(expectedError).assertCountEquals(1)
            assertNotNull(vm.uiState.value.error)

            // Editing the name clears the stale save error.
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextReplacement("客厅电视")
            compose.waitForIdle()
            compose.onAllNodesWithText(expectedError).assertCountEquals(0)
            assertNull(vm.uiState.value.error)
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
            scope.cancel()
        }
    }

    @Test fun menuMoveToTrashExecutesDirectlyAndRestoresFromUndoSnackbar() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val tv = RemoteProfile("delete_restore_tv", "客厅电视", category = DeviceCategory.TV, room = "客厅")
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(tv)
        }
        val transmitter = IrTransmitterManager(app, scope)
        val store = ViewModelStore()
        val vm = PageViewModelFixture(repository, transmitter, ThemePreferences(app), BackupFileStore(app))
            .also { store.put("home_delete_restore", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(vm.home, {}, {}, backupViewModel = vm.homeBackup)
                }
            }
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.home.filteredRemotes.value.any { it.id == tv.id }
            }
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                repository.remotes.value.none { it.id == tv.id }
            }
            compose.onNodeWithText(app.getString(R.string.screen_delete_remote)).assertDoesNotExist()
            val trashedMessage = app.resources.getQuantityString(R.plurals.screen_trashed_remotes, 1, 1)
            val undoLabel = app.getString(R.string.screen_undo)
            compose.onNodeWithText(trashedMessage).assertIsDisplayed()
            compose.onNodeWithText(undoLabel).assertIsDisplayed()
            capture("trash_snackbar_after_menu")

            compose.onNodeWithText(undoLabel).performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                repository.remotes.value.any { it.id == tv.id }
            }
            compose.onNodeWithText(tv.name).assertIsDisplayed()
            capture("trash_snackbar_after_undo")
            assertTrue(runBlocking { repository.deletedEntries() }.isEmpty())
        } finally {
            compose.runOnIdle { store.clear() }
            transmitter.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    private fun SemanticsNodeInteraction.checkCustomActions(
        assertion: (List<androidx.compose.ui.semantics.CustomAccessibilityAction>) -> Unit
    ) {
        val actions = fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { assertion(actions) }
    }

    @Test fun remoteKeysRepeatAtTheSameCadenceAndDoNotSendOnRelease() = exerciseRemoteHold("release")

    @Test fun remoteKeysCancelHeldCommandsWhenSceneLeavesAndReturns() = exerciseRemoteHold("scene")

    @Test fun remoteKeysCancelHeldCommandsAcrossPauseAndResume() = exerciseRemoteHold("lifecycle")

    @Test fun remoteKeysCancelHeldCommandsWhenBusyOrLearningChanges() = exerciseRemoteHold("mode")

    private fun exerciseRemoteHold(cancellation: String) {
        AppStrings.initialize(app)
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        var active by mutableStateOf(true)
        var enabled by mutableStateOf(true)
        var learning by mutableStateOf(false)
        val clicks = IntArray(3)
        val repeats = IntArray(3)
        var learned = 0
        var appliedInputs = Triple(true, true, false)
        val labels = listOf("Channel", app.getString(DpadDirection.UP.labelRes), "Temperature")
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ProvideScopedLifecycle(active = active) {
                IrRemoteTheme(dynamicColor = false) {
                    Column {
                        val inputs = Triple(active, enabled, learning)
                        SideEffect { appliedInputs = inputs }
                        RemoteButtonView(labels[0], onClick = { clicks[0]++ }, onRepeat = { repeats[0]++ },
                            enabled = enabled, isLearningMode = learning, onLongClick = { learned++ })
                        DpadController(onUp = { clicks[1]++ }, onDown = {}, onLeft = {}, onRight = {}, onOk = {},
                            onRepeat = { repeats[1]++ }, availableKeys = if (enabled) DpadDirection.entries.toSet() else emptySet(),
                            isLearningMode = learning, onLearn = { learned++ })
                        RemoteIconButton(labels[2], Icons.Rounded.Add, { clicks[2]++ }, enabled = enabled,
                            onRepeat = { repeats[2]++ }, isLearningMode = learning, onLearn = { learned++ })
                    }
                }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun awaitInputs() {
            compose.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            compose.waitForIdle()
            compose.mainClock.advanceTimeUntil(timeoutMillis = 1_000) {
                appliedInputs == Triple(active, enabled, learning)
            }
            compose.waitForIdle()
        }
        labels.forEachIndexed { index, label ->
            val key = compose.onNodeWithContentDescription(label)
            key.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(400)
            compose.runOnIdle { assertEquals(0, repeats[index]) }
            compose.mainClock.advanceTimeBy(80)
            compose.runOnIdle { assertEquals(1, repeats[index]) }
            compose.mainClock.advanceTimeBy(180)
            compose.runOnIdle { assertEquals("$label repeat count after $cancellation", 2, repeats[index]) }
            when (cancellation) {
                "scene" -> {
                    compose.runOnUiThread { active = false }
                    awaitInputs()
                    key.performSemanticsAction(SemanticsActions.OnClick) { it() }
                    compose.runOnIdle { assertEquals(0, clicks[index]) }
                    compose.runOnUiThread { active = true }
                    awaitInputs()
                }
                "lifecycle" -> compose.runOnUiThread {
                    owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                    owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                }
                "mode" -> {
                    compose.runOnUiThread { enabled = false }
                    awaitInputs()
                    compose.runOnUiThread { enabled = true; learning = true }
                    awaitInputs()
                    compose.runOnUiThread { learning = false }
                    awaitInputs()
                }
            }
            if (cancellation != "release") {
                compose.mainClock.advanceTimeBy(600)
                compose.runOnIdle { assertEquals("$label repeat count after $cancellation", 2, repeats[index]) }
            }
            key.performTouchInput { up() }
            compose.mainClock.advanceTimeBy(600)
            compose.runOnIdle {
                assertEquals("$label repeat count after $cancellation", 2, repeats[index])
                assertEquals(0, clicks[index])
                assertEquals(0, learned)
            }
            key.performClick()
            compose.runOnIdle { assertEquals(1, clicks[index]) }
        }
        compose.mainClock.autoAdvance = true
    }

    @Test fun unavailableRemoteKeysShareTheDiagnosticWindowAndVisibilityGuards() {
        AppStrings.initialize(app)
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        var active by mutableStateOf(true)
        val diagnoses = IntArray(5)
        var sends = 0
        val labels = listOf("Volume", app.getString(DpadDirection.UP.labelRes),
            app.getString(R.string.control_power_on), app.getString(R.string.control_temp_down),
            app.getString(R.string.control_temp_up))
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ProvideScopedLifecycle(active = active) {
                IrRemoteTheme(dynamicColor = false) {
                    Column {
                        RemoteButtonView(labels[0], onClick = { sends++ }, enabled = false,
                            onUnavailable = { diagnoses[0]++ })
                        DpadController({}, {}, {}, {}, {}, availableKeys = emptySet(),
                            visibleKeys = setOf(DpadDirection.UP), onUnavailable = { diagnoses[1]++ })
                        AcTemperatureCard(24, false, false, false, false, false, false,
                            { sends++ }, { sends++ }, { sends++ }, onUnavailable = {
                                diagnoses[when (it) { AcAction.POWER_ON -> 2; AcAction.TEMP_DOWN -> 3; else -> 4 }]++
                            })
                    }
                }
                }
            }
        }
        labels.forEachIndexed { index, label ->
            val key = compose.onNodeWithContentDescription(label)
            key.performTouchInput { click() }
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(3_000))
            key.performTouchInput { click() }
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(3_000))
            key.performTouchInput { click() }
            compose.runOnIdle { assertEquals(0, diagnoses[index]) }
            key.performTouchInput { click() }
            compose.runOnIdle { assertEquals(1, diagnoses[index]) }
            key.checkCustomActions { assertTrue(it.single().action()) }
            compose.runOnIdle { assertEquals(2, diagnoses[index]) }
            repeat(3) { key.performClick() }
            compose.runOnIdle { assertEquals(3, diagnoses[index]) }
        }
        compose.runOnIdle { active = false }
        labels.forEach { label ->
            val key = compose.onNodeWithContentDescription(label)
            key.performSemanticsAction(SemanticsActions.OnClick) { assertFalse(it()) }
            key.checkCustomActions { assertFalse(it.single().action()) }
        }
        compose.runOnIdle { active = true; owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        labels.forEach { label ->
            val key = compose.onNodeWithContentDescription(label)
            key.performSemanticsAction(SemanticsActions.OnClick) { assertFalse(it()) }
            key.checkCustomActions { assertFalse(it.single().action()) }
        }
        compose.runOnIdle {
            assertEquals(listOf(3, 3, 3, 3, 3), diagnoses.toList())
            assertEquals(0, sends)
            owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
    }

    @Test fun temperatureHoldStopsAtBothBoundsAndAccessibleBurstsStayBounded() {
        AppStrings.initialize(app)
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        var temperature by mutableIntStateOf(28)
        var active by mutableStateOf(true)
        val temperatures = mutableListOf<Int>()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                ProvideScopedLifecycle(active = active) {
                IrRemoteTheme(dynamicColor = false) {
                    AcTemperatureCard(temperature, true, false, temperature < 30, temperature > 16,
                        true, false,
                        { temperature++; temperatures += temperature },
                        { temperature--; temperatures += temperature }, {})
                }
                }
            }
        }
        val up = compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up))
        val down = compose.onNodeWithContentDescription(app.getString(R.string.control_temp_down))
        compose.mainClock.autoAdvance = false
        up.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.runOnIdle { assertEquals(listOf(29, 30), temperatures) }
        up.assertIsNotEnabled().performTouchInput { up() }
        down.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(3_500)
        compose.runOnIdle {
            assertEquals(16, temperature)
            assertEquals((29 downTo 16).toList(), temperatures.drop(2))
        }
        down.assertIsNotEnabled().performTouchInput { up() }
        up.checkCustomActions { actions ->
            assertTrue(actions.single().action())
            assertFalse("A second burst cannot queue", actions.single().action())
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(19, temperature) }
        up.checkCustomActions { assertTrue(it.single().action()) }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnUiThread { active = false }
        compose.mainClock.advanceTimeByFrame()
        val afterLeaving = temperature
        compose.runOnUiThread { active = true }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(afterLeaving, temperature) }
        up.checkCustomActions { assertTrue(it.single().action()) }
        compose.mainClock.advanceTimeBy(32)
        val beforePause = temperature
        compose.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE) }
        up.performSemanticsAction(SemanticsActions.OnClick) { it() }
        up.checkCustomActions { assertFalse(it.single().action()) }
        compose.runOnUiThread { owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(beforePause, temperature) }
        compose.mainClock.autoAdvance = true
    }

    @Test
    @Config(shadows = [CountingSystemVibrator::class])
    fun selectionEntryHasOneTickAndMissingLearningActionHasNoHaptic() {
        AppStrings.initialize(app)
        Settings.System.putInt(app.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1)
        val shadow = Shadow.extract<CountingSystemVibrator>(app.getSystemService(VibratorManager::class.java).defaultVibrator)
        shadow.setHasVibrator(true)
        var selections = 0
        var sends = 0
        var active by mutableStateOf(true)
        compose.setContent {
            ProvideScopedLifecycle(active = active) {
                IrRemoteTheme(dynamicColor = false) {
                    Column {
                        RemoteButtonView("Mode", icon = Icons.Rounded.Add, onClick = { sends++ },
                            onSelectState = { selections++ }, showSelectionEntry = true)
                        RemoteIconButton("Temperature", Icons.Rounded.Add, { sends++ }, isLearningMode = true)
                    }
                }
            }
        }
        val missing = compose.onNodeWithContentDescription(app.getString(R.string.control_learn, "Temperature"))
        missing.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle { assertTrue(shadow.effects.isEmpty()); assertEquals(0, sends) }
        val entry = compose.onNodeWithContentDescription(app.getString(R.string.control_select_current, "Mode", "Mode"))
        entry.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, selections); assertEquals(1, shadow.effects.size) }
        compose.runOnIdle { active = false }
        compose.waitForIdle()
        entry.performClick()
        compose.runOnIdle { assertEquals(1, selections); assertEquals(1, shadow.effects.size) }
    }


    @Test fun selectionHoldRunsOnceAndLearningNeverRepeats() {
        AppStrings.initialize(app)
        var learning by mutableStateOf(false)
        var selections = 0
        var sends = 0
        var repeats = 0
        var learned = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = false) {
                Column {
                    RemoteButtonView("Mode", onClick = { sends++ }, onRepeat = { repeats++ },
                        onSelectState = { selections++ }, onLongClick = { learned++ }, isLearningMode = learning)
                    RemoteIconButton("Temperature", Icons.Rounded.Add, { sends++ },
                        onRepeat = { repeats++ }, isLearningMode = learning, onLearn = { learned++ })
                }
            }
        }
        val mode = compose.onNodeWithContentDescription("Mode")
        compose.mainClock.autoAdvance = false
        mode.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_200)
        compose.runOnIdle { assertEquals(1, selections); assertEquals(0, repeats); assertEquals(0, sends) }
        mode.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { learning = true }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        listOf("Mode", "Temperature").forEachIndexed { index, label ->
            val key = compose.onNodeWithContentDescription(app.getString(R.string.control_learn, label))
            assertFalse(key.fetchSemanticsNode().config.contains(SemanticsActions.CustomActions))
            key.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle { assertEquals(index, learned); assertEquals(0, repeats) }
            key.performTouchInput { up() }
            compose.runOnIdle { assertEquals(index + 1, learned); assertEquals(0, sends) }
        }
        compose.mainClock.autoAdvance = true
    }


    @Test fun temperatureHoldSkipsBusySendsAndContinuesUntilTheBoundary() {
        AppStrings.initialize(app)
        var settings by mutableStateOf(AcSettings(temperature = 27, powerOn = true))
        var busy by mutableStateOf(false)
        var sends = 0
        compose.setContent {
            val scope = rememberCoroutineScope()
            IrRemoteTheme(dynamicColor = false) {
                AcRemoteLayout(
                    profile = RemoteProfile("ac", "Air conditioner", category = DeviceCategory.AC, acProtocolId = 670),
                    acState = settings, isDemonstrating = false, isTransmitting = busy,
                    onTogglePower = {}, onTempDown = {}, onCycleMode = {}, onCycleWind = {},
                    onTempUp = {
                        check(!busy)
                        sends++
                        busy = true
                        scope.launch {
                            delay(240)
                            settings = settings.copy(temperature = settings.temperature + 1)
                            busy = false
                        }
                    },
                    availableActions = setOf(AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN),
                    onAction = { _, _ -> }, onSendButton = {}, part = AcLayoutPart.TEMPERATURE
                )
            }
        }
        val key = compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up))
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        key.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(480)
        compose.runOnIdle { assertEquals(1, sends); assertTrue(busy) }
        key.assertIsEnabled()
        compose.mainClock.advanceTimeBy(1_600)
        compose.runOnIdle {
            assertEquals(3, sends)
            assertEquals(30, settings.temperature)
            assertFalse(busy)
        }
        key.assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.control_reason_temperature_maximum)
        ))
        key.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.runOnIdle { assertEquals(3, sends); assertEquals(30, settings.temperature) }
        compose.mainClock.autoAdvance = true
    }

    @Test fun acControlsStayEnabledWithoutFlickerDuringContinuousTemperatureAdjustment() {
        AppStrings.initialize(app)
        var settings by mutableStateOf(AcSettings(temperature = 28, powerOn = true, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO))
        var transmitting by mutableStateOf(false)
        var tempClicks = 0
        var modeClicks = 0
        var presetClicks = 0
        val profile = RemoteProfile("ac_smooth", "客厅空调", category = DeviceCategory.AC, acProtocolId = 670)
        val actions = setOf(
            AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
            AcAction.MODE, AcAction.FAN, AcAction.SWING
        )
        compose.setContent {
            IrRemoteTheme(dynamicColor = false) {
                org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas {
                    androidx.compose.material3.Surface(
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        color = org.qinyan.rimoat.ui.theme.ExpressiveSurface.canvas
                    ) {
                        Column(
                            modifier = androidx.compose.ui.Modifier.padding(16.dp),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)
                        ) {
                            AcRemoteLayout(
                                profile = profile,
                                acState = settings,
                                isDemonstrating = false,
                                isTransmitting = transmitting,
                                onTogglePower = { settings = settings.copy(powerOn = !settings.powerOn) },
                                onTempUp = {
                                    tempClicks++
                                    transmitting = true
                                    settings = settings.apply(AcAction.TEMP_UP)
                                },
                                onTempDown = { settings = settings.apply(AcAction.TEMP_DOWN) },
                                onCycleMode = { modeClicks++ },
                                onCycleWind = {},
                                availableActions = actions,
                                onAction = { _, _ -> },
                                onSendButton = {}
                            )
                            AcPresetCard(
                                profile = profile,
                                onResend = { presetClicks++ },
                                onPreset = { presetClicks++ }
                            )
                        }
                    }
                }
            }
        }
        val increase = compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up))
        val decrease = compose.onNodeWithContentDescription(app.getString(R.string.control_temp_down))
        val power = compose.onNodeWithContentDescription(app.getString(R.string.control_power_off))
        val mode = compose.onNodeWithContentDescription(app.getString(AcAction.MODE.labelRes))
        val fan = compose.onNodeWithContentDescription(app.getString(AcAction.FAN.labelRes))
        val swing = compose.onNodeWithContentDescription(app.getString(AcAction.SWING.labelRes))
        val modeDropdown = compose.onNodeWithContentDescription(
            app.getString(R.string.control_select_current, app.getString(AcMode.COOL.labelRes), app.getString(AcAction.MODE.labelRes))
        )
        val coolPreset = compose.onNodeWithText(app.getString(R.string.screen_cool_preset))

        increase.assertIsEnabled()
        decrease.assertIsEnabled()
        power.assertIsEnabled()
        mode.assertIsEnabled()
        fan.assertIsEnabled()
        swing.assertIsEnabled()
        modeDropdown.assertIsEnabled()
        coolPreset.assertIsEnabled()
        capture("ac_temp_adjust_before")

        increase.performClick()
        compose.runOnIdle {
            assertTrue(transmitting)
            assertEquals(1, tempClicks)
            assertEquals(29, settings.temperature)
        }
        // While transmitting, every AC control and dropdown entry stays enabled without graying out.
        increase.assertIsEnabled()
        decrease.assertIsEnabled()
        power.assertIsEnabled()
        mode.assertIsEnabled()
        fan.assertIsEnabled()
        swing.assertIsEnabled()
        modeDropdown.assertIsEnabled()
        coolPreset.assertIsEnabled()
        capture("ac_temp_adjust_transmitting")

        // Manual taps during transmission remain responsive rather than being dropped.
        mode.performClick()
        coolPreset.performClick()
        increase.performClick()
        compose.runOnIdle {
            assertEquals(1, modeClicks)
            assertEquals(1, presetClicks)
            assertEquals(2, tempClicks)
            assertEquals(30, settings.temperature)
            transmitting = false
        }
        // Reaching the real 30°C boundary exposes the boundary diagnostic state and ignores send taps.
        increase.assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
            app.getString(R.string.control_reason_temperature_maximum)
        ))
        increase.performClick()
        compose.runOnIdle { assertEquals(2, tempClicks); assertEquals(30, settings.temperature) }
        decrease.assertIsEnabled()
        power.assertIsEnabled()
        mode.assertIsEnabled()
        coolPreset.assertIsEnabled()
        capture("ac_temp_adjust_boundary")
    }

}
