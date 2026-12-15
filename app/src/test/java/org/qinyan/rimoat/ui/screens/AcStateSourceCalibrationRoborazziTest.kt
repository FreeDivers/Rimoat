package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.hardware.ConsumerIrManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcFanSpeed
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettingOrigin
import org.qinyan.rimoat.data.AcSettingProvenance
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.forProtocolEncoding
import org.qinyan.rimoat.hardware.BuiltInIrTransmitter
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrTransmitterManager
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
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = Application::class,
    shadows = [FakeConsumerIrManager::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class AcStateSourceCalibrationRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )
    private lateinit var originalTimeZone: TimeZone

    @Before
    fun setUpClockZone() {
        originalTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun tearDownEnvironment() {
        RuntimeEnvironment.setFontScale(1f)
        TimeZone.setDefault(originalTimeZone)
    }

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            val target = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
            target.captureRoboImage(
                "src/test/screenshots/ac_source_$name.webp",
                roborazziOptions = options
            )
        }
    }

    private fun createIsolatedContext(dir: File): Context =
        object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }

    private fun protocol670Profile(
        id: String = "ac_p670_ui",
        settings: AcSettings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO),
        lastSentAt: Long = 0L
    ): RemoteProfile = RemoteProfile(
        id = id,
        name = "客厅空调",
        brand = "创维",
        room = "客厅",
        category = DeviceCategory.AC,
        sourceRemoteId = "R_air_58_1",
        acProtocolId = 670,
        acSettings = settings,
        lastSentAt = lastSentAt
    )

    private fun awaitUi(predicate: () -> Boolean) {
        compose.waitUntil(5_000) {
            compose.runOnIdle { predicate() }
        }
        compose.waitForIdle()
    }

    private fun stateDescriptionOf(tag: String): String =
        compose.onNodeWithTag(tag, useUnmergedTree = false)
            .fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]

    private fun assertProvenanceBadge(expectedLabel: String) {
        compose.onNodeWithTag("ac_provenance_badge")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf(expectedLabel)
                )
            )
    }

    @Test
    fun statefulAcProvenanceLocalCalibrationProtocol670ActiveSendSimulatedAndPendingSave() {
        AppStrings.initialize(app)
        val dir = Files.createTempDirectory("ac_source_flow_").toFile()
        val isolated = createIsolatedContext(dir)
        val consumerIr = checkNotNull(isolated.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(isolated, ioScope)
        val signalStore = AcSignalStore(app)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        // 2026-11-08 10:00:00 UTC
        var clockMs = 1_794_132_000_000L

        try {
            manager.mockTransmitter.simulateDelayMs = 0
            val repo = RemoteRepository(isolated, ioScope, acSignals = signalStore).also { repoRef = it }
            val seeded = protocol670Profile()
            runBlocking {
                manager.refreshHardware()
                manager.selectTransmitterType(TransmitterType.BUILT_IN)
                repo.awaitLoaded()
                repo.saveRemote(seeded)
            }
            val journal = RemoteCommandJournal(File(dir, "remote-commands.json"))
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = signalStore,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope,
                nowMillis = { clockMs }
            )
            val vm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = repo,
                transmitterManager = manager,
                initialProfile = runBlocking { repo.getRemote(seeded.id) },
                acSignalEncoder = signalStore,
                commandExecutor = executor,
                timerNowMillis = { clockMs }
            ).also { store.put("ac_control", it) }

            compose.setContent {
                CompositionLocalProvider(LocalSoundEffect provides sound) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        RemoteControlScreen(viewModel = vm, onBack = {})
                    }
                }
            }
            awaitUi {
                AcAction.POWER_ON in vm.protocolDeclaredAcActions.value &&
                    AcAction.TEMP_UP in vm.availableAcActions.value &&
                    compose.onAllNodesWithTag("ac_provenance_strip").fetchSemanticsNodes().isNotEmpty()
            }

            // 1. Initial default state
            assertProvenanceBadge(app.getString(R.string.ac_source_badge_default))
            compose.onNodeWithText(app.getString(R.string.ac_source_detail_default)).assertIsDisplayed()
            val defaultStateDesc = stateDescriptionOf("ac_provenance_strip")
            assertTrue(defaultStateDesc.contains(app.getString(R.string.ac_source_badge_default)))
            assertTrue(defaultStateDesc.contains(app.getString(R.string.ac_source_detail_default)))
            capture("01_default")

            // 2. Real send via Temp Up -> Last real sent with deterministic timestamp
            clockMs += 5 * 60_000L // 10:05 UTC
            val realSentAt = clockMs
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).performClick()
            awaitUi {
                !vm.isTransmitting.value &&
                    vm.resolvedAcState.value.provenance == AcSettingProvenance.REAL_SENT &&
                    vm.acState.value.temperature == 27
            }
            assertEquals(1, irHardware.transmitCount)
            assertProvenanceBadge(app.getString(R.string.ac_source_badge_real_sent))
            val realStateDesc = stateDescriptionOf("ac_provenance_strip")
            assertTrue(realStateDesc.contains(app.getString(R.string.ac_source_badge_real_sent)))
            assertTrue(realStateDesc.contains("10:05"))
            capture("02_real_sent")

            // 3. Open calibration sheet and edit draft temperature (27 -> 22°C) without emitting IR
            clockMs += 10 * 60_000L // 10:15 UTC
            compose.onNodeWithTag("ac_provenance_strip").performClick()
            awaitUi {
                compose.onAllNodesWithTag("ac_sync_calibrate_local").fetchSemanticsNodes().isNotEmpty()
            }
            repeat(5) {
                compose.onNodeWithTag("ac_sync_temp_down").performScrollTo().performClick()
            }
            compose.waitForIdle()
            assertEquals(1, irHardware.transmitCount)
            compose.onNodeWithTag("ac_sync_draft_diff").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("ac_sync_last_real_send").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("ac_sync_calibrate_local").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_send_target").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_explicit_power_on").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_explicit_power_off").performScrollTo().assertIsDisplayed().assertIsEnabled()
            assertEquals(
                app.getString(R.string.ac_source_action_calibrate_local_state),
                stateDescriptionOf("ac_sync_calibrate_local")
            )
            assertEquals(
                app.getString(R.string.ac_source_action_send_target_state),
                stateDescriptionOf("ac_sync_send_target")
            )
            compose.onNodeWithTag("ac_sync_provenance_card").performScrollTo()
            capture("03_sheet_draft_diff", dialog = true)

            // 4. Local calibration saves 22°C locally with 0 IR emissions and preserves prior real-send time
            compose.onNodeWithTag("ac_sync_calibrate_local").performScrollTo().performClick()
            awaitUi {
                compose.onAllNodesWithTag("ac_sync_calibrate_local").fetchSemanticsNodes().isEmpty() &&
                    vm.resolvedAcState.value.provenance == AcSettingProvenance.LOCALLY_CALIBRATED &&
                    vm.acState.value.temperature == 22
            }
            assertEquals(1, irHardware.transmitCount)
            val persistedAfterCal = runBlocking { repo.getRemote(seeded.id)!! }
            assertEquals(22, persistedAfterCal.acSettings.temperature)
            assertEquals(AcSettingOrigin.LOCAL_CALIBRATION, persistedAfterCal.acSettings.settingOrigin)
            assertEquals(realSentAt, persistedAfterCal.lastSentAt)
            assertProvenanceBadge(app.getString(R.string.ac_source_badge_calibrated))
            val calibratedStateDesc = stateDescriptionOf("ac_provenance_strip")
            assertTrue(calibratedStateDesc.contains(app.getString(R.string.ac_source_badge_calibrated)))
            assertTrue(calibratedStateDesc.contains("10:15"))
            assertTrue(calibratedStateDesc.contains("27°C"))
            capture("04_locally_calibrated")

            // 5. Reopen sheet and actively send 23°C COOL HIGH -> 1 command, Protocol 670 dual-frame wake+restore order
            clockMs += 5 * 60_000L // 10:20 UTC
            compose.onNodeWithTag("ac_provenance_strip").performClick()
            awaitUi {
                compose.onAllNodesWithTag("ac_sync_send_target").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("ac_sync_temp_up").performScrollTo().performClick()
            compose.onNodeWithTag("ac_sync_fan_HIGH").performScrollTo().performClick()
            compose.waitForIdle()

            val expectedFrames = runBlocking {
                signalStore.encode(
                    670,
                    vm.acState.value.copy(
                        powerOn = true,
                        temperature = 23,
                        mode = AcMode.COOL,
                        fanSpeed = AcFanSpeed.HIGH
                    ).forProtocolEncoding(AcAction.POWER_ON),
                    AcAction.POWER_ON
                )
            }
            assertEquals(2, expectedFrames.size)
            val countBeforeSend = irHardware.transmitCount
            compose.onNodeWithTag("ac_sync_send_target").performScrollTo().performClick()
            awaitUi {
                compose.onAllNodesWithTag("ac_sync_send_target").fetchSemanticsNodes().isEmpty() &&
                    !vm.isTransmitting.value &&
                    vm.resolvedAcState.value.provenance == AcSettingProvenance.REAL_SENT &&
                    vm.acState.value.temperature == 23
            }
            assertEquals(countBeforeSend + 2, irHardware.transmitCount)
            assertArrayEquals(
                BuiltInIrTransmitter.sanitizeAndValidate(expectedFrames[0].frequencyHz, expectedFrames[0].patternMicros).getOrThrow().second,
                irHardware.transmittedPatterns[countBeforeSend]
            )
            assertArrayEquals(
                BuiltInIrTransmitter.sanitizeAndValidate(expectedFrames[1].frequencyHz, expectedFrames[1].patternMicros).getOrThrow().second,
                irHardware.transmittedPatterns[countBeforeSend + 1]
            )

            // 6. Switch to simulated mode and step temperature -> clearly marked Simulated with 0 physical IR
            clockMs += 5 * 60_000L // 10:25 UTC
            manager.setForceMockMode(true)
            awaitUi { vm.isDemonstrating.value }
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).performClick()
            awaitUi {
                !vm.isTransmitting.value &&
                    vm.acState.value.temperature == 24 &&
                    vm.resolvedAcState.value.hasSimulatedChanges
            }
            assertEquals(countBeforeSend + 2, irHardware.transmitCount)
            assertProvenanceBadge(app.getString(R.string.ac_source_badge_simulated))
            val simStateDesc = stateDescriptionOf("ac_provenance_strip")
            assertTrue(simStateDesc.contains(app.getString(R.string.ac_source_badge_simulated)))
            capture("05_simulated")

            // 7. Return to real hardware and simulate DB persistence failure -> Sent, pending save + Retry save
            manager.setForceMockMode(false)
            awaitUi { !vm.isDemonstrating.value && vm.acState.value.temperature == 23 }
            clockMs += 5 * 60_000L // 10:30 UTC
            var failDb = true
            repo.beforeWriteForTest = { if (failDb) throw IOException("Storage full") }
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).performClick()
            awaitUi {
                !vm.isTransmitting.value &&
                    vm.resolvedAcState.value.provenance == AcSettingProvenance.SENT_PENDING_SAVE &&
                    compose.onAllNodesWithTag("ac_card_retry_save").fetchSemanticsNodes().isNotEmpty()
            }
            val pendingStateDesc = stateDescriptionOf("ac_provenance_strip")
            assertTrue(pendingStateDesc.contains(app.getString(R.string.ac_source_badge_pending_save)))
            capture("06_pending_save")

            // Retry save persists with 0 extra IR emissions.
            val countBeforeRetry = irHardware.transmitCount
            failDb = false
            compose.onNodeWithTag("ac_card_retry_save").performClick()
            awaitUi {
                !vm.hasPendingAcSave.value &&
                    vm.resolvedAcState.value.provenance == AcSettingProvenance.REAL_SENT
            }
            assertEquals(countBeforeRetry, irHardware.transmitCount)
            assertEquals(0, clickSounds)
        } finally {
            compose.runOnIdle { store.clear() }
            manager.release()
            runBlocking {
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                signalStore.closeDatabaseForTest()
            }
            repoRef?.close()
            irHardware.resetTransmissions()
            dir.deleteRecursively()
        }
    }

    @Test
    fun staticLearnedAcShowsStaticKeyStatusWithoutStatefulCalibration() {
        AppStrings.initialize(app)
        val staticAc = RemoteProfile(
            id = "static_learned_ac",
            name = "卧室老空调",
            brand = "通用",
            category = DeviceCategory.AC,
            useStaticAcButtons = true,
            buttons = listOf(
                RemoteButton(
                    id = "ac_power_on",
                    label = "开机",
                    acAction = AcAction.POWER_ON,
                    rawPattern = listOf(9000, 4500, 560, 560),
                    isLearned = true
                ),
                RemoteButton(
                    id = "ac_power_off",
                    label = "关机",
                    acAction = AcAction.POWER_OFF,
                    rawPattern = listOf(9000, 4500, 560, 1690),
                    isLearned = true
                ),
                RemoteButton(
                    id = "ac_temp_down",
                    label = "降温",
                    acAction = AcAction.TEMP_DOWN,
                    rawPattern = listOf(9000, 4500, 560, 1100),
                    isLearned = true
                ),
                RemoteButton(
                    id = "ac_temp_up",
                    label = "升温",
                    acAction = AcAction.TEMP_UP,
                    rawPattern = listOf(9000, 4500, 560, 1300),
                    isLearned = true
                )
            )
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(staticAc.id, initialProfile = staticAc).also { store.put("static", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitForIdle()
            compose.onNodeWithTag("ac_static_source_status").assertIsDisplayed()
            assertTrue(
                stateDescriptionOf("ac_static_source_status")
                    .contains(app.getString(R.string.ac_source_badge_static_keys))
            )
            assertTrue(compose.onAllNodesWithTag("ac_provenance_strip").fetchSemanticsNodes().isEmpty())
            capture("07_static_learned_ac")
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun narrow320dpAnd200PercentFontScaleKeepsCalibrationSheetScrollableAndAccessible() {
        RuntimeEnvironment.setFontScale(2.0f)
        AppStrings.initialize(app)
        val signalStore = AcSignalStore(app)
        val store = ViewModelStore()
        val clockMs = 1_794_132_900_000L // 2026-11-08 10:15:00 UTC
        val sentAt = 1_794_132_300_000L  // 2026-11-08 10:05:00 UTC
        val profile = protocol670Profile(
            id = "ac_narrow_200",
            settings = AcSettings(
                powerOn = true,
                temperature = 26,
                mode = AcMode.COOL,
                fanSpeed = AcFanSpeed.AUTO,
                settingOrigin = AcSettingOrigin.REAL_SEND,
                lastRealSentAtEpochMs = sentAt
            ),
            lastSentAt = sentAt
        )
        val vm = RemoteControlViewModel(
            remoteId = profile.id,
            initialProfile = profile,
            acSignalEncoder = signalStore,
            timerNowMillis = { clockMs }
        ).also { store.put("narrow", it) }
        var observedFontScale = 0f
        try {
            compose.setContent {
                observedFontScale = LocalDensity.current.fontScale
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteControlScreen(viewModel = vm, onBack = {})
                }
            }
            compose.waitUntil(5_000) {
                AcAction.POWER_ON in vm.protocolDeclaredAcActions.value &&
                    compose.onAllNodesWithTag("ac_provenance_strip").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            assertEquals(2.0f, observedFontScale, 0.01f)
            assertEquals(2.0f, app.resources.configuration.fontScale, 0.01f)

            compose.onNodeWithTag("ac_provenance_strip").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("ac_sync_calibrate_local").fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()

            // Verify every key recovery action scrolls cleanly into view at 320dp + 200% font scale.
            compose.onNodeWithTag("ac_sync_temp_down").performScrollTo().performClick()
            compose.onNodeWithTag("ac_sync_draft_diff").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("ac_sync_calibrate_local").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_send_target").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_explicit_power_on").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithTag("ac_sync_explicit_power_off").performScrollTo().assertIsDisplayed().assertIsEnabled()
            capture("08_sheet_narrow_200pct", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
            runBlocking { signalStore.closeDatabaseForTest() }
        }
    }
}
