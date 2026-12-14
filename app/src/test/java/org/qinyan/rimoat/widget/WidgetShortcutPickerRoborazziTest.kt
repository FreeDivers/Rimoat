package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-night-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class WidgetShortcutPickerRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun selectingRemoteExpandsCenteredDialogSmoothlyWithoutChangeRemoteButton() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val profile = RemoteProfile(
            id = "stb_1",
            name = "客厅机顶盒",
            category = DeviceCategory.TV,
            buttons = (0..9).map { digit ->
                RemoteButton("digit_$digit", digit.toString(), rawPattern = listOf(9000, 4500, 560))
            }
        )
        val snapshot = WidgetSnapshot(
            loaded = true,
            profiles = listOf(profile),
            commands = mapOf(profile.id to WidgetCommands.choices(profile))
        )
        var draft by mutableStateOf(WidgetConfiguration(WidgetKind.STATUS))
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                WidgetConfigurationContent(
                    widgetId = -1,
                    kind = WidgetKind.STATUS,
                    snapshot = snapshot,
                    currentDraft = draft,
                    preview = WidgetPreview(DpSize(152.dp, 168.dp), null, failed = true),
                    saving = false,
                    error = null,
                    onChange = { draft = it },
                    onCancel = {},
                    onSave = {},
                    onRetry = {},
                    onAddRemote = {}
                )
            }
        }

        val addShortcut = app.getString(R.string.widget_add_shortcut)
        val list = composeRule.onNode(hasScrollAction())
        list.performScrollToNode(hasText(addShortcut))
        composeRule.onNodeWithText(addShortcut).performClick()

        val inDialog = hasAnyAncestor(isDialog())
        val dialog = composeRule.onNode(isDialog())
        val cancel = composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and inDialog)
        val done = composeRule.onNode(hasText(app.getString(R.string.widget_done)) and inDialog)
        val remoteRow = composeRule.onNode(hasText(profile.name) and inDialog and hasClickAction())

        remoteRow.assertIsDisplayed()
        cancel.assertIsDisplayed()
        done.assertIsDisplayed()
        capture("widget_shortcut_picker_remote_before")

        val window = ShadowDialog.getLatestDialog().window!!
        val windowHeight = window.decorView.height
        val windowWidth = window.decorView.width
        val dialogBounds = dialog.fetchSemanticsNode().boundsInRoot
        val dialogCenter = dialogBounds.center.y
        val initialCancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        val initialDoneBounds = done.fetchSemanticsNode().boundsInRoot
        val footerPositions = mutableListOf(initialCancelBounds.center.y)
        var elapsedMs = 0L

        composeRule.mainClock.autoAdvance = false
        try {
            remoteRow.performTouchInput { click() }
            for (frame in 1..60) {
                composeRule.mainClock.advanceTimeByFrame()
                elapsedMs += 16L
                val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
                assertEquals("Dialog window height must stay fixed during transition", windowHeight, window.decorView.height)
                assertEquals("Dialog window width must stay fixed during transition", windowWidth, window.decorView.width)
                val doneBounds = done.fetchSemanticsNode().boundsInRoot
                assertTrue("Cancel button stays inside dialog bounds", cancelBounds.bottom <= dialogBounds.bottom)
                assertTrue("Done button stays inside dialog bounds", doneBounds.bottom <= dialogBounds.bottom)
                assertEquals(
                    "Cancel and Done stay horizontally aligned",
                    initialDoneBounds.center.y - initialCancelBounds.center.y,
                    doneBounds.center.y - cancelBounds.center.y,
                    1f
                )
                assertTrue(
                    "Footer expands smoothly without jumping upward",
                    cancelBounds.center.y >= footerPositions.last() - 1f
                )
                footerPositions.add(cancelBounds.center.y)
                if (cancelBounds.center.y > initialCancelBounds.center.y + 40f &&
                    footerPositions.takeLast(5).distinct().size == 1
                ) {
                    break
                }
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertTrue("Transition should pass through intermediate frames", footerPositions.distinct().size > 2)
        assertTrue("Transition should settle promptly (${elapsedMs}ms)", elapsedMs <= 700L)
        val titleBounds = composeRule.onNode(hasText(profile.name) and inDialog).fetchSemanticsNode().boundsInRoot
        val settledCancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        assertEquals(
            "Settled dialog surface remains vertically centered",
            dialogCenter,
            (titleBounds.top + settledCancelBounds.bottom) / 2f,
            4f
        )

        composeRule.onNode(hasText(app.getString(R.string.widget_change_remote)) and inDialog).assertDoesNotExist()
        composeRule.onNode(hasText("0") and inDialog).assertIsDisplayed()
        composeRule.onNode(hasText("4") and inDialog).assertIsDisplayed()
        capture("widget_shortcut_picker_buttons_after")

        composeRule.onNode(hasText("0") and inDialog).performClick().assertIsOn()
        done.performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(profile.id, draft.remoteId)
        assertEquals(listOf(WidgetShortcut(profile.id, "digit_0")), draft.shortcuts)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun largeTextPanelPickerTransitionsWithoutChangeRemoteAndSavesSelection() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        AppStrings.initialize(app)
        val profile = RemoteProfile(
            id = "tv_1",
            name = "客厅电视",
            category = DeviceCategory.TV,
            buttons = (0..7).map { digit ->
                RemoteButton("btn_$digit", "按键 $digit", rawPattern = listOf(9000, 4500, 560))
            }
        )
        val snapshot = WidgetSnapshot(
            loaded = true,
            profiles = listOf(profile),
            commands = mapOf(profile.id to WidgetCommands.choices(profile))
        )
        var draft by mutableStateOf(WidgetConfiguration(WidgetKind.PANEL))
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                WidgetConfigurationContent(
                    widgetId = -1,
                    kind = WidgetKind.PANEL,
                    snapshot = snapshot,
                    currentDraft = draft,
                    preview = WidgetPreview(DpSize(152.dp, 168.dp), null, failed = true),
                    saving = false,
                    error = null,
                    onChange = { draft = it },
                    onCancel = {},
                    onSave = {},
                    onRetry = {},
                    onAddRemote = {}
                )
            }
        }

        val addShortcut = app.getString(R.string.widget_add_shortcut)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(addShortcut))
        composeRule.onNodeWithText(addShortcut).performClick()

        val inDialog = hasAnyAncestor(isDialog())
        composeRule.onNode(hasText(profile.name) and inDialog and hasClickAction()).assertIsDisplayed()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        // Clicking outside the centered surface dismisses the dialog.
        val openDialog = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val openCancel = composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and inDialog)
            .fetchSemanticsNode().boundsInRoot
        composeRule.onNode(isDialog()).performTouchInput {
            click(Offset(center.x, openCancel.bottom - openDialog.top + 48f))
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()

        composeRule.onNodeWithText(addShortcut).performClick()
        composeRule.onNode(hasText(profile.name) and inDialog and hasClickAction()).performClick()
        composeRule.onNode(hasText(app.getString(R.string.widget_change_remote)) and inDialog).assertDoesNotExist()
        composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and inDialog).assertIsDisplayed()
        composeRule.onNode(hasText(app.getString(R.string.widget_done)) and inDialog).assertIsDisplayed()
        composeRule.onNode(hasText("按键 6") and inDialog).performScrollTo().performClick().assertIsOn()
        capture("widget_shortcut_picker_large_text_after")
        composeRule.onNode(hasText(app.getString(R.string.widget_done)) and inDialog).performClick()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf(WidgetShortcut(profile.id, "btn_6")), draft.shortcuts)
    }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog())
                .captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }
}
