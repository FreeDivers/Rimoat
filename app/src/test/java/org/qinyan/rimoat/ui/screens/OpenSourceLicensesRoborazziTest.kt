package org.qinyan.rimoat.ui.screens

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.ErrorCollector
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.R
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    // This isolated page needs resources, not the application's hardware startup.
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class OpenSourceLicensesRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule
    val composeRule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
    private fun capture(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage("src/test/screenshots/licenses_$name.webp", roborazziOptions = options)
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-port-mdpi")
    fun narrowLargeLightLicenseAndEmptySearch() = exerciseNarrow("light")

    @Test @Config(qualifiers = "zh-rCN-w320dp-h640dp-port-mdpi")
    fun narrowLargeDarkLicenseAndEmptySearch() = exerciseNarrow("dark", dark = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h640dp-port-mdpi")
    fun narrowLargeAmoledLicenseAndEmptySearch() = exerciseNarrow("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "ja-w320dp-h640dp-port-mdpi")
    fun narrowLargeDynamicLicenseAndEmptySearch() = exerciseNarrow("dynamic", dynamic = true)

    private fun exerciseNarrow(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var route by mutableStateOf<String?>(null)
        var clicks = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                OpenSourceLicensesScreen(onBack = { route = null }, onLibraryClick = { route = it; clicks++ }, libraryId = route)
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        composeRule.waitUntil(10_000) { composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNode(hasSetTextAction()).performTextInput("mik3y")
        composeRule.onNodeWithText(app.getString(R.string.licenses_version_license, "3.9.0", "MIT")).assertIsDisplayed()
        capture("large_${name}_list")
        composeRule.onNodeWithText("usb-serial-for-android").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clicks)
        val coordinate = "com.github.mik3y:usb-serial-for-android:3.9.0"
        composeRule.onNodeWithText(coordinate).assertIsDisplayed()
        capture("large_${name}_detail")
        composeRule.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("no_matching_library")
        composeRule.onNodeWithText(app.getString(R.string.licenses_empty))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        capture("large_${name}_empty")
        assertEquals(null, route)
        assertEquals(1, clicks)
    }

    @Test
    fun searchFiltersLibrariesAndOpensSelectedLicense() {
        AppStrings.initialize(RuntimeEnvironment.getApplication())
        var selectedLibrary: String? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                OpenSourceLicensesScreen(
                    onBack = {},
                    onLibraryClick = { selectedLibrary = it }
                )
            }
        }
        // The real screen loads its bundled license catalog on Dispatchers.IO.
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Activity").assertIsDisplayed()
        capture("before")

        composeRule.onNode(hasSetTextAction()).performClick().performTextInput("mik3y")
        composeRule.onNodeWithText("usb-serial-for-android").assertIsDisplayed()
        composeRule.onNodeWithText("Activity").assertDoesNotExist()
        capture("after")

        composeRule.onNodeWithText("usb-serial-for-android").performClick()
        composeRule.runOnIdle {
            assertEquals("com.github.mik3y:usb-serial-for-android:3.9.0", selectedLibrary)
        }
    }
}
