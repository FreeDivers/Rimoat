package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Input
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.transmitterManager
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.widgets
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.components.resolveButtonIcon
import org.robolectric.RobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w640dp-h360dp-land-mdpi", application = IrRemoteApplication::class,
    shadows = [PickerMetadataShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class WidgetConfigurationLandscapeRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
    fun reselectingCurrentRemotePreservesSingleShortcutAndExplicitSelectionSaves() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val profile = RemoteProfile("remote", "Living room television", category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("input", "Input", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("custom", "Power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))))
        val widgetId = 44
        val initial = WidgetConfiguration(WidgetKind.SINGLE, profile.id, listOf(WidgetShortcut(profile.id, "input")))
        fun capturePreview(configuration: WidgetConfiguration, filename: String, label: String) = runBlocking {
            val snapshot = app.widgets.state.value.copy(dynamicColor = false, colorMode = AppColorMode.LIGHT, localeTags = "en")
            val host = Robolectric.buildActivity(Activity::class.java).setup()
            try {
                val parent = FrameLayout(host.get())
                host.get().setContentView(parent, ViewGroup.LayoutParams(250, 160))
                val views = composeConfigurationPreview(WidgetPreviewComposer.previewContext(host.get()),
                    configuration, snapshot, DpSize(250.dp, 160.dp))
                parent.addView(views.apply(host.get(), parent))
                parent.measure(View.MeasureSpec.makeMeasureSpec(250, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY))
                parent.layout(0, 0, 250, 160)
                fun descendants(view: View): List<View> = listOf(view) +
                    if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
                val children = descendants(parent)
                assertTrue(children.filterIsInstance<TextView>().any { it.text.toString() == profile.name })
                val description = app.getString(R.string.widget_shortcut_description, profile.name, label)
                assertTrue(children.any { it.contentDescription?.toString() == description && it.isEnabled })
                screenshotDifferences.collectScreenshotDifference {
                    parent.captureRoboImage("src/test/screenshots/$filename.webp", roborazziOptions = options)
                }
                assertEquals(250, parent.width)
                assertEquals(160, parent.height)
            } finally { host.pause().stop().destroy() }
        }
        var saved = 0
        try {
            runBlocking {
                app.repository.awaitLoaded()
                app.repository.saveRemote(profile)
                app.widgets.awaitReady()
                app.widgets.save(widgetId, initial)
            }
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.widgets.state.value.commands[profile.id]?.size == 2
            }
            val storedProfile = app.repository.remotes.value.first { it.id == profile.id }
            val storedPower = storedProfile.buttons.single { it.id == "custom" }
            assertEquals(ButtonKey.POWER, storedPower.key)
            assertNull(storedPower.iconName)
            assertEquals(WidgetShortcut(profile.id, "custom"),
                WidgetCommands.default(storedProfile.copy(buttons = storedProfile.buttons.map {
                    if (it.id == "custom") it.copy(label = "Primary switch") else it
                })))
            capturePreview(initial, "widget_power_selection_before", "Input")
            composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                WidgetConfigurationScreen(app.widgets, widgetId, WidgetKind.SINGLE, onCancel = {}, onSaved = { saved++ })
            } }
            composeRule.onNodeWithText("Input").assertIsDisplayed()
            composeRule.onNodeWithText(profile.name).performClick()
            composeRule.onNode(hasText(profile.name) and hasAnyAncestor(isDialog())).performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText("Input").assertIsDisplayed()
            assertEquals(initial, app.widgets.store.configurations.value[widgetId])
            composeRule.onNodeWithContentDescription(app.getString(R.string.widget_change_button)).performScrollTo().performClick()
            composeRule.onNode(hasText("Power") and hasAnyAncestor(isDialog())).performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText("Power").assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).performClick()
            composeRule.waitUntil(10_000) { saved == 1 }
            val configuration = app.widgets.store.configurations.value.getValue(widgetId)
            assertEquals(listOf(WidgetShortcut(profile.id, "custom")), configuration.shortcuts)
            assertEquals(storedProfile, app.repository.remotes.value.first { it.id == profile.id })
            capturePreview(configuration, "widget_power_selection_after", "Power")
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-port-mdpi")
    fun portraitConfigurationKeepsCancelAndSaveInBottomRow() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val profile = RemoteProfile("portrait_widget_remote", "Living room television", category = DeviceCategory.TV,
            buttons = listOf(RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560))))
        val widgetId = 43
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(profile)
            app.widgets.awaitReady()
            app.widgets.save(widgetId, WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(WidgetShortcut(profile.id, "power"))))
        }
        try {
            composeRule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); app.widgets.state.value.commands[profile.id]?.isNotEmpty() == true }
            composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                WidgetConfigurationScreen(app.widgets, widgetId, WidgetKind.PANEL, onCancel = {}, onSaved = {})
            } }
            composeRule.waitForIdle()
            val cancel = composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).fetchSemanticsNode().boundsInRoot
            val save = composeRule.onNodeWithText(app.getString(R.string.widget_done)).fetchSemanticsNode().boundsInRoot
            assertTrue("Portrait actions stay beside each other", cancel.right < save.left)
            assertTrue("Portrait actions share the bottom row", kotlin.math.abs(cancel.center.y - save.center.y) < 1f)
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    "src/test/screenshots/widget_configuration_portrait_actions.webp",
                    roborazziOptions = options
                )
            }
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test fun shortcutsReorderInConfigurationPaneAndSaveOnce() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val profile = RemoteProfile("widget_remote", "Living room television", category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("input", "Input", rawPattern = listOf(9000, 4500, 560))))
        val widgetId = 42
        val power = WidgetShortcut(profile.id, "power")
        val input = WidgetShortcut(profile.id, "input")
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(profile)
            app.widgets.awaitReady()
            app.widgets.save(widgetId, WidgetConfiguration(WidgetKind.PANEL, shortcuts = listOf(power, input)))
        }
        var saved = 0
        var cancelled = 0
        try {
            composeRule.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); app.widgets.state.value.commands[profile.id]?.size == 2 }
            composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                WidgetConfigurationScreen(app.widgets, widgetId, WidgetKind.PANEL, onCancel = { cancelled++ }, onSaved = { saved++ })
            } }
            val powerLabel = app.widgets.state.value.commands.getValue(profile.id).first { it.id == power.buttonId }.displayLabel(profile, app)
            assertEquals("Power", powerLabel)
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            val configurationPaneMatcher = hasScrollAction() and hasAnyAncestor(hasTestTag("two_pane_secondary"))
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag("two_pane_primary").fetchSemanticsNodes().size == 1 &&
                    composeRule.onAllNodesWithTag("two_pane_secondary").fetchSemanticsNodes().size == 1 &&
                    composeRule.onAllNodes(configurationPaneMatcher).fetchSemanticsNodes().size == 1
            }
            val configurationPane = composeRule.onNode(configurationPaneMatcher)
            val cancelBounds = composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).fetchSemanticsNode().boundsInRoot
            val doneBounds = composeRule.onNodeWithText(app.getString(R.string.widget_done)).fetchSemanticsNode().boundsInRoot
            assertTrue(cancelBounds.right < doneBounds.left)
            assertEquals(cancelBounds.center.y, doneBounds.center.y, 1f)
            assertTrue(doneBounds.bottom <= 64f)
            configurationPane.performScrollToIndex(0)
            composeRule.onNodeWithText(powerLabel).assertIsDisplayed()
            val left = composeRule.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
            val right = composeRule.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
            assertTrue(left.right < right.left)
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage("src/test/screenshots/widget_configuration_landscape_before.webp", roborazziOptions = options)
            }
            composeRule.onNodeWithContentDescription(app.getString(R.string.widget_move_down, powerLabel)).performScrollTo().performClick()
            assertEquals(listOf(power, input), app.widgets.store.configurations.value[widgetId]?.shortcuts)
            configurationPane.performScrollToNode(hasText(app.getString(R.string.widget_add_shortcut)))
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).performClick()
            val dialog = hasAnyAncestor(isDialog())
            val chooserLeft = composeRule.onNode(hasTestTag("two_pane_primary") and dialog).fetchSemanticsNode().boundsInRoot
            val chooserRight = composeRule.onNode(hasTestTag("two_pane_secondary") and dialog).fetchSemanticsNode().boundsInRoot
            assertTrue(chooserLeft.right < chooserRight.left)
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onNode(isDialog()).captureRoboImage("src/test/screenshots/widget_configuration_landscape_chooser.webp", roborazziOptions = options)
            }
            composeRule.onNode(hasText("Input") and dialog).performClick()
            composeRule.onNode(hasText("Input") and dialog).assertIsOff()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onNode(isDialog()).captureRoboImage("src/test/screenshots/widget_configuration_landscape_chooser_unchecked.webp", roborazziOptions = options)
            }
            composeRule.onNode(hasText("Input") and dialog).performClick().assertIsOn()
            composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and dialog).performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            configurationPane.performScrollToNode(hasText(app.getString(R.string.widget_list)))
            val heading = composeRule.onNodeWithText(app.getString(R.string.widget_button_layout))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNode().boundsInRoot
            assertTrue(heading.bottom <= composeRule.onNodeWithText(app.getString(R.string.widget_grid)).fetchSemanticsNode().boundsInRoot.top)
            composeRule.onNodeWithText(app.getString(R.string.widget_grid)).assertIsSelected()
            composeRule.onNodeWithText(app.getString(R.string.widget_list)).assertIsNotSelected().performClick().assertIsSelected()
            composeRule.onNodeWithText(app.getString(R.string.widget_grid)).assertIsNotSelected()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).performClick()
            composeRule.waitUntil(10_000) { saved == 1 }
            assertEquals(listOf(input, power), app.widgets.store.configurations.value[widgetId]?.shortcuts)
            assertEquals(WidgetArrangement.LIST, app.widgets.store.configurations.value[widgetId]?.arrangement)
            assertEquals(0, cancelled)
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage("src/test/screenshots/widget_configuration_landscape_saved.webp", roborazziOptions = options)
            }
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test fun wideStatusShortcutChooserKeepsBoundRemoteValidAndSaves() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val tv = RemoteProfile("tv_remote", "Living room television", category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("power", "Power", iconName = "power", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("mute", "Mute", iconName = "volume_off", rawPattern = listOf(9000, 4500, 560))))
        val fan = RemoteProfile("fan_remote", "Bedroom fan", category = DeviceCategory.FAN,
            buttons = listOf(
                RemoteButton("speed", "Speed", rawPattern = listOf(9000, 4500, 560))))
        val widgetId = 45
        val initial = WidgetConfiguration(WidgetKind.STATUS, tv.id, listOf(WidgetShortcut(tv.id, "power")))
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(tv)
            app.repository.saveRemote(fan)
            app.widgets.awaitReady()
            app.widgets.save(widgetId, initial)
        }
        var saved = 0
        try {
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                app.widgets.state.value.commands[tv.id]?.size == 2 &&
                    app.widgets.state.value.commands[fan.id]?.size == 1
            }
            composeRule.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                WidgetConfigurationScreen(app.widgets, widgetId, WidgetKind.STATUS, onCancel = {}, onSaved = { saved++ })
            } }
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
            val configurationPane = composeRule.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            configurationPane.performScrollToNode(hasText(app.getString(R.string.widget_add_shortcut)))
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).performClick()
            val dialog = hasAnyAncestor(isDialog())
            // Status widgets are bound to one remote: switching to another remote inside
            // "Add shortcut" must not be allowed to mix foreign shortcuts into the draft.
            composeRule.onNode(hasText(fan.name) and dialog).assertDoesNotExist()
            composeRule.onNode(hasText("Mute") and dialog).assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onNode(isDialog()).captureRoboImage(
                    "src/test/screenshots/widget_configuration_landscape_status_chooser.webp",
                    roborazziOptions = options
                )
            }
            composeRule.onNode(hasText("Mute") and dialog).performClick()
            composeRule.onNode(hasText("Mute") and dialog).assertIsOn()
            screenshotDifferences.collectScreenshotDifference {
                composeRule.onNode(isDialog()).captureRoboImage("src/test/screenshots/widget_configuration_landscape_status_selected.webp", roborazziOptions = options)
            }
            assertEquals(initial, app.widgets.store.configurations.value[widgetId])
            composeRule.onNode(hasText(app.getString(R.string.widget_done)) and dialog).performClick()
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).performClick()
            composeRule.waitUntil(10_000) { saved == 1 }
            val stored = app.widgets.store.configurations.value.getValue(widgetId)
            assertEquals(tv.id, stored.remoteId)
            assertEquals(listOf(WidgetShortcut(tv.id, "power"), WidgetShortcut(tv.id, "mute")), stored.shortcuts)
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h640dp-port-mdpi")
    fun lightLargeTextStatusSelectionCanBeCancelledAndCommitted() = exerciseLargeTextSelection("light", false, false, false)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-night-mdpi")
    fun darkLargeTextStatusSelectionCanBeCancelledAndCommitted() = exerciseLargeTextSelection("dark", true, false, false)

    @Test
    @Config(qualifiers = "b+zh+Hant-w320dp-h640dp-port-night-mdpi")
    fun amoledLargeTextStatusSelectionCanBeCancelledAndCommitted() = exerciseLargeTextSelection("amoled", true, true, false)

    @Test
    @Config(qualifiers = "ja-rJP-w320dp-h640dp-port-mdpi")
    fun dynamicLargeTextStatusSelectionCanBeCancelledAndCommitted() = exerciseLargeTextSelection("dynamic", false, false, true)

    private fun exerciseLargeTextSelection(name: String, dark: Boolean, black: Boolean, dynamic: Boolean) {
        RuntimeEnvironment.setFontScale(2f)
        assertEquals(2f, RuntimeEnvironment.getApplication().resources.configuration.fontScale, 0f)
        withConfiguration(WidgetKind.STATUS, dark, black, dynamic) { fixture ->
            val app = RuntimeEnvironment.getApplication()
            val initial = fixture.draft
            val list = composeRule.onNode(hasScrollAction())
            capture("widget_configuration_${name}_large_before")
            list.performScrollToNode(hasText(app.getString(R.string.widget_category_remote)))
            composeRule.onNodeWithText(app.getString(R.string.widget_category_remote))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            list.performScrollToNode(hasText(fixture.profile.name))
            val remoteRow = composeRule.onNode(hasText(fixture.profile.name) and hasClickAction())
            remoteRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            assertEquals(app.getString(R.string.widget_select_remote),
                remoteRow.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            remoteRow.performClick()
            val dialog = hasAnyAncestor(isDialog())
            composeRule.onNode(hasText(fixture.profile.name) and dialog).assertIsSelected().performClick()
            assertEquals(initial, fixture.draft)
            composeRule.onNode(isDialog()).assertDoesNotExist()
            list.performScrollToNode(hasText(app.getString(R.string.widget_add_shortcut)))
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).performClick()
            composeRule.onNode(hasText("Input") and dialog).assertIsOn()
            composeRule.onNode(hasText("Input") and dialog).performClick().assertIsOff()
            composeRule.onNode(hasText("Mute") and dialog).performScrollTo().performClick().assertIsOn()
            assertEquals(initial, fixture.draft)
            capture("widget_configuration_${name}_large_selection", dialog = true)
            composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and dialog).assertIsDisplayed().performClick()
            assertEquals(initial, fixture.draft)
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).performClick()
            composeRule.onNode(hasText("Input") and dialog).assertIsOn().performClick()
            composeRule.onNode(hasText("Mute") and dialog).performScrollTo().performClick()
            composeRule.onNode(hasText(app.getString(R.string.widget_done)) and dialog).assertIsDisplayed().performClick()
            assertEquals(listOf(WidgetShortcut(fixture.profile.id, "power"), WidgetShortcut(fixture.profile.id, "mute")), fixture.draft.shortcuts)
            list.performScrollToNode(hasText("Mute"))
            capture("widget_configuration_${name}_large_after")
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.widget_saving)).assertIsNotEnabled()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertIsNotEnabled()
            composeRule.onNodeWithContentDescription(app.getString(R.string.widget_cancel_config)).assertIsNotEnabled()
            assertEquals(1, fixture.saves)
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h640dp-port-mdpi")
    fun changingRemoteRequiresConfirmationAndPreservesCustomOrderOnCancel() {
        RuntimeEnvironment.setFontScale(2f)
        assertEquals(2f, RuntimeEnvironment.getApplication().resources.configuration.fontScale, 0f)
        withConfiguration(WidgetKind.STATUS) { fixture ->
            val app = RuntimeEnvironment.getApplication()
            val initial = fixture.draft
            val dialog = hasAnyAncestor(isDialog())
            val list = composeRule.onNode(hasScrollAction())
            list.performScrollToNode(hasText(fixture.profile.name))
            composeRule.onNode(hasText(fixture.profile.name) and hasClickAction()).performClick()
            capture("widget_configuration_remote_selected", dialog = true)
            composeRule.onNode(hasText(fixture.profile.name) and dialog).assertIsSelected().performClick()
            assertEquals(initial, fixture.draft)
            composeRule.onNode(hasText(fixture.profile.name) and hasClickAction()).performClick()
            composeRule.onNode(hasText(fixture.other.name) and dialog).performClick()
            capture("widget_configuration_remote_change_confirmation", dialog = true)
            assertEquals(initial, fixture.draft)
            composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and dialog).performClick()
            composeRule.onNode(hasText(fixture.profile.name) and dialog).assertIsSelected()
            assertEquals(initial, fixture.draft)
            composeRule.onNode(hasText(fixture.other.name) and dialog).performClick()
            composeRule.onNode(hasText(app.getString(R.string.widget_done)) and dialog).performClick()
            assertEquals(fixture.other.id, fixture.draft.remoteId)
            assertTrue(fixture.draft.shortcuts.all { it.remoteId == fixture.other.id })
            fixture.draft.validate()
            capture("widget_configuration_remote_changed")
        }
    }

    @Test
    fun panelSelectionPreservesOtherRemotesAndEnforcesTwelveItemLimit() {
        withConfiguration(WidgetKind.PANEL, extraButtons = true) { fixture ->
            val app = RuntimeEnvironment.getApplication()
            val pane = composeRule.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            pane.performScrollToNode(hasText(app.getString(R.string.widget_add_shortcut)))
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).performClick()
            val dialog = hasAnyAncestor(isDialog())
            composeRule.onNode(hasText(fixture.profile.name) and dialog and hasClickAction()).assertIsSelected()
            composeRule.onNode(hasText(fixture.other.name) and dialog and hasClickAction()).assertIsNotSelected().performClick().assertIsSelected()
            composeRule.onNode(hasText("Speed") and dialog).performClick().assertIsOn()
            composeRule.onNode(hasText(fixture.profile.name) and dialog and hasClickAction()).performClick()
            val buttonList = composeRule.onNode(hasScrollAction() and dialog and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            for (index in 4..12) {
                buttonList.performScrollToNode(hasText("Key $index"))
                composeRule.onNode(hasText("Key $index") and dialog).performClick().assertIsOn()
            }
            buttonList.performScrollToNode(hasText("Key 13"))
            composeRule.onNode(hasText("Key 13") and dialog).assertIsNotEnabled()
            capture("widget_configuration_landscape_selection_limit", dialog = true)
            buttonList.performScrollToNode(hasText("Key 12"))
            composeRule.onNode(hasText("Key 12") and dialog).performClick().assertIsOff()
            buttonList.performScrollToNode(hasText("Key 13"))
            composeRule.onNode(hasText("Key 13") and dialog).assertIsEnabled().performClick().assertIsOn()
            composeRule.onNode(hasText(app.getString(R.string.widget_done)) and dialog).performClick()
            assertEquals(12, fixture.draft.shortcuts.size)
            assertTrue(WidgetShortcut(fixture.other.id, "speed") in fixture.draft.shortcuts)
            assertEquals(listOf("input", "power"), fixture.draft.shortcuts.take(2).map { it.buttonId })
            fixture.draft.validate()
            pane.performScrollToNode(hasText(app.getString(R.string.widget_add_shortcut)))
            composeRule.onNodeWithText(app.getString(R.string.widget_add_shortcut)).assertIsEnabled().performClick()
            composeRule.onNode(hasText("Input") and dialog).performClick().assertIsOff()
            composeRule.onNode(hasText(app.getString(R.string.widget_cancel)) and dialog).performClick()
            assertEquals(12, fixture.draft.shortcuts.size)
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w480dp-h320dp-land-night-mdpi")
    fun landscapeLargeTextKeepsActionsVisibleAndDisablesThemWhileSaving() {
        RuntimeEnvironment.setFontScale(2f)
        withConfiguration(WidgetKind.PANEL, dark = true, black = true) { fixture ->
            val app = RuntimeEnvironment.getApplication()
            val cancel = composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val done = composeRule.onNodeWithText(app.getString(R.string.widget_done)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(cancel.right < done.left)
            assertEquals(cancel.center.y, done.center.y, 1f)
            capture("widget_configuration_landscape_large_before")
            val pane = composeRule.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("two_pane_secondary")))
            pane.performScrollToNode(hasText(app.getString(R.string.widget_list)))
            composeRule.onNodeWithText(app.getString(R.string.widget_list)).performClick().assertIsSelected()
            composeRule.onNodeWithText(app.getString(R.string.widget_done)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.widget_saving)).assertIsDisplayed().assertIsNotEnabled()
            composeRule.onNodeWithText(app.getString(R.string.widget_list)).assertIsNotEnabled()
            composeRule.onNodeWithText(app.getString(R.string.widget_cancel)).assertIsNotEnabled()
            assertEquals(1, fixture.saves)
            capture("widget_configuration_landscape_large_saving")
        }
    }

    private class ConfigurationFixture(kind: WidgetKind, extraButtons: Boolean) {
        val profile = RemoteProfile("tv", "Living room TV", category = DeviceCategory.TV, updatedAt = 1L, buttons = listOf(
            RemoteButton("input", "Input", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("power", "Power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560)),
            RemoteButton("mute", "Mute", key = ButtonKey.MUTE, rawPattern = listOf(9000, 4500, 560))
        ) + if (extraButtons) (4..13).map { RemoteButton("key_$it", "Key $it", rawPattern = listOf(9000, 4500, 560)) } else emptyList())
        val other = RemoteProfile("fan", "Bedroom fan", category = DeviceCategory.FAN, updatedAt = 1L,
            buttons = listOf(RemoteButton("speed", "Speed", rawPattern = listOf(9000, 4500, 560))))
        var draft by mutableStateOf(WidgetConfiguration(kind, if (kind == WidgetKind.PANEL) "" else profile.id,
            listOf(WidgetShortcut(profile.id, "input"), WidgetShortcut(profile.id, "power"))))
        var saving by mutableStateOf(false)
        var saves = 0
        val snapshot = WidgetSnapshot(loaded = true, profiles = listOf(profile, other),
            commands = listOf(profile, other).associate { it.id to WidgetCommands.choices(it) })
    }

    private fun withConfiguration(kind: WidgetKind, dark: Boolean = false, black: Boolean = false,
                                  dynamic: Boolean = false, extraButtons: Boolean = false,
                                  block: (ConfigurationFixture) -> Unit) {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val fixture = ConfigurationFixture(kind, extraButtons)
        try {
            assertEquals(Icons.AutoMirrored.Rounded.Input, resolveButtonIcon(fixture.profile.buttons.first()))
            assertEquals(resolveButtonIcon(fixture.profile.buttons.first()),
                widgetCommandVector(fixture.profile, fixture.snapshot.commands.getValue(fixture.profile.id).first(), fixture.snapshot, app))
            composeRule.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                    WidgetConfigurationContent(-1, kind, fixture.snapshot, fixture.draft,
                        WidgetPreview(DpSize(152.dp, 168.dp), null, failed = true), fixture.saving, null,
                        onChange = { fixture.draft = it }, onCancel = {},
                        onSave = { fixture.saves++; fixture.saving = true }, onRetry = {}, onAddRemote = {})
                }
            }
            block(fixture)
        } finally {
            app.transmitterManager.release()
            app.learnerManager.unregisterReceiver()
            runBlocking { app.applicationScope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            (if (dialog) composeRule.onNode(isDialog()) else composeRule.onRoot())
                .captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }
}
