package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.content.Intent
import android.content.Context
import android.content.ContextWrapper
import android.os.ThrowingVibrator
import android.os.ThrowingVibratorManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.compose.setContent
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewModelScope
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.ui.PressHapticFeedback
import org.qinyan.rimoat.ui.rememberPressHaptic
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp-mdpi", application = IrRemoteApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class PageLifecycleRoborazziTest {
    @get:Rule val screenshotErrors = org.junit.rules.ErrorCollector()
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as IrRemoteApplication
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))

    private fun launch(destination: String, remoteId: String? = null): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(app, MainActivity::class.java).apply {
            action = "org.qinyan.rimoat.OPEN_WIDGET"
            putExtra("widget_destination", destination)
            putExtra("widget_remote_id", remoteId)
        })

    private fun awaitText(res: Int) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(app.getString(res)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        screenshotErrors.checkSucceeds {
            (if (dialog) compose.onNode(isDialog()) else compose.onRoot()).captureRoboImage(
                "src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

    @Test fun rotationConsumerDoesNotRecomposeForSearchOrTransmissionChanges() {
        val state = MutableStateFlow(AddRemoteUiState())
        var compositions = 0
        var rotation: AddRemoteRotationState? = null
        launch("list").use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val current = rememberAddRemoteRotationState(state)
                    SideEffect { compositions++; rotation = current }
                }
            }
            compose.waitForIdle()
            val before = compositions
            compose.runOnIdle { state.value = state.value.copy(brandSearchQuery = "query", isLoading = true) }
            compose.waitForIdle()
            compose.runOnIdle { state.value = state.value.copy(isSendingTest = true, customRemoteName = "Living room") }
            compose.waitForIdle()
            assertEquals(before, compositions)
            compose.runOnIdle {
                state.value = state.value.copy(
                    step = AddRemoteStep.WIZARD,
                    selectedBrand = IrBrand(12, "品牌", "Brand", "brand", 1)
                )
            }
            compose.waitUntil { rotation == AddRemoteRotationState(AddRemoteStep.WIZARD, 12) }
            assertTrue(compositions > before)
        }
    }

    @Test fun rememberedPressFeedbackSurvivesRecompositionAndEmitsOncePerTouchOrSemanticClick() {
        val vibrator = object : ThrowingVibrator(throwOnVibrate = false) {
            override fun areEffectsSupported(vararg effectIds: Int): IntArray =
                IntArray(effectIds.size) { Vibrator.VIBRATION_EFFECT_SUPPORT_YES }
            override fun vibrate(effect: VibrationEffect, attributes: VibrationAttributes) = vibrate(effect)
        }
        val manager = ThrowingVibratorManager(vibrator)
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? =
                if (name == Context.VIBRATOR_MANAGER_SERVICE) manager else super.getSystemService(name)
        }
        val enabled = mutableStateOf(true)
        val label = mutableStateOf("Power")
        var clicks = 0
        lateinit var feedback: PressHapticFeedback
        launch("list").use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalContext provides context) {
                        IrRemoteTheme(dynamicColor = false) {
                            val source = remember { MutableInteractionSource() }
                            val title = label.value
                            val current = rememberPressHaptic(source, enabled.value)
                            SideEffect { feedback = current }
                            Button(
                                onClick = { current(); clicks++ },
                                enabled = enabled.value,
                                interactionSource = source,
                                modifier = current.modifier.testTag("haptic")
                            ) { Text(title) }
                        }
                    }
                }
            }
            compose.waitForIdle()
            val original = feedback
            compose.runOnIdle { label.value = "Power button" }
            compose.waitForIdle()
            assertSame(original, feedback)
            assertSame(original.modifier, feedback.modifier)
            compose.onNodeWithTag("haptic").performTouchInput { down(center) }
            compose.runOnIdle {
                assertEquals(0, vibrator.vibrateEffectCallCount)
                assertEquals(0, clicks)
            }
            compose.onNodeWithTag("haptic").performTouchInput { up() }
            compose.runOnIdle {
                assertEquals(1, vibrator.vibrateEffectCallCount)
                assertEquals(1, clicks)
            }
            compose.onNodeWithTag("haptic").performClick()
            compose.runOnIdle {
                assertEquals(2, vibrator.vibrateEffectCallCount)
                assertEquals(2, clicks)
            }
            compose.onNodeWithTag("haptic").performTouchInput { down(center); cancel() }
            compose.runOnIdle {
                assertEquals(2, vibrator.vibrateEffectCallCount)
                assertEquals(2, clicks)
            }
            compose.onNodeWithTag("haptic").performClick()
            compose.runOnIdle {
                assertEquals(3, vibrator.vibrateEffectCallCount)
                assertEquals(3, clicks)
                enabled.value = false
            }
            compose.waitForIdle()
            compose.runOnIdle {
                assertSame(original, feedback)
                original()
                assertEquals(3, vibrator.vibrateEffectCallCount)
                enabled.value = true
            }
            compose.waitForIdle()
            compose.onNodeWithTag("haptic").performClick()
            compose.runOnIdle { assertEquals(4, vibrator.vibrateEffectCallCount) }
        }
    }

    @Test fun snackbarCachedMeasurementUpdatesWithMessageActionAndWidthAndDismissesOnce() {
        val messageState = mutableStateOf("已保存所有遥控器设置并恢复已删除的按键")
        val action = mutableStateOf("Undo")
        val width = mutableStateOf(320)
        val host = SnackbarHostState()
        var result: SnackbarResult? = null
        val visuals = object : SnackbarVisuals {
            override val message get() = messageState.value
            override val actionLabel get() = action.value
            override val withDismissAction = true
            override val duration = SnackbarDuration.Indefinite
        }
        fun assertActionOnNewLine(expected: Boolean) {
            compose.waitForIdle()
            val messageBounds = compose.onNodeWithText(messageState.value).fetchSemanticsNode().boundsInRoot
            val actionBounds = compose.onNodeWithText(action.value).fetchSemanticsNode().boundsInRoot
            assertEquals(expected, actionBounds.top >= messageBounds.bottom)
        }
        launch("list").use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    IrRemoteTheme(dynamicColor = false) {
                        Box(Modifier.width(width.value.dp)) { AppSnackbarHost(host) }
                        LaunchedEffect(host) { result = host.showSnackbar(visuals) }
                    }
                }
            }
            compose.waitUntil { host.currentSnackbarData != null }
            assertActionOnNewLine(true)
            compose.runOnIdle { messageState.value = "Saved" }
            assertActionOnNewLine(false)
            compose.runOnIdle { width.value = 240; action.value = "Restore settings" }
            assertActionOnNewLine(true)
            compose.runOnIdle { width.value = 400 }
            assertActionOnNewLine(false)
            val dismissLabel = app.getString(R.string.control_dismiss_message)
            compose.onAllNodesWithContentDescription(dismissLabel).assertCountEquals(1)
            compose.onNodeWithContentDescription(dismissLabel).performClick()
            compose.waitUntil { result != null }
            assertEquals(SnackbarResult.Dismissed, result)
            assertNull(host.currentSnackbarData)
        }
    }

    @Test fun systemBackLeavesWizardAndRemovesDraft() {
        val themePrefs = ThemePreferences(app)
        val previousSuppressRotation = themePrefs.suppressRotationPrompt.value
        themePrefs.setSuppressRotationPrompt(true)
        try {
            launch("list").use { scenario ->
                awaitText(R.string.home_action_learn_remote)
                compose.waitUntil(10_000) { app.learnerManager.isInitialCheckComplete.value }
                app.learnerManager.attachTestReceiver(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
                compose.waitUntil(10_000) {
                    app.learnerManager.learnerType.value == LearnerType.USB_TIQIAA &&
                        app.learnerManager.isAvailable.value
                }
                compose.waitForIdle()
                compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).performClick()
                awaitText(R.string.screen_category_tv)
                compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
                val drafts = app.filesDir.resolve("wizard-drafts")
                compose.waitUntil(10_000) { drafts.listFiles()?.any { it.extension == "json" } == true }
                capture("page_lifecycle_wizard_before_back")

                // First back returns from LEARNING to SETUP; second back exits the wizard and removes the draft.
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                awaitText(R.string.screen_category_tv)
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                awaitText(R.string.screen_no_saved_remotes)
                compose.waitUntil(10_000) { drafts.listFiles().orEmpty().none { it.extension == "json" } }
                capture("page_lifecycle_wizard_after_back")
            }
        } finally {
            themePrefs.setSuppressRotationPrompt(previousSuppressRotation)
        }
    }

    @Test fun emptyRemoteOffersLearningAndPanelEditor() {
        val profile = RemoteProfile(id = "empty-controls", name = "Empty remote")
        runBlocking { app.repository.awaitLoaded(); app.repository.saveRemote(profile) }
        launch("remote", profile.id).use {
            awaitText(R.string.screen_no_buttons)
            capture("remote_empty_actions_before")
            compose.onNodeWithText(app.getString(R.string.screen_start_learning)).assertIsDisplayed().performClick()
            compose.onNodeWithText(app.getString(R.string.screen_exit)).assertIsDisplayed().performClick()
            compose.onNodeWithText(app.getString(R.string.control_edit_panel)).performClick()
            awaitText(R.string.panel_edit_title)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            awaitText(R.string.screen_no_buttons)
            capture("remote_empty_actions_returned")
        }
    }

    @Test fun leavingRemoteClearsItsViewModelAndReopeningCreatesAnother() {
        val profile = RemoteProfile(id = "fixture-remote", name = "Living room TV")
        runBlocking { app.repository.awaitLoaded(); app.repository.saveRemote(profile) }
        val route = AppScreen.RemoteControl(profile.id)
        val entryKey = route.navContentKey()
        launch("remote", profile.id).use { scenario ->
            awaitText(R.string.screen_no_buttons)
            lateinit var first: RemoteControlViewModel
            scenario.onActivity { activity ->
                val provider = ViewModelStoreProvider(activity.viewModelStore, NAV_VIEW_MODEL_STORE_KEY)
                val owner = provider.getOrCreateOwner(entryKey)
                first = ViewModelProvider(owner)[RemoteControlViewModel::class.java]
            }
            scenario.onActivity { first.setLearningMode(true) }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_exit)).assertIsDisplayed()

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(profile.name).fetchSemanticsNodes().isNotEmpty() &&
                    !first.viewModelScope.isActive
            }
            assertFalse(first.viewModelScope.isActive)

            compose.onNodeWithText(profile.name).performClick()
            awaitText(R.string.screen_no_buttons)
            scenario.onActivity { activity ->
                val provider = ViewModelStoreProvider(activity.viewModelStore, NAV_VIEW_MODEL_STORE_KEY)
                val owner = provider.getOrCreateOwner(entryKey)
                val reopened = ViewModelProvider(owner)[RemoteControlViewModel::class.java]
                assertNotSame(first, reopened)
                assertFalse(reopened.isLearningMode.value)
            }
            capture("page_lifecycle_remote_reopened")
        }
    }

    @Test fun leavingHomeToSettingsClearsSearchFocus() {
        val profile = RemoteProfile(id = "fixture-remote", name = "Living room TV")
        runBlocking { app.repository.awaitLoaded(); app.repository.saveRemote(profile) }
        launch("list").use { scenario ->
            awaitText(R.string.screen_search_short)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
            awaitText(R.string.settings_title)
            compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
            capture("page_lifecycle_settings_after_search")

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitText(R.string.screen_search_short)
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        }
    }

    @Test fun widgetIntentDuringWizardPromptsAndPreservesDraftWhenCancelled() {
        val profile = RemoteProfile(id = "fixture-remote", name = "Living room TV")
        runBlocking { app.repository.awaitLoaded(); app.repository.saveRemote(profile) }
        val themePrefs = ThemePreferences(app)
        val previousSuppressRotation = themePrefs.suppressRotationPrompt.value
        themePrefs.setSuppressRotationPrompt(true)
        try {
            launch("list").use { scenario ->
                awaitText(R.string.screen_search_short)
                compose.waitUntil(10_000) { app.learnerManager.isInitialCheckComplete.value }
                app.learnerManager.attachTestReceiver(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
                compose.waitUntil(10_000) {
                    app.learnerManager.learnerType.value == LearnerType.USB_TIQIAA &&
                        app.learnerManager.isAvailable.value
                }
                compose.waitForIdle()
                compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).performClick()
                awaitText(R.string.home_action_learn_remote)
                compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).performClick()
                awaitText(R.string.screen_category_tv)
                compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
                val drafts = app.filesDir.resolve("wizard-drafts")
                compose.waitUntil(10_000) { drafts.listFiles()?.any { it.extension == "json" } == true }

                val widgetIntent = Intent(app, MainActivity::class.java).apply {
                    action = "org.qinyan.rimoat.OPEN_WIDGET"
                    putExtra("widget_destination", "remote")
                    putExtra("widget_remote_id", profile.id)
                }
                val dispatchNewIntent = MainActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java)
                    .apply { isAccessible = true }
                scenario.onActivity { dispatchNewIntent.invoke(it, widgetIntent) }
                awaitText(R.string.screen_leave_learning_title)
                capture("page_lifecycle_wizard_leave_dialog", dialog = true)

                // Cancelling preserves the draft and stays on the wizard.
                compose.onNodeWithText(app.getString(R.string.screen_continue_learning)).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(app.getString(R.string.screen_leave_learning_title)).fetchSemanticsNodes().isEmpty()
                }
                assertTrue(drafts.listFiles()?.any { it.extension == "json" } == true)
                capture("page_lifecycle_wizard_stay_after_cancel")

                // Confirming discards the draft and switches to the widget destination.
                scenario.onActivity { dispatchNewIntent.invoke(it, widgetIntent) }
                awaitText(R.string.screen_discard_and_switch)
                compose.onNodeWithText(app.getString(R.string.screen_discard_and_switch)).performClick()
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithText(profile.name).fetchSemanticsNodes().isNotEmpty() &&
                        drafts.listFiles().orEmpty().none { it.extension == "json" }
                }
                compose.onNodeWithText(profile.name).assertIsDisplayed()
                capture("page_lifecycle_wizard_switched_after_confirm")
            }
        } finally {
            themePrefs.setSuppressRotationPrompt(previousSuppressRotation)
        }
    }
}
