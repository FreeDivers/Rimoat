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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.ButtonRepairConflictException
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.StaticButtonRepairReplacement
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.widget.WidgetCommands
import org.qinyan.rimoat.widget.WidgetConfiguration
import org.qinyan.rimoat.widget.WidgetKind
import org.qinyan.rimoat.widget.WidgetShortcut
import org.qinyan.rimoat.widget.WidgetShortcutIntent
import org.qinyan.rimoat.widget.WidgetStore
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ButtonRepairFlowRoborazziTest {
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
                "src/test/screenshots/button_repair_$name.webp",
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

    private fun tvButton(
        id: String,
        label: String,
        key: ButtonKey,
        pulse: Int,
        row: Int = 0,
        col: Int = 0
    ): RemoteButton = RemoteButton(
        id = id,
        label = label,
        builtinLabel = key.name,
        key = key,
        row = row,
        col = col,
        rawPattern = listOf(9000, 4500, 560, pulse)
    )

    private fun createSeededTvProfile(): RemoteProfile {
        val buttons = listOf(
            tvButton("tv_power", "电源", ButtonKey.POWER, 560, row = 0, col = 0),
            tvButton("tv_source", "HDMI 输入", ButtonKey.SOURCE, 620, row = 2, col = 1),
            tvButton("tv_mute", "静音", ButtonKey.MUTE, 630, row = 0, col = 2),
            tvButton("tv_up", "上", ButtonKey.UP, 640),
            tvButton("tv_down", "下", ButtonKey.DOWN, 650),
            tvButton("tv_left", "左", ButtonKey.LEFT, 660),
            tvButton("tv_right", "右", ButtonKey.RIGHT, 670),
            tvButton("tv_ok", "OK", ButtonKey.OK, 680)
        )
        val base = RemoteProfile(
            id = "tv_living_room",
            name = "客厅电视",
            brand = "星河",
            brandIdx = 10,
            room = "客厅",
            isFavorite = true,
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            sourceRemoteId = "R_tv_10_1",
            panelLayout = RemotePanelLayout(
                order = listOf("key:tv_source", "key:tv_power"),
                hidden = setOf("key:tv_mute")
            ),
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

    private fun createTvRepairCatalog(
        candidateAPattern: List<Int> = listOf(9000, 4500, 560, 1690),
        candidateBPattern: List<Int> = listOf(4500, 4500, 560, 1120)
    ): IrCatalog {
        val category = IrCategory(1, "电视", "TV", "tv")
        val brand = IrBrand(10, "星河", "Starlight", "xinghe", 5)
        val m1 = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "星河", "Starlight", 1, "TV-1", 2)
        val m2 = IrRemoteModel("R_tv_10_2", 1, "电视", 10, "星河", "Starlight", 2, "TV-2", 2)
        val m3 = IrRemoteModel("R_tv_10_3", 1, "电视", 10, "星河", "Starlight", 3, "TV-3", 2)
        val m4 = IrRemoteModel("R_tv_10_4", 1, "电视", 10, "星河", "Starlight", 4, "TV-4", 2)
        val m5 = IrRemoteModel("R_tv_10_5", 1, "电视", 10, "星河", "Starlight", 5, "TV-5", 3)

        val buttonsByModel = mapOf(
            // Same signal as saved tv_source -> excluded.
            m1.remoteId to listOf(
                RemoteButton("m1_src", "信源", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 560, 620))
            ),
            // Duplicate candidate A across 2 models -> deduplicated to 1 candidate with supportingRemoteCount = 2.
            m2.remoteId to listOf(
                RemoteButton("m2_src", "信源", key = ButtonKey.SOURCE, rawPattern = candidateAPattern)
            ),
            m3.remoteId to listOf(
                RemoteButton("m3_src", "信源", key = ButtonKey.SOURCE, rawPattern = candidateAPattern)
            ),
            // Distinct candidate B -> second candidate.
            m4.remoteId to listOf(
                RemoteButton("m4_src", "信源", key = ButtonKey.SOURCE, rawPattern = candidateBPattern)
            ),
            // Ambiguous model (two SOURCE buttons + negative type) -> excluded.
            m5.remoteId to listOf(
                RemoteButton("m5_src1", "信源1", key = ButtonKey.SOURCE, rawPattern = listOf(4500, 4500, 560, 880)),
                RemoteButton("m5_src2", "信源2", key = ButtonKey.SOURCE, rawPattern = listOf(4500, 4500, 560, 890)),
                RemoteButton("m5_neg", "信源", key = null, sourceKeyType = -1, rawPattern = listOf(4500, 4500, 560, 900))
            )
        )

        return object : IrCatalog {
            override suspend fun getCategories() = listOf(category)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) =
                if (categoryId == category.id && brandIdx == 10) listOf(m1, m2, m3, m4, m5) else emptyList()
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                category = DeviceCategory.TV,
                sourceRemoteId = model.remoteId,
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
                buttons = buttonsByModel[model.remoteId].orEmpty()
            )
        }
    }

    @Test
    fun tvSourceRepairEndToEndPreservesAllMetadataConclusionsAndWidgetBindingsAfterColdRestart() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("button_repair_tv_e2e_").toFile()
        val isolated = createIsolatedContext(dir)
        val widgetFile = File(dir, "widgets.json")
        val seedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val liveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var seedRepo: RemoteRepository? = null
        var liveRepo: RemoteRepository? = null
        var coldRepo: RemoteRepository? = null
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        try {
            val seeded = createSeededTvProfile()
            val candidateAPattern = listOf(9000, 4500, 560, 1690)
            val sourceShortcut = WidgetShortcut(seeded.id, "tv_source")
            val powerShortcut = WidgetShortcut(seeded.id, "tv_power")

            runBlocking {
                seedRepo = RemoteRepository(isolated, seedScope)
                seedRepo!!.awaitLoaded()
                seedRepo!!.saveRemote(seeded)

                val seedWidgetStore = WidgetStore(widgetFile)
                seedWidgetStore.save(
                    42,
                    WidgetConfiguration(
                        kind = WidgetKind.PANEL,
                        remoteId = seeded.id,
                        shortcuts = listOf(powerShortcut, sourceShortcut)
                    )
                )

                seedScope.coroutineContext[Job]!!.cancelAndJoin()
                seedRepo!!.close()
                seedRepo = null

                liveRepo = RemoteRepository(isolated, liveScope)
                liveRepo!!.awaitLoaded()
            }

            val repo = checkNotNull(liveRepo)
            val transmitted = mutableListOf<IrSignal>()
            val executor = RemoteCommandExecutor(
                readProfile = { id -> repo.getRemote(id) },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { signals, _, _, before ->
                    before()
                    transmitted += signals
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = repo,
                commandExecutor = executor,
                irCatalog = createTvRepairCatalog(candidateAPattern = candidateAPattern)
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

            // 1. Tap invalid SOURCE key -> MatchKeyActionDialog -> tap "Fix this button".
            compose.onNodeWithContentDescription(app.getString(R.string.control_source))
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        app.getString(R.string.match_key_state_invalid)
                    )
                )
                .performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("match_key_repair_button").performScrollTo().performClick()

            // 2. ButtonRepairDialog loads deduplicated same-brand candidates (original + 2 distinct candidates).
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_option_catalog_0").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("repair_option_original").assertIsDisplayed()
            compose.onNodeWithTag("repair_option_catalog_0").assertIsDisplayed()
            compose.onNodeWithTag("repair_option_catalog_1").assertIsDisplayed()
            compose.onAllNodesWithTag("repair_option_catalog_2").fetchSemanticsNodes().let {
                assertTrue(it.isEmpty())
            }
            capture("tv_candidates_light", dialog = true)

            // 3. Send real ephemeral trial on Candidate 1 -> repository MUST NOT change before confirmation!
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking {
                val beforeConfirm = checkNotNull(repo.getRemote(seeded.id))
                val beforeSource = beforeConfirm.buttons.single { it.id == "tv_source" }
                assertEquals(listOf(9000, 4500, 560, 620), beforeSource.rawPattern)
                assertEquals(ResolvedMatchState.USER_INVALID, beforeConfirm.resolveMatchConclusion(beforeSource).state)
            }
            capture("tv_confirm_light", dialog = true)

            // 4. Confirm repair -> dialog closes and invalid cue disappears from SOURCE.
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_dialog").fetchSemanticsNodes().isEmpty()
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_source))
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            assertEquals(0, clickSounds)
            capture("tv_after_repaired")

            // 5. Cold restart BOTH RemoteRepository and WidgetStore and verify persisted signal & bindings!
            runBlocking {
                liveScope.coroutineContext[Job]!!.cancelAndJoin()
                repo.close()
                liveRepo = null

                coldRepo = RemoteRepository(isolated, coldScope)
                coldRepo!!.awaitLoaded()
                val reloaded = checkNotNull(coldRepo!!.getRemote(seeded.id))

                // Remote metadata & layout preserved.
                assertEquals(seeded.id, reloaded.id)
                assertEquals("客厅电视", reloaded.name)
                assertEquals("客厅", reloaded.room)
                assertTrue(reloaded.isFavorite)
                assertEquals(seeded.panelLayout, reloaded.panelLayout)
                assertEquals(seeded.buttons.map { it.id }, reloaded.buttons.map { it.id })

                // ONLY SOURCE signal & conclusion updated; ID, custom label, and row/col preserved!
                val repairedSource = reloaded.buttons.single { it.id == "tv_source" }
                assertEquals("HDMI 输入", repairedSource.label)
                assertEquals(2, repairedSource.row)
                assertEquals(1, repairedSource.col)
                assertEquals(ButtonKey.SOURCE, repairedSource.key)
                assertEquals(candidateAPattern, repairedSource.rawPattern)
                val sourceConclusion = reloaded.resolveMatchConclusion(repairedSource)
                assertEquals(ResolvedMatchState.USER_VERIFIED, sourceConclusion.state)
                assertEquals(MatchConclusionProvenance.USER_CONFIRMED, sourceConclusion.provenance)
                assertEquals(reloaded.signalVersionFor(repairedSource), sourceConclusion.signalVersion)

                // POWER remains USER_VERIFIED with original signal; other buttons remain untouched/UNTESTED.
                val preservedPower = reloaded.buttons.single { it.id == "tv_power" }
                assertEquals(listOf(9000, 4500, 560, 560), preservedPower.rawPattern)
                assertEquals(ResolvedMatchState.USER_VERIFIED, reloaded.resolveMatchConclusion(preservedPower).state)
                assertEquals(
                    ResolvedMatchState.UNTESTED,
                    reloaded.resolveMatchConclusion(reloaded.buttons.single { it.id == "tv_up" }).state
                )
                assertEquals(listOf("POWER", "SOURCE"), reloaded.verifiedFunctions)

                // Widget binding still points to the same (remoteId, buttonId) and sends the NEW signal!
                val coldWidgets = WidgetStore(widgetFile)
                coldWidgets.load()
                val config = checkNotNull(coldWidgets.configurations.value[42])
                assertEquals(listOf(powerShortcut, sourceShortcut), config.shortcuts)
                val choices = WidgetCommands.choices(reloaded)
                assertNotNull(WidgetCommands.resolveCommand(reloaded, choices, sourceShortcut))
                assertEquals(
                    WidgetShortcutIntent.TransmitButton("tv_source"),
                    WidgetCommands.resolveExecutionIntent(sourceShortcut, reloaded, choices)
                )

                val postRestartSent = mutableListOf<IrSignal>()
                val postRestartExecutor = RemoteCommandExecutor(
                    readProfile = { id -> coldRepo!!.getRemote(id) },
                    commitSettings = { _, _ -> },
                    encoder = null,
                    route = { TransmitterType.BUILT_IN },
                    transmit = { signals, _, _, before ->
                        before()
                        postRestartSent += signals
                        TransmissionReceipt(simulated = false)
                    }
                )
                postRestartExecutor.executeButton(seeded.id, "tv_source")
                val sentRaw = postRestartSent.single() as IrSignal.Raw
                assertEquals(candidateAPattern, sentRaw.patternMicros.toList())
            }
        } finally {
            compose.runOnIdle { store.clear() }
            runBlocking {
                seedScope.coroutineContext[Job]?.cancelAndJoin()
                liveScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
            }
            seedRepo?.close()
            liveRepo?.close()
            coldRepo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelDemoWriteFailureConcurrentEditAndDeletedRemotePreserveOriginalConfiguration() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("button_repair_guards_").toFile()
        val isolated = createIsolatedContext(dir)
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        var coldRepo: RemoteRepository? = null
        val tmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val transmitterManager = IrTransmitterManager(isolated, tmScope)
        try {
            val seeded = createSeededTvProfile()
            runBlocking {
                repo = RemoteRepository(isolated, repoScope)
                repo!!.awaitLoaded()
                repo!!.saveRemote(seeded)
            }
            val activeRepo = checkNotNull(repo)
            var transmitSimulated = true
            val executor = RemoteCommandExecutor(
                readProfile = { id -> activeRepo.getRemote(id) },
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
                repository = activeRepo,
                transmitterManager = transmitterManager,
                commandExecutor = executor,
                irCatalog = createTvRepairCatalog()
            ).also { store.put("control", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("客厅电视").fetchSemanticsNodes().isNotEmpty()
            }

            fun openRepairFromSource() {
                compose.onNodeWithContentDescription(app.getString(R.string.control_source)).performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("match_key_repair_button").performScrollTo().performClick()
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithTag("repair_option_catalog_0").fetchSemanticsNodes().isNotEmpty()
                }
            }

            // 1. Simulated channel blocks save and exposes switch-transmitter action.
            openRepairFromSource()
            transmitSimulated = true
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_notice").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.button_repair_demo_blocked)).assertIsDisplayed()
            compose.onNodeWithTag("button_repair_switch_transmitter").performScrollTo().assertIsDisplayed()
            compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().let {
                assertTrue(it.isEmpty())
            }
            capture("demo_blocked", dialog = true)

            // 2. Real trial -> Cancel leaves repository untouched.
            transmitSimulated = false
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_cancel").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_dialog").fetchSemanticsNodes().isEmpty()
            }
            runBlocking {
                val afterCancel = checkNotNull(activeRepo.getRemote(seeded.id))
                assertEquals(listOf(9000, 4500, 560, 620), afterCancel.buttons.single { it.id == "tv_source" }.rawPattern)
            }

            // 3. Storage write failure preserves original configuration cleanly.
            openRepairFromSource()
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            activeRepo.beforeWriteForTest = { throw IOException("simulated disk full") }
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_notice").fetchSemanticsNodes().isNotEmpty()
            }
            activeRepo.beforeWriteForTest = null
            runBlocking {
                val afterWriteFail = checkNotNull(activeRepo.getRemote(seeded.id))
                assertEquals(listOf(9000, 4500, 560, 620), afterWriteFail.buttons.single { it.id == "tv_source" }.rawPattern)
                assertEquals(
                    ResolvedMatchState.USER_INVALID,
                    afterWriteFail.resolveMatchConclusion(afterWriteFail.buttons.single { it.id == "tv_source" }).state
                )
            }

            // 4. Concurrent edit on SOURCE is detected before save and never overwritten.
            runBlocking {
                val current = checkNotNull(activeRepo.getRemote(seeded.id))
                val edited = current.buttons.single { it.id == "tv_source" }.copy(label = "并发修改后的信源")
                activeRepo.updateButton(seeded.id, edited)
            }
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_reload_conflict").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.button_repair_conflict_button_modified)).assertIsDisplayed()
            runBlocking {
                val afterConflict = checkNotNull(activeRepo.getRemote(seeded.id))
                val src = afterConflict.buttons.single { it.id == "tv_source" }
                assertEquals("并发修改后的信源", src.label)
                assertEquals(listOf(9000, 4500, 560, 620), src.rawPattern)
            }

            // 5. Reload, send trial, then delete target remote concurrently -> conflict shown, remote NOT resurrected!
            compose.onNodeWithTag("button_repair_reload_conflict").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_option_catalog_0").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking {
                assertTrue(activeRepo.deleteRemote(seeded.id))
            }
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(app.getString(R.string.button_repair_conflict_remote_deleted))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.button_repair_conflict_remote_deleted)).assertIsDisplayed()

            runBlocking {
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                activeRepo.close()
                repo = null

                coldRepo = RemoteRepository(isolated, coldScope)
                coldRepo!!.awaitLoaded()
                assertNull(coldRepo!!.getRemote(seeded.id))
            }
        } finally {
            compose.runOnIdle { store.clear() }
            transmitterManager.release()
            tmScope.cancel()
            runBlocking {
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
            }
            repo?.close()
            coldRepo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun physicalReceiverRelearnInRepairFlowEnforcesDemoIsolationAndTrialBeforeSave() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("button_repair_relearn_").toFile()
        val isolated = createIsolatedContext(dir)
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val hwScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        var coldRepo: RemoteRepository? = null
        val learnedSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1980, 560))
        val learner = IrLearnerManager(null, hwScope).apply {
            setForceMockMode(true)
            attachTestReceiver(learnedSignal)
            mockLearner.setSimulatedDelayMs(0L)
            mockLearner.triggerManualSignal(learnedSignal)
        }
        val transmitter = IrTransmitterManager(isolated, hwScope)
        try {
            val seeded = createSeededTvProfile()
            runBlocking {
                repo = RemoteRepository(isolated, repoScope)
                repo!!.awaitLoaded()
                repo!!.saveRemote(seeded)
            }
            val activeRepo = checkNotNull(repo)
            val executor = RemoteCommandExecutor(
                readProfile = { id -> activeRepo.getRemote(id) },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { TransmitterType.BUILT_IN },
                transmit = { _, _, _, before ->
                    before()
                    TransmissionReceipt(simulated = false)
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = activeRepo,
                transmitterManager = transmitter,
                learnerManager = learner,
                commandExecutor = executor
            ).also { store.put("control", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("客厅电视").fetchSemanticsNodes().isNotEmpty()
            }

            compose.onNodeWithContentDescription(app.getString(R.string.control_source)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("match_key_repair_button").performScrollTo().performClick()

            // Receiver is in demo mode first -> physical relearn is blocked until exiting demo receiver mode.
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_exit_demo_receiver").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_exit_demo_receiver").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                learner.learnerType.value == LearnerType.USB_TIQIAA &&
                    compose.onAllNodesWithTag("button_repair_relearn_button").fetchSemanticsNodes().isNotEmpty()
            }

            // Open physical learning dialog from repair flow; verify demo capture cannot be used for trial.
            compose.onNodeWithTag("button_repair_relearn_button").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_start_record)).fetchSemanticsNodes().isNotEmpty()
            }
            val useForTrial = app.getString(R.string.button_repair_use_captured_signal)
            learner.setForceMockMode(true)
            compose.waitUntil(5_000) { learner.learnerType.value == LearnerType.MOCK }
            compose.onNodeWithText(app.getString(R.string.screen_start_record)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(useForTrial).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(useForTrial).assertIsNotEnabled()

            // Exit demo mode and re-record with real hardware receiver -> "Use for trial" becomes enabled.
            learner.setForceMockMode(false)
            compose.waitUntil(5_000) { learner.learnerType.value == LearnerType.USB_TIQIAA }
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(app.getString(R.string.learning_demo_preview)).fetchSemanticsNodes().isEmpty()
            }
            compose.onNodeWithText(useForTrial).assertIsEnabled().performClick()

            // Back in ButtonRepairDialog: learned option is selected, still NOT written to DB!
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_option_learned").fetchSemanticsNodes().isNotEmpty()
            }
            runBlocking {
                val beforeTrial = checkNotNull(activeRepo.getRemote(seeded.id))
                assertEquals(listOf(9000, 4500, 560, 620), beforeTrial.buttons.single { it.id == "tv_source" }.rawPattern)
            }

            // Real trial -> Confirm & replace -> cold reload verifies learned hardware signal & USER_VERIFIED!
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_confirm_save").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_confirm_save").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_dialog").fetchSemanticsNodes().isEmpty()
            }

            runBlocking {
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                activeRepo.close()
                repo = null

                coldRepo = RemoteRepository(isolated, coldScope)
                coldRepo!!.awaitLoaded()
                val reloaded = checkNotNull(coldRepo!!.getRemote(seeded.id))
                val source = reloaded.buttons.single { it.id == "tv_source" }
                assertTrue(source.isLearned)
                assertEquals(CaptureSource.HARDWARE, source.captureSource)
                assertEquals(learnedSignal.patternMicros.toList(), source.rawPattern)
                assertEquals(ResolvedMatchState.USER_VERIFIED, reloaded.resolveMatchConclusion(source).state)
                assertEquals(listOf("POWER", "SOURCE"), reloaded.verifiedFunctions)
            }
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            hwScope.cancel()
            runBlocking {
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
            }
            repo?.close()
            coldRepo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun statefulAcActionStaysOnDedicatedAcFlowWithoutStaticRepairEntry() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("button_repair_ac_").toFile()
        val isolated = createIsolatedContext(dir)
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = ViewModelStore()
        var repo: RemoteRepository? = null
        try {
            val modeButton = RemoteButton(
                id = "ac_mode",
                label = "模式",
                key = ButtonKey.MODE,
                acAction = AcAction.MODE,
                rawPattern = listOf(9000, 4500, 560, 560)
            )
            val baseAc = RemoteProfile(
                id = "bedroom_ac",
                name = "卧室空调",
                category = DeviceCategory.AC,
                acProtocolId = 184,
                useStaticAcButtons = false,
                sourceRemoteId = "R_air_25_1",
                buttons = listOf(modeButton),
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
            )
            val seededAc = baseAc.copy(
                buttons = listOf(
                    modeButton.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "MODE",
                            signalVersion = baseAc.signalVersionFor(modeButton),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                )
            )
            runBlocking {
                repo = RemoteRepository(isolated, repoScope)
                repo!!.awaitLoaded()
                repo!!.saveRemote(seededAc)
                val stored = checkNotNull(repo!!.getRemote(seededAc.id))
                val storedMode = stored.buttons.single { it.id == "ac_mode" }
                var caught: ButtonRepairConflictException? = null
                try {
                    repo!!.repairStaticButtonChecked(
                        remoteId = seededAc.id,
                        buttonId = storedMode.id,
                        expectedOriginalButton = storedMode,
                        replacement = StaticButtonRepairReplacement.KeepOriginal
                    )
                } catch (e: ButtonRepairConflictException) {
                    caught = e
                }
                assertEquals(ButtonRepairConflictKind.STATEFUL_AC_UNSUPPORTED, caught?.kind)
            }

            val vm = RemoteControlViewModel(
                remoteId = seededAc.id,
                repository = repo
            ).also { store.put("ac_control", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("卧室空调").fetchSemanticsNodes().isNotEmpty()
            }

            // Open Key verification status sheet -> select AC Mode -> MatchKeyActionDialog has NO static repair button.
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.match_control_menu_status)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_row_ac_mode").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("match_row_ac_mode").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_reverify_send").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().let {
                assertTrue(it.isEmpty())
            }
        } finally {
            compose.runOnIdle { store.clear() }
            runBlocking { repoScope.coroutineContext[Job]?.cancelAndJoin() }
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun noCandidatesAndNoReceiverAtNarrowLargeFontScaleShowsExecutableNextSteps() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        assertEquals(2f, app.resources.configuration.fontScale, 0.01f)
        val seeded = createSeededTvProfile().copy(brand = "", brandIdx = null)
        val store = ViewModelStore()
        var backInvoked = false
        val vm = RemoteControlViewModel(
            remoteId = seeded.id,
            initialProfile = seeded
        ).also { store.put("control", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = { backInvoked = true })
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_source)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("match_key_repair_button").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("button_repair_dialog").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("button_repair_candidates_empty").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("button_repair_return_library").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("button_repair_cancel").assertIsDisplayed()
            capture("no_candidates_narrow_large", dialog = true)

            compose.onNodeWithTag("button_repair_return_library").performScrollTo().performClick()
            compose.waitForIdle()
            assertTrue(backInvoked)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-port-mdpi")
    fun repairDialogRendersCleanlyInDarkEnglishLocale() {
        AppStrings.initialize(app)
        val seeded = createSeededTvProfile()
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = seeded.id,
            initialProfile = seeded,
            irCatalog = createTvRepairCatalog()
        ).also { store.put("control", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.control_source)).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("match_key_repair_button").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("match_key_repair_button").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("repair_option_catalog_0").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("repair_option_catalog_0").assertIsDisplayed()
            compose.onNodeWithTag("button_repair_trial_send").performScrollTo().assertIsDisplayed()
            capture("dark_en", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }
}
