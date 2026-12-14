package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.transmitterManager
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h640dp-port-mdpi", application = IrRemoteApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class WidgetConfigurationEmptyRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun portraitEmptyStateFocusesOnAddRemoteAndTransitionsToConfiguration() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val profile = RemoteProfile(
            id = "ac_1",
            name = "客厅空调",
            category = DeviceCategory.AC,
            buttons = listOf(RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560)))
        )
        var snapshot by mutableStateOf(WidgetSnapshot(loaded = true, profiles = emptyList()))
        var draft by mutableStateOf(WidgetConfiguration(WidgetKind.STATUS))
        var addClicks = 0
        var cancelClicks = 0
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    WidgetConfigurationContent(
                        widgetId = -1,
                        kind = WidgetKind.STATUS,
                        snapshot = snapshot,
                        currentDraft = draft,
                        preview = WidgetPreview(DpSize(152.dp, 168.dp), null, failed = true),
                        saving = false,
                        error = null,
                        onChange = { draft = it },
                        onCancel = { cancelClicks++ },
                        onSave = {},
                        onRetry = {},
                        onAddRemote = { addClicks++ }
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.widget_status_name)).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(app.getString(R.string.widget_cancel_config)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_add_remote)).assertIsDisplayed().assertIsEnabled()

            composeRule.onNodeWithText(app.getString(R.string.widget_preview)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_category_remote)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_select_remote)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_shortcuts)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertDoesNotExist()

            capture("widget_configuration_empty_portrait_light")

            composeRule.onNodeWithText(app.getString(R.string.widget_add_remote)).performClick()
            assertEquals(1, addClicks)
            composeRule.onNodeWithContentDescription(app.getString(R.string.widget_cancel_config)).performClick()
            assertEquals(1, cancelClicks)

            snapshot = WidgetSnapshot(
                loaded = true,
                profiles = listOf(profile),
                commands = mapOf(profile.id to WidgetCommands.choices(profile))
            )
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_preview)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_select_remote)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertIsDisplayed()
            capture("widget_configuration_empty_to_content_light")
        } finally {
            cleanup(app)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w480dp-h320dp-land-night-mdpi")
    fun landscapeLargeTextDarkEmptyAndErrorStatesKeepPrimaryActionReachable() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        var snapshot by mutableStateOf(WidgetSnapshot(loaded = true, profiles = emptyList()))
        var addClicks = 0
        var retryClicks = 0
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    WidgetConfigurationContent(
                        widgetId = -1,
                        kind = WidgetKind.PANEL,
                        snapshot = snapshot,
                        currentDraft = WidgetConfiguration(WidgetKind.PANEL),
                        preview = WidgetPreview(DpSize(240.dp, 160.dp), null, failed = true),
                        saving = false,
                        error = null,
                        onChange = {},
                        onCancel = {},
                        onSave = {},
                        onRetry = { retryClicks++ },
                        onAddRemote = { addClicks++ }
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNode(hasTestTag("two_pane_primary")).assertDoesNotExist()
            composeRule.onNode(hasTestTag("two_pane_secondary")).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_button_layout)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_add_remote)).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, addClicks)
            capture("widget_configuration_empty_landscape_dark_large")

            snapshot = WidgetSnapshot(
                loaded = true,
                profiles = emptyList(),
                error = UiText.Resource(R.string.widget_config_read_failed)
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_config_read_failed)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_reload)).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, retryClicks)
            capture("widget_configuration_error_landscape_dark_large")
        } finally {
            cleanup(app)
        }
    }

    @Test
    fun loadingStateHidesEmptyPromptAndConfigForm() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        var snapshot by mutableStateOf(WidgetSnapshot(loaded = false, profiles = emptyList()))
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    WidgetConfigurationContent(
                        widgetId = -1,
                        kind = WidgetKind.SINGLE,
                        snapshot = snapshot,
                        currentDraft = WidgetConfiguration(WidgetKind.SINGLE),
                        preview = WidgetPreview(DpSize(152.dp, 168.dp), null, failed = true),
                        saving = false,
                        error = null,
                        onChange = {},
                        onCancel = {},
                        onSave = {},
                        onRetry = {},
                        onAddRemote = {}
                    )
                }
            }
            composeRule.mainClock.advanceTimeBy(100L)
            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_preview)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_select_remote)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertDoesNotExist()

            snapshot = WidgetSnapshot(loaded = true, profiles = emptyList())
            composeRule.mainClock.advanceTimeBy(1000L)
            composeRule.onNodeWithText(app.getString(R.string.widget_no_remotes)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_add_remote)).assertIsDisplayed()
        } finally {
            cleanup(app)
        }
    }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

    private fun cleanup(app: IrRemoteApplication) {
        app.transmitterManager.release()
        app.learnerManager.unregisterReceiver()
        runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
    }
}
