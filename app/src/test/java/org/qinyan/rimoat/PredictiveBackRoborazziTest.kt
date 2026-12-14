package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.content.Intent
import android.graphics.Bitmap
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import androidx.activity.BackEventCompat
import androidx.navigationevent.OnBackInvokedDefaultInput
import androidx.navigationevent.OnBackInvokedInput
import androidx.navigationevent.findViewTreeNavigationEventDispatcherOwner
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AppColorMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h891dp-port-mdpi", application = IrRemoteApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class PredictiveBackRoborazziTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as IrRemoteApplication
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test fun settingsBackTracksLeftEdgeCancelsAndReturnsHome() =
        exerciseSettingsBack("light_left", AppColorMode.LIGHT, BackEventCompat.EDGE_LEFT)

    @Test fun settingsBackTracksRightEdgeInDarkTheme() =
        exerciseSettingsBack("dark_right", AppColorMode.DARK, BackEventCompat.EDGE_RIGHT)

    @Test fun backStartedDuringSettingsEntryFollowsProgressAndReturnsHome() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        launch().use { scenario ->
            awaitHome()
            val home = frame()
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
                advanceUntil("Settings must be visibly entering before the gesture starts") {
                    settingsTransitionInFlight() && changedSamples(home, frame()) > 2_000
                }
                capture("settings_entering_before_back")
                finishInterruptedBack(scenario, "settings_entering")
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test fun backRestartedDuringCancellationFollowsProgressAndReturnsHome() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        launch().use { scenario ->
            openSettings()
            startAndProgress(scenario, .65f)
            val held = frame()
            compose.mainClock.autoAdvance = false
            try {
                scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                advanceUntil("The cancelled gesture must still be returning to Settings") {
                    settingsTransitionInFlight() && changedSamples(held, frame()) > 2_000
                }
                capture("settings_cancelling_before_back")
                finishInterruptedBack(scenario, "settings_cancelling")
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    @Test fun rightEdgeBackDuringSettingsEntryCancelsToTouchableSettings() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        launch().use { scenario ->
            openSettings()
            val stableSettings = frame()
            compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
            awaitHome()
            val home = frame()
            compose.mainClock.autoAdvance = false
            try {
                compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
                advanceUntil("Settings must be entering before the opposite-edge gesture starts") {
                    settingsTransitionInFlight() && changedSamples(home, frame()) > 2_000
                }
                startAndProgress(scenario, .25f, BackEventCompat.EDGE_RIGHT)
                val early = frame()
                progress(scenario, .6f, BackEventCompat.EDGE_RIGHT)
                capture("settings_entering_right_back_progress")
                assertFramesDiffer(early, frame())
                scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                compose.mainClock.autoAdvance = true
                compose.waitForIdle()

                compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
                capture("settings_entering_right_back_cancelled")
                assertEquals("Cancellation must fully restore the Settings page", 0, changedSamples(stableSettings, frame()))
                compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performTouchInput { click() }
                compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
                compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed()
            } finally {
                compose.mainClock.autoAdvance = true
            }
        }
    }

    private fun exerciseSettingsBack(name: String, colorMode: AppColorMode, edge: Int) {
        app.themePreferences.setColorMode(colorMode)
        launch().use { scenario ->
            openSettings()
            capture("settings_${name}_before")
            startAndProgress(scenario, .25f, edge)
            val early = frame()
            progress(scenario, .6f, edge)
            capture("settings_${name}_progress")
            assertFramesDiffer(early, frame())

            scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
            capture("settings_${name}_cancelled")

            startAndProgress(scenario, .55f, edge)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed()
            scenario.onActivity { assertFalse("Home must leave back-to-home to Android", it.onBackPressedDispatcher.hasEnabledCallbacks()) }
            capture("settings_${name}_completed")

            openSettings()
            compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        }
    }

    @Test fun nestedLicenseBackPreviewsListThenReturnsThroughAboutAndSettings() {
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        launch().use { scenario ->
            openSettings()
            compose.onNode(hasScrollAction())
                .performScrollToNode(hasText(app.getString(R.string.settings_about)))
            compose.onNodeWithText(app.getString(R.string.settings_about)).performClick()
            compose.onNodeWithText(app.getString(R.string.about_license)).performScrollTo().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Activity").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Activity").performClick()
            val coordinate = "androidx.activity:activity:1.10.1"
            compose.onNodeWithText(coordinate).assertIsDisplayed()
            capture("license_detail_before")

            startAndProgress(scenario, .25f)
            val early = frame()
            progress(scenario, .6f)
            capture("license_detail_progress")
            assertFramesDiffer(early, frame())
            scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
            compose.waitForIdle()
            compose.onNodeWithText(coordinate).assertIsDisplayed()

            startAndProgress(scenario, .55f)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithText("Activity").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            capture("license_list_completed")

            completeMovingBack(scenario)
            compose.onNodeWithText(app.getString(R.string.about_title)).assertIsDisplayed()
            completeMovingBack(scenario)
            compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
        }
    }

    @Test fun onBackAnimationCallbackTracksAboutToSettingsAndHomeInDarkTheme() {
        app.themePreferences.setColorMode(AppColorMode.DARK)
        launch().use { scenario ->
            awaitHome()
            scenario.onActivity { activity ->
                assertEquals(activity, activity.window.decorView.findViewTreeNavigationEventDispatcherOwner())
                assertFalse(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            }

            openSettings()
            compose.onNode(hasScrollAction())
                .performScrollToNode(hasText(app.getString(R.string.settings_about)))
            compose.onNodeWithText(app.getString(R.string.settings_about)).performClick()
            compose.onNodeWithText(app.getString(R.string.about_title)).assertIsDisplayed()
            val beforeAbout = frame()

            val animationCallback = resolveDefaultOnBackAnimationCallback(scenario)
            scenario.onActivity {
                animationCallback.onBackStarted(BackEvent(0f, 0f, 0f, BackEvent.EDGE_RIGHT))
                animationCallback.onBackProgressed(BackEvent(0f, 0f, 0.35f, BackEvent.EDGE_RIGHT))
            }
            compose.waitForIdle()
            assertFramesDiffer(beforeAbout, frame())
            capture("about_back_right_preview")

            scenario.onActivity { animationCallback.onBackInvoked() }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
            capture("about_back_right_settled")

            val beforeSettings = frame()
            scenario.onActivity {
                animationCallback.onBackStarted(BackEvent(0f, 0f, 0f, BackEvent.EDGE_RIGHT))
                animationCallback.onBackProgressed(BackEvent(0f, 0f, 0.4f, BackEvent.EDGE_RIGHT))
            }
            compose.waitForIdle()
            assertFramesDiffer(beforeSettings, frame())

            scenario.onActivity { animationCallback.onBackInvoked() }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
            scenario.onActivity { activity ->
                assertFalse(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            }
        }
    }

    private fun resolveDefaultOnBackAnimationCallback(scenario: ActivityScenario<MainActivity>): OnBackAnimationCallback {
        lateinit var callback: OnBackAnimationCallback
        scenario.onActivity { activity ->
            assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            val dispatcher = activity.navigationEventDispatcher
            val processorField = dispatcher.javaClass.getDeclaredField("sharedProcessor").apply { isAccessible = true }
            val processor = processorField.get(dispatcher)!!
            val inputsField = processor.javaClass.getDeclaredField("defaultInputs").apply { isAccessible = true }
            val inputs = inputsField.get(processor)!!
            var defaultInput: OnBackInvokedDefaultInput? = null
            inputs.javaClass.methods.firstOrNull { it.name == "forEach" }?.let { _ -> }
            val elementsField = inputs.javaClass.superclass.getDeclaredField("elements").apply { isAccessible = true }
            val elements = elementsField.get(inputs) as Array<*>
            for (element in elements) {
                if (element is OnBackInvokedDefaultInput) {
                    defaultInput = element
                    break
                }
            }
            val input = requireNotNull(defaultInput) { "Expected OnBackInvokedDefaultInput on NavigationEventDispatcher" }
            val registeredField = OnBackInvokedInput::class.java.getDeclaredField("backInvokedCallbackRegistered").apply {
                isAccessible = true
            }
            assertTrue(registeredField.getBoolean(input))
            val cbField = OnBackInvokedInput::class.java.getDeclaredField("onBackInvokedCallback").apply {
                isAccessible = true
            }
            callback = cbField.get(input) as OnBackAnimationCallback
        }
        return callback
    }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(app, MainActivity::class.java))

    private fun openSettings() {
        awaitHome()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.settings_title)).assertIsDisplayed()
    }

    private fun awaitHome() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(app.getString(R.string.home_action_match_remote)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun settingsTransitionInFlight(): Boolean =
        compose.onAllNodesWithText(app.getString(R.string.settings_title)).fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodesWithContentDescription(app.getString(R.string.screen_settings)).fetchSemanticsNodes().isEmpty()

    private fun advanceUntil(message: String, condition: () -> Boolean) {
        val deadline = compose.mainClock.currentTime + 2_000L
        do {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            if (condition()) return
        } while (compose.mainClock.currentTime < deadline)
        throw AssertionError(message)
    }

    private fun finishInterruptedBack(scenario: ActivityScenario<MainActivity>, name: String) {
        startAndProgress(scenario, .25f)
        val early = frame()
        progress(scenario, .6f)
        capture("${name}_back_progress")
        assertFramesDiffer(early, frame())
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed()
        scenario.onActivity { assertFalse(it.onBackPressedDispatcher.hasEnabledCallbacks()) }
        capture("${name}_back_completed")
    }

    private fun startAndProgress(scenario: ActivityScenario<MainActivity>, value: Float, edge: Int = BackEventCompat.EDGE_LEFT) {
        scenario.onActivity {
            it.onBackPressedDispatcher.dispatchOnBackStarted(event(0f, edge))
        }
        progress(scenario, value, edge)
    }

    private fun progress(scenario: ActivityScenario<MainActivity>, value: Float, edge: Int = BackEventCompat.EDGE_LEFT) {
        scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackProgressed(event(value, edge)) }
        if (!compose.mainClock.autoAdvance) compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun event(progress: Float, edge: Int) =
        BackEventCompat(if (edge == BackEventCompat.EDGE_LEFT) progress * 411f else (1f - progress) * 411f, 440f, progress, edge)

    private fun completeMovingBack(scenario: ActivityScenario<MainActivity>) {
        startAndProgress(scenario, .25f)
        val early = frame()
        progress(scenario, .6f)
        assertFramesDiffer(early, frame())
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun frame(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

    private fun assertFramesDiffer(first: Bitmap, second: Bitmap) {
        val changed = changedSamples(first, second)
        assertTrue("The visible page must continue moving with back gesture progress ($changed changed samples)", changed > 2_000)
    }

    private fun changedSamples(first: Bitmap, second: Bitmap): Int {
        assertEquals(first.width, second.width)
        assertEquals(first.height, second.height)
        var changed = 0
        // Compare two progress frames after controls are inactive, so disabling alone cannot pass.
        for (y in 0 until first.height step 2) {
            for (x in 0 until first.width step 2) {
                if (first.getPixel(x, y) != second.getPixel(x, y)) changed++
            }
        }
        return changed
    }

    private fun capture(name: String) {
        compose.onRoot().captureRoboImage("src/test/screenshots/predictive_$name.webp", roborazziOptions = options)
    }
}
