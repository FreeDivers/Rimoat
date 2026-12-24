package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ClipData
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.ErrorCollector
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.i18n.AppStrings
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
    private fun capture(name: String, dialog: Boolean = false) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            val target = if (dialog) composeRule.onNode(isDialog()) else composeRule.onRoot()
            target.captureRoboImage("src/test/screenshots/licenses_$name.webp", roborazziOptions = options)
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

    @Test @Config(qualifiers = "en-w411dp-h891dp-port-mdpi")
    fun returningFromLicenseKeepsListScrolledAndTopBarCollapsed() {
        AppStrings.initialize(app)
        var libraryId by mutableStateOf<String?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                OpenSourceLicensesScreen(
                    libraryId = libraryId,
                    onBack = { libraryId = null },
                    onLibraryClick = { libraryId = it }
                )
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        val list = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        val expandedTop = list.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput { swipeUp(startY = bottom - 80f, endY = bottom - 490f, durationMillis = 500) }

        val collapsedList = list.fetchSemanticsNode()
        val collapsedTop = collapsedList.boundsInRoot.top
        val scrollPosition = collapsedList.config[SemanticsProperties.VerticalScrollAxisRange].value()
        val library = composeRule.onNodeWithText("Android Graphics Path").assertIsDisplayed()
        val libraryBounds = library.fetchSemanticsNode().boundsInRoot
        assertTrue(collapsedTop < expandedTop)
        assertTrue(scrollPosition > 1f)
        capture("scrolled_list")

        library.performTouchInput { click() }
        val coordinate = "androidx.graphics:graphics-path:1.1.0"
        composeRule.onNodeWithText(coordinate).assertIsDisplayed()
        capture("scrolled_detail")

        composeRule.onNodeWithContentDescription(app.getString(R.string.common_back)).performTouchInput { click() }
        composeRule.onNodeWithText(coordinate).assertDoesNotExist()
        val restoredList = list.fetchSemanticsNode()
        assertEquals(collapsedTop, restoredList.boundsInRoot.top, 0f)
        assertEquals(scrollPosition, restoredList.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0f)
        assertEquals(libraryBounds, library.fetchSemanticsNode().boundsInRoot)
        capture("scrolled_return")
    }

    @Test
    fun aboutScreenDisplaysProjectGpl3LicenseAndOpensDialog() {
        AppStrings.initialize(app)
        var openedLicenses = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                AboutScreen(
                    onBack = {},
                    onLicensesClick = { openedLicenses++ }
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.about_project_license)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.about_project_license_summary)).assertIsDisplayed()
        capture("about_gpl3_entry")

        composeRule.onNodeWithText(app.getString(R.string.about_project_license)).performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasText("GNU GENERAL PUBLIC LICENSE", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNode(hasText("Version 3, 29 June 2007", substring = true)).assertIsDisplayed()
        capture("about_gpl3_dialog", dialog = true)

        composeRule.onNodeWithText(app.getString(R.string.screen_close)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()

        composeRule.onNodeWithText(app.getString(R.string.about_license)).performClick()
        assertEquals(1, openedLicenses)
    }

    @Test
    fun projectGpl3EntryIsSearchableAndReadableInOpenSourceLicenses() {
        AppStrings.initialize(app)
        var libraryId by mutableStateOf<String?>(null)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                OpenSourceLicensesScreen(
                    libraryId = libraryId,
                    onBack = { libraryId = null },
                    onLibraryClick = { libraryId = it }
                )
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasSetTextAction()).performClick().performTextInput("GPL-3.0-or-later")
        composeRule.onNodeWithText("Rimoat").assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.licenses_version_license, "main", "GPL-3.0-or-later"))
            .assertIsDisplayed()

        composeRule.onNodeWithText("Rimoat").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(PROJECT_LICENSE_ID).assertIsDisplayed()
        composeRule.onNode(hasText("GNU GENERAL PUBLIC LICENSE", substring = true)).assertIsDisplayed()
        capture("project_gpl3_detail")
    }

    @Test
    fun sanitizeZeroWidthSpacesStripsBreakCharsFromCopiedCoordinates() {
        val raw = ClipEntry(ClipData.newPlainText("coord", licenseCoordinateDisplay("org.example:library:1.2.3")))
        val sanitized = sanitizeZeroWidthSpaces(raw)
        assertEquals("org.example:library:1.2.3", sanitized.clipData.getItemAt(0).text.toString())

        val htmlRaw = ClipEntry(
            ClipData.newHtmlText(
                "coord",
                "org.example:\u200Blibrary:\u200B1.2.3",
                "<span>org.example:\u200Blibrary:\u200B1.2.3</span>"
            )
        )
        val htmlSanitized = sanitizeZeroWidthSpaces(htmlRaw)
        assertEquals("org.example:library:1.2.3", htmlSanitized.clipData.getItemAt(0).text.toString())
        assertEquals("<span>org.example:library:1.2.3</span>", htmlSanitized.clipData.getItemAt(0).htmlText)

        val clean = ClipEntry(ClipData.newPlainText("coord", "org.example:library:1.2.3"))
        assertTrue(sanitizeZeroWidthSpaces(clean) === clean)
    }
}
