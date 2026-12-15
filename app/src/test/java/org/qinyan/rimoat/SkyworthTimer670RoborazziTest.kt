package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.localizedLabel
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class,
    instrumentedPackages = ["org.qinyan.rimoat.ui.components.AcTimerBottomSheetKt"]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class SkyworthTimer670RoborazziTest {
    @get:Rule val screenshotDifferences = org.junit.rules.ErrorCollector()
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))
    private lateinit var originalTimeZone: TimeZone
    private var originalClockFormat: String? = null
    private var originalFontScale: Float = 1f

    @Before fun setFixedClock() {
        originalTimeZone = TimeZone.getDefault()
        originalClockFormat = Settings.System.getString(app.contentResolver, Settings.System.TIME_12_24)
        originalFontScale = app.resources.configuration.fontScale
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        // The timer's System method reference uses Robolectric's clock through instrumentation.
        assertTrue(SystemClock.setCurrentTimeMillis(45_060_000L))
    }

    @After fun restoreClockConfiguration() {
        RuntimeEnvironment.setFontScale(originalFontScale)
        if (::originalTimeZone.isInitialized) TimeZone.setDefault(originalTimeZone)
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, originalClockFormat)
    }

    private fun utcMillis(year: Int, month1Based: Int, day: Int, hour: Int, minute: Int): Long =
        GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month1Based - 1, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private class TimerEncoder(
        private val actions: Set<AcAction> = setOf(AcAction.TIMER)
    ) : AcSignalEncoder {
        override suspend fun protocolFor(sourceRemoteId: String) = 670
        override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL)
        override suspend fun availableActions(protocol: Int) = actions
        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction) =
            protocol == 670 && action in actions && (action != AcAction.TIMER || AcTimerOptions.supports(protocol, settings))

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            check(supportsAction(protocol, settings, action))
            if (action == AcAction.TIMER) {
                val original = SkyworthTimer670Fixture.frame(settings.timerMinutes, if (settings.powerOn) 0x20 else 0x40)
                val frame = SkyworthTimer670.restoreHours(original, settings.timerMinutes)
                return listOf(IrSignal.Raw(frame[0], frame.copyOfRange(1, frame.size)))
            }
            return listOf(IrSignal.Raw(38_000, intArrayOf(3047, 3047, 3047, 4432, 554, 554)))
        }
    }

    @Test fun fullDayShutdownMatchesSelectedDurationAndSentFrame() = sendFullDay(powerOn = true)

    @Test fun fullDayStartupMatchesSelectedDurationAndSentFrame() = sendFullDay(powerOn = false)

    @Test fun reopeningAt2300SeparatesOriginalMidnightEtaDraft0100ReplacementAndPastEstimatedTime() {
        AppStrings.initialize(app)
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2300 = utcMillis(2026, 11, 8, 23, 0)
        val t0005 = utcMillis(2026, 11, 9, 0, 5)
        var currentTimeMs = t2200
        val profile = RemoteProfile(
            id = "ac_split",
            name = "AC",
            category = DeviceCategory.AC,
            acProtocolId = 670,
            acSettings = AcSettings(powerOn = true, temperature = 26)
        )
        val sent = mutableListOf<IrSignal>()
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        try {
            runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(profile)
            }
            val vm = RemoteControlViewModel(
                remoteId = profile.id,
                repository = repository,
                initialProfile = profile,
                acSignalEncoder = TimerEncoder(),
                onTransmitSignal = { sent += it },
                timerNowMillis = { currentTimeMs }
            ).also { store.put("remote", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            compose.waitUntil(5_000) { AcAction.TIMER in vm.availableAcActions.value }

            // 22:00: Send 2-hour off-timer (ETA next day 00:00).
            timerButton().performScrollTo().performClick()
            timerPreset(120).performClick().assertIsSelected()
            compose.onNodeWithText(
                app.getString(R.string.control_expected_off, app.getString(R.string.control_tomorrow_time, "00:00"))
            ).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.control_set_timer)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.waitUntil(5_000) { compose.runOnIdle { !vm.isTransmitting.value } }
            assertEquals(1, sent.size)
            assertEquals(120, vm.acState.value.timerMinutes)
            assertEquals(t2200, vm.acState.value.timerSentAtEpochMs)
            assertEquals(false, vm.acState.value.timerTargetPowerOn)

            // 23:00: Reopen sheet -> clearly distinguishes original Tomorrow 00:00 vs new 2h draft Tomorrow 01:00.
            currentTimeMs = t2300
            timerButton().performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_recorded)).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(R.string.ac_timer_record_expected_off, app.getString(R.string.control_tomorrow_time, "00:00"))
            ).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(
                    R.string.ac_timer_record_sent_meta,
                    app.getString(R.string.control_today_time, "22:00"),
                    localizedTimerDurationLabel(120, app)
                )
            ).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_draft)).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(R.string.ac_timer_draft_expected_off, app.getString(R.string.control_tomorrow_time, "01:00"))
            ).assertIsDisplayed()
            assertEquals(1, sent.size)
            capture("skyworth_timer_670_reopen_2300_split", dialog = true)

            // Dismiss without confirming -> committed record stays 22:00 / 00:00 with 0 extra sends.
            compose.onNode(isDialog()).performTouchInput { click(Offset(centerX, height * .08f)) }
            compose.onNode(isDialog()).assertDoesNotExist()
            assertEquals(1, sent.size)
            assertEquals(t2200, vm.acState.value.timerSentAtEpochMs)

            // 00:05 next day: past estimated time without asserting AC turned off and with 0 extra sends.
            currentTimeMs = t0005
            timerButton().performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_past)).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(R.string.ac_timer_record_past_off, app.getString(R.string.control_today_time, "00:00"))
            ).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(
                    R.string.ac_timer_record_sent_meta,
                    app.getString(R.string.ac_timer_yesterday_time, "22:00"),
                    localizedTimerDurationLabel(120, app)
                )
            ).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.ac_timer_record_past_off_note)).assertIsDisplayed()
            assertTrue("Expiry must not claim AC powered off", vm.acState.value.powerOn)
            assertEquals(1, sent.size)
            capture("skyworth_timer_670_past_estimated", dialog = true)

            // Confirming a new 2h timer replaces the old past-due record only on explicit confirmation.
            currentTimeMs = t2300
            timerPreset(120).performClick().assertIsSelected()
            compose.onNodeWithText(app.getString(R.string.control_set_timer)).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.waitUntil(5_000) { compose.runOnIdle { !vm.isTransmitting.value } }
            assertEquals(2, sent.size)
            assertEquals(t2300, vm.acState.value.timerSentAtEpochMs)
            assertEquals(120, vm.acState.value.timerMinutes)
        } finally {
            compose.runOnIdle { store.clear() }
            scope.cancel()
            repository.close()
        }
    }

    @Test fun legacyUnknownTimestampAndTemperatureAdjustmentUncertaintyRenderHonestly() {
        AppStrings.initialize(app)
        val t2230 = utcMillis(2026, 11, 8, 22, 30)
        var currentTimeMs = t2230
        val legacyProfile = RemoteProfile(
            id = "ac_legacy",
            name = "AC",
            category = DeviceCategory.AC,
            acProtocolId = 670,
            acSettings = AcSettings(powerOn = true, temperature = 25, timerMinutes = 120)
        )
        val sent = mutableListOf<IrSignal>()
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        try {
            runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(legacyProfile)
            }
            val vm = RemoteControlViewModel(
                remoteId = legacyProfile.id,
                repository = repository,
                initialProfile = legacyProfile,
                acSignalEncoder = TimerEncoder(setOf(AcAction.TIMER, AcAction.TEMP_UP, AcAction.TEMP_DOWN)),
                onTransmitSignal = { sent += it },
                timerNowMillis = { currentTimeMs }
            ).also { store.put("remote", it) }

            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            compose.waitUntil(5_000) { AcAction.TIMER in vm.availableAcActions.value }

            // Legacy timer without send timestamp shows only known duration and never guesses ETA.
            timerButton().performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_saved)).assertIsDisplayed()
            compose.onNodeWithText(
                app.getString(R.string.ac_timer_record_unknown_time_off, localizedTimerDurationLabel(120, app))
            ).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.ac_timer_record_unknown_time_note)).assertIsDisplayed()
            compose.onNode(hasText(app.getString(R.string.ac_timer_section_recorded))).assertDoesNotExist()
            capture("skyworth_timer_670_legacy_unknown_time", dialog = true)

            compose.onNode(isDialog()).performTouchInput { click(Offset(centerX, height * .08f)) }
            compose.onNode(isDialog()).assertDoesNotExist()

            // Adjusting temperature marks timer state uncertain instead of implicitly extending.
            compose.onNodeWithContentDescription(app.getString(R.string.control_temp_up)).performClick()
            compose.waitUntil(5_000) { compose.runOnIdle { !vm.isTransmitting.value } }
            assertEquals(1, sent.size)
            assertTrue(vm.acState.value.timerStateUncertain)
            assertEquals(0, vm.acState.value.timerMinutes)

            timerButton().performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_uncertain)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.ac_timer_record_uncertain_off)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.ac_timer_record_uncertain_hint)).assertIsDisplayed()
            capture("skyworth_timer_670_uncertain_after_temp", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
            scope.cancel()
            repository.close()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h891dp-mdpi")
    fun timerReopenSplitAdaptsToTwelveHourEnglishAndLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "12")
        AppStrings.initialize(app)
        val t2200 = utcMillis(2026, 11, 8, 22, 0)
        val t2300 = utcMillis(2026, 11, 8, 23, 0)
        val profile = RemoteProfile(
            id = "ac_en_12h",
            name = "AC",
            category = DeviceCategory.AC,
            acProtocolId = 670,
            acSettings = AcSettings(
                powerOn = true,
                temperature = 24,
                timerMinutes = 120,
                timerSentAtEpochMs = t2200,
                timerTargetPowerOn = false
            )
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = profile.id,
            initialProfile = profile,
            acSignalEncoder = TimerEncoder(),
            timerNowMillis = { t2300 }
        ).also { store.put("remote", it) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            compose.waitUntil(5_000) { AcAction.TIMER in vm.availableAcActions.value }
            val moreTab = compose.onAllNodesWithText(app.getString(R.string.control_more_page))
            if (moreTab.fetchSemanticsNodes().isNotEmpty()) {
                moreTab.onFirst().performClick()
            }
            timerButton().performScrollTo().performClick()
            val title = compose.onNodeWithText(app.getString(R.string.control_timer_off))
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            title.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(2f, layouts.single().layoutInput.density.fontScale, 0.01f)
            compose.onNodeWithText(app.getString(R.string.ac_timer_section_recorded)).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("12:00", substring = true) and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("1:00", substring = true) and hasAnyAncestor(isDialog())).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.control_set_timer)).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText(app.getString(R.string.control_disable_timer)).assertIsDisplayed().assertIsEnabled()
            capture("skyworth_timer_670_split_12h_large_font", dialog = true)
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

    private fun sendFullDay(powerOn: Boolean) {
        AppStrings.initialize(app)
        val fixedNow = 45_060_000L
        val profile = RemoteProfile("ac", "AC", category = DeviceCategory.AC, acProtocolId = 670,
            acSettings = AcSettings(powerOn = powerOn))
        val sent = mutableListOf<IrSignal>()
        val store = ViewModelStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val prefix = if (powerOn) "skyworth_timer_670_shutdown" else "skyworth_timer_670_startup"
        try {
            runBlocking {
                repository.awaitLoaded()
                repository.saveRemote(profile)
            }
            val vm = RemoteControlViewModel(
                remoteId = profile.id,
                repository = repository,
                initialProfile = profile,
                acSignalEncoder = TimerEncoder(),
                onTransmitSignal = { sent += it },
                timerNowMillis = { fixedNow }
            ).also { store.put("remote", it) }
            fun assertStoredTimer(minutes: Int) {
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.waitUntil(5_000) {
                    compose.runOnIdle { !vm.isTransmitting.value }
                }
                assertNull(vm.operationError.value)
                assertEquals(minutes, vm.acState.value.timerMinutes)
                assertEquals(if (minutes > 0) fixedNow else 0L, vm.acState.value.timerSentAtEpochMs)
                assertEquals(if (minutes > 0) !powerOn else null, vm.acState.value.timerTargetPowerOn)
                val saved = runBlocking { repository.loadAllRemotes().single { it.id == profile.id } }
                assertEquals(minutes, saved.acSettings.timerMinutes)
                assertEquals(powerOn, saved.acSettings.powerOn)
                assertEquals(saved.acSettings, vm.acState.value)
                assertTimerState(minutes, powerOn)
            }
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) { RemoteControlScreen(vm, onBack = {}) }
            }
            compose.waitUntil(5_000) { AcAction.TIMER in vm.availableAcActions.value }
            timerButton()
                .performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText(app.getString(if (powerOn) R.string.control_timer_off else R.string.control_timer_on))
                .assertIsDisplayed()
            val expectedTimeResource = if (powerOn) R.string.control_expected_off else R.string.control_expected_on
            val draftTimeResource = if (powerOn) R.string.ac_timer_draft_expected_off else R.string.ac_timer_draft_expected_on
            val recordTimeResource = if (powerOn) R.string.ac_timer_record_expected_off else R.string.ac_timer_record_expected_on
            val hour = timerPreset(60)
            hour.assertIsDisplayed().assertIsEnabled().assertIsSelected()
            compose.onNodeWithText(app.getString(expectedTimeResource,
                app.getString(R.string.control_today_time, "13:31"))).assertIsDisplayed()
            capture("${prefix}_before", dialog = true)

            val slider = compose.onNodeWithContentDescription(app.getString(R.string.control_timer_duration))
            val reading = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
                and hasAnyAncestor(isDialog()))
            val plus = compose.onNodeWithContentDescription(app.getString(R.string.control_extend_timer))
            val minus = compose.onNodeWithContentDescription(app.getString(R.string.control_shorten_timer))
            plus.performTouchInput { click() }
            reading.assertTextEquals(localizedTimerDurationLabel(61))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, localizedTimerDurationLabel(61)))
            slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, localizedTimerDurationLabel(61)))
            assertEquals(2f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
            compose.onNodeWithText(app.getString(expectedTimeResource,
                app.getString(R.string.control_today_time, "13:32"))).assertIsDisplayed()
            assertTrue(sent.isEmpty())
            capture("${prefix}_fine", dialog = true)
            minus.performTouchInput { click() }
            reading.assertTextEquals(localizedTimerDurationLabel(60))
            for ((key, first, second) in listOf(Triple(plus, 61, 62), Triple(minus, 61, 60))) {
                compose.mainClock.autoAdvance = false
                key.performTouchInput { down(center) }
                compose.mainClock.advanceTimeBy(400)
                reading.assertTextEquals(localizedTimerDurationLabel(if (key === plus) 60 else 62))
                // The scrollable sheet waits for tap intent before emitting its press interaction.
                compose.mainClock.advanceTimeBy(200)
                reading.assertTextEquals(localizedTimerDurationLabel(first))
                compose.mainClock.advanceTimeBy(180)
                reading.assertTextEquals(localizedTimerDurationLabel(second))
                key.performTouchInput { up() }
                compose.mainClock.advanceTimeBy(600)
                reading.assertTextEquals(localizedTimerDurationLabel(second))
                assertTrue(sent.isEmpty())
                compose.mainClock.autoAdvance = true
                compose.waitForIdle()
            }
            val tomorrowClock = app.getString(R.string.control_tomorrow_time, "12:31")
            val tomorrowInitial = app.getString(expectedTimeResource, tomorrowClock)
            val tomorrowDraft = app.getString(draftTimeResource, tomorrowClock)
            val tomorrowRecord = app.getString(recordTimeResource, tomorrowClock)
            val confirm = compose.onNodeWithText(app.getString(R.string.control_set_timer))
            fun assertFullDay(hasCommittedRecord: Boolean) {
                val duration = localizedTimerDurationLabel(1440, app)
                reading.assertIsDisplayed().assertTextEquals(duration)
                slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, duration))
                assertEquals(48f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                plus.assertIsDisplayed().assertIsNotEnabled()
                minus.assertIsDisplayed().assertIsEnabled()
                hour.assertIsNotSelected()
                if (hasCommittedRecord) {
                    compose.onNodeWithText(tomorrowRecord).assertIsDisplayed()
                    compose.onNodeWithText(tomorrowDraft).assertIsDisplayed()
                } else {
                    compose.onNodeWithText(tomorrowInitial).assertIsDisplayed()
                }
                confirm.assertIsDisplayed().assertIsEnabled()
            }
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(48f)) }
            assertFullDay(hasCommittedRecord = false)
            assertTrue(sent.isEmpty())
            capture("${prefix}_selected", dialog = true)
            confirm.performClick()
            assertStoredTimer(1440)
            compose.runOnIdle {
                val signal = sent.single() as IrSignal.Raw
                val bytes = SkyworthTimer670Fixture.decode(intArrayOf(signal.frequencyHz) + signal.patternMicros)
                assertEquals(if (powerOn) 0x20 else 0x40, bytes[3] and 0x60)
                assertEquals(24, bytes[7])
                assertEquals(0, bytes[8] and 0x3f)
                assertEquals(bytes.take(13).sum() and 0xff, bytes[13])
                assertEquals(1440, vm.acState.value.timerMinutes)
                assertEquals(powerOn, vm.acState.value.powerOn)
                assertNull(vm.operationError.value)
            }
            capture("${prefix}_sent")

            timerButton().performClick()
            assertFullDay(hasCommittedRecord = true)
            hour.performClick().assertIsSelected()
            reading.assertTextEquals(localizedTimerDurationLabel(60, app))
            compose.onNodeWithText(tomorrowRecord).assertIsDisplayed()
            capture("${prefix}_editing", dialog = true)
            // Dismiss on the scrim without submitting the draft.
            compose.onNode(isDialog()).performTouchInput { click(Offset(centerX, height * .08f)) }
            assertStoredTimer(1440)
            assertEquals(1, sent.size)

            timerButton().performClick()
            assertFullDay(hasCommittedRecord = true)
            capture("${prefix}_reopened", dialog = true)
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
            val disabled = app.getString(R.string.control_disable_timer)
            reading.assertTextEquals(disabled)
            slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, disabled))
            assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
            minus.assertIsNotEnabled()
            plus.assertIsEnabled()
            hour.assertIsNotSelected()
            compose.onNodeWithText(tomorrowDraft).assertDoesNotExist()
            compose.onNodeWithText(tomorrowRecord).assertIsDisplayed()
            confirm.assertDoesNotExist()
            val disable = compose.onNode(hasText(disabled) and hasClickAction() and hasAnyAncestor(isDialog()))
            disable.assertIsDisplayed().assertIsEnabled()
            assertEquals(1, sent.size)
            capture("${prefix}_zero", dialog = true)
            disable.performClick()
            assertStoredTimer(0)
            assertEquals(2, sent.size)
            val cancel = sent.last() as IrSignal.Raw
            assertArrayEquals(SkyworthTimer670Fixture.frame(0, if (powerOn) 0x20 else 0x40),
                intArrayOf(cancel.frequencyHz) + cancel.patternMicros)
            capture("${prefix}_disabled")
        } finally {
            compose.runOnIdle { store.clear() }
            scope.cancel()
            repository.close()
        }
    }

    private fun timerPreset(minutes: Int) = compose.onNode(
        hasText(localizedTimerDurationLabel(minutes, app)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and hasAnyAncestor(isDialog())
    )

    private fun timerButton(unmerged: Boolean = false) = compose.onNode(
        hasContentDescription(localizedLabel(AcAction.TIMER, app)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button) and hasClickAction(),
        useUnmergedTree = unmerged
    )

    private fun assertTimerState(minutes: Int, powerOn: Boolean) {
        val stateDetail = if (minutes > 0) {
            val duration = localizedTimerDurationLabel(minutes, app)
            val eta = app.getString(R.string.control_tomorrow_time, "12:31")
            app.getString(
                if (powerOn) R.string.ac_timer_button_state_active_off else R.string.ac_timer_button_state_active_on,
                duration,
                eta
            )
        } else {
            app.getString(R.string.control_disabled)
        }
        val state = app.getString(R.string.screen_setting_state, app.getString(R.string.screen_setting), stateDetail)
        timerButton().performScrollTo()
        for (unmerged in listOf(false, true)) {
            timerButton(unmerged).assertIsDisplayed().assertIsEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val node = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        try {
            node.captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        } catch (difference: AssertionError) {
            screenshotDifferences.addError(difference)
        }
    }
}
