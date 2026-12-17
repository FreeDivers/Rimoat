package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ControlMatchConclusionsRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun resetFontScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            target.captureRoboImage(
                "src/test/screenshots/control_match_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun createIsolatedContext(dir: File): Context =
        object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }

    private fun tvButton(id: String, label: String, key: ButtonKey, pulse: Int): RemoteButton =
        RemoteButton(
            id = id,
            label = label,
            builtinLabel = key.name,
            key = key,
            rawPattern = listOf(9000, 4500, 560, pulse)
        )

    private fun createSeededTvProfile(): RemoteProfile {
        val buttons = listOf(
            tvButton("tv_power", "电源", ButtonKey.POWER, 560),
            tvButton("tv_source", "信源", ButtonKey.SOURCE, 620),
            tvButton("tv_mute", "静音", ButtonKey.MUTE, 630),
            tvButton("tv_up", "上", ButtonKey.UP, 640),
            tvButton("tv_down", "下", ButtonKey.DOWN, 650),
            tvButton("tv_left", "左", ButtonKey.LEFT, 660),
            tvButton("tv_right", "右", ButtonKey.RIGHT, 670),
            tvButton("tv_ok", "OK", ButtonKey.OK, 680)
        )
        val base = RemoteProfile(
            id = "saved_tv_conclusions",
            name = "客厅电视",
            brand = "星河",
            category = DeviceCategory.TV,
            sourceRemoteId = "R_tv_10_1",
            buttons = buttons,
            keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
        )
        return base.copy(
            buttons = buttons.map { btn ->
                when (btn.key) {
                    ButtonKey.POWER -> btn.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "POWER",
                            signalVersion = base.signalVersionFor(btn),
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                    ButtonKey.SOURCE -> btn.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "SOURCE",
                            signalVersion = base.signalVersionFor(btn),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                    else -> btn
                }
            },
            verifiedFunctions = listOf("POWER")
        )
    }

    @Test
    fun savedTvRemoteAfterColdRestartShowsInvalidCueDialogAndSummarySheet() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("control_match_light_").toFile()
        val isolated = createIsolatedContext(dir)
        val seedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val liveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var seedRepo: RemoteRepository? = null
        var liveRepo: RemoteRepository? = null
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        try {
            // Save remote and perform cold restart before mounting control UI.
            val seeded = createSeededTvProfile()
            runBlocking {
                seedRepo = RemoteRepository(isolated, seedScope)
                seedRepo!!.awaitLoaded()
                seedRepo!!.saveRemote(seeded)
                seedScope.coroutineContext[Job]!!.cancelAndJoin()
                seedRepo!!.close()
                seedRepo = null

                liveRepo = RemoteRepository(isolated, liveScope)
                liveRepo!!.awaitLoaded()
            }
            val repo = checkNotNull(liveRepo)
            var transmitSimulated = false
            val executor = RemoteCommandExecutor(
                readProfile = { id -> repo.getRemote(id) },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { if (transmitSimulated) TransmitterType.MOCK else TransmitterType.BUILT_IN },
                transmit = { _, _, _, before ->
                    before()
                    TransmissionReceipt(simulated = transmitSimulated)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = repo,
                commandExecutor = executor
            ).also { store.put("control", it) }

            compose.setContent {
                CompositionLocalProvider(LocalSoundEffect provides sound) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        RemoteControlScreen(viewModel = vm, onBack = {})
                    }
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("客厅电视").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            // Verify SOURCE carries invalid state while POWER and D-pad stay uncluttered.
            compose.onNodeWithContentDescription(app.getString(R.string.control_source))
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        app.getString(R.string.match_key_state_invalid)
                    )
                )
            compose.onNodeWithContentDescription(app.getString(R.string.control_power))
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            compose.onNodeWithContentDescription(app.getString(R.string.control_up))
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            capture("tv_panel_light")

            // 1. Open top-bar overflow menu -> Key verification status sheet.
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_control_menu_status)).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_conclusions_list").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_section_invalid)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.match_section_untested)).assertIsDisplayed()
            compose.onNodeWithTag("match_row_tv_source").assertIsDisplayed()
            compose.onNodeWithTag("match_row_tv_up").assertIsDisplayed()
            capture("summary_sheet_all", dialog = true)

            // 2. Filter to Untested -> confirms D-pad keys are listed while invalid/verified are filtered out.
            compose.onNodeWithTag("match_filter_untested").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("match_row_tv_up").assertIsDisplayed()
            compose.onNodeWithTag("match_row_tv_source").assertDoesNotExist()
            compose.onNodeWithTag("match_row_tv_power").assertDoesNotExist()
            capture("summary_sheet_untested", dialog = true)

            // 3. Switch to Invalid filter and select SOURCE to open the re-verify / learn dialog.
            compose.onNodeWithTag("match_filter_invalid").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("match_row_tv_source").assertIsDisplayed().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_reverify_send").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNode(hasText(app.getString(R.string.match_state_user_invalid)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
            compose.onNodeWithTag("match_key_learn_button").assertIsDisplayed()
            capture("invalid_dialog_light", dialog = true)

            // 4. Demo mode send blocks confirmation with inline notice.
            transmitSimulated = true
            compose.onNodeWithTag("match_key_reverify_send").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_reverify_notice").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_reverify_demo_blocked)).assertIsDisplayed()
            compose.onAllNodesWithTag("match_key_confirm_valid").fetchSemanticsNodes().let {
                assertTrue(it.isEmpty())
            }

            // 5. Real send reveals Responded / No response and persists USER_VERIFIED.
            transmitSimulated = false
            compose.onNodeWithTag("match_key_reverify_send").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_confirm_valid").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithTag("match_key_confirm_valid").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                val latest = repo.remotes.value.firstOrNull { it.id == seeded.id }
                val src = latest?.buttons?.firstOrNull { it.key == ButtonKey.SOURCE }
                latest != null && src != null && latest.resolveMatchConclusion(src).state == ResolvedMatchState.USER_VERIFIED
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_reverify_send").fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()
            assertEquals(0, clickSounds)
        } finally {
            compose.runOnIdle { store.clear() }
            runBlocking {
                seedScope.coroutineContext[Job]?.cancelAndJoin()
                liveScope.coroutineContext[Job]?.cancelAndJoin()
            }
            seedRepo?.close()
            liveRepo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-port-mdpi")
    fun savedTvRemoteDarkAndEnglishLocalePreservesConclusions() {
        AppStrings.initialize(app)
        val seeded = createSeededTvProfile()
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(seeded.id, initialProfile = seeded).also { store.put("control", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_source))
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        app.getString(R.string.match_key_state_invalid)
                    )
                )
            capture("tv_panel_dark_en")

            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_control_menu_status)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_conclusions_list").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_section_invalid)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.match_section_untested)).assertIsDisplayed()
            capture("summary_sheet_dark_en", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun invalidKeyDialogNarrowLargeTextKeepsActionsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val seeded = createSeededTvProfile()
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(seeded.id, initialProfile = seeded).also { store.put("control", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_control_menu_status)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_conclusions_list").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithTag("match_conclusions_list").performScrollToNode(hasTestTag("match_row_tv_source"))
            compose.onNodeWithTag("match_row_tv_source").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_reverify_send").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithTag("match_key_reverify_send").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("match_key_learn_button").assertIsDisplayed()
            capture("invalid_dialog_narrow_large", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }
}
