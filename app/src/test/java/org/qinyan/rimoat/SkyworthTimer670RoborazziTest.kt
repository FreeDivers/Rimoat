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

    @Before fun setFixedClock() {
        originalTimeZone = TimeZone.getDefault()
        originalClockFormat = Settings.System.getString(app.contentResolver, Settings.System.TIME_12_24)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, "24")
        // The timer's System method reference uses Robolectric's clock through instrumentation.
        assertTrue(SystemClock.setCurrentTimeMillis(45_060_000L))
    }

    @After fun restoreClockConfiguration() {
        if (::originalTimeZone.isInitialized) TimeZone.setDefault(originalTimeZone)
        Settings.System.putString(app.contentResolver, Settings.System.TIME_12_24, originalClockFormat)
    }

    private class TimerEncoder : AcSignalEncoder {
        override suspend fun protocolFor(sourceRemoteId: String) = 670
        override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL)
        override suspend fun availableActions(protocol: Int) = setOf(AcAction.TIMER)
        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction) =
            protocol == 670 && action == AcAction.TIMER && AcTimerOptions.supports(protocol, settings)

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            check(supportsAction(protocol, settings, action))
            val original = SkyworthTimer670Fixture.frame(settings.timerMinutes, if (settings.powerOn) 0x20 else 0x40)
            val frame = SkyworthTimer670.restoreHours(original, settings.timerMinutes)
            return listOf(IrSignal.Raw(frame[0], frame.copyOfRange(1, frame.size)))
        }
    }

    @Test fun fullDayShutdownMatchesSelectedDurationAndSentFrame() = sendFullDay(powerOn = true)

    @Test fun fullDayStartupMatchesSelectedDurationAndSentFrame() = sendFullDay(powerOn = false)

    private fun sendFullDay(powerOn: Boolean) {
        AppStrings.initialize(app)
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
            val vm = RemoteControlViewModel(profile.id, repository = repository, initialProfile = profile,
                acSignalEncoder = TimerEncoder(), onTransmitSignal = { sent += it }).also { store.put("remote", it) }
            fun assertStoredTimer(minutes: Int) {
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.waitUntil(5_000) {
                    compose.runOnIdle { !vm.isTransmitting.value }
                }
                assertNull(vm.operationError.value)
                assertEquals(minutes, vm.acState.value.timerMinutes)
                val saved = runBlocking { repository.loadAllRemotes().single { it.id == profile.id } }
                assertEquals(minutes, saved.acSettings.timerMinutes)
                assertEquals(powerOn, saved.acSettings.powerOn)
                assertEquals(saved.acSettings, vm.acState.value)
                assertTimerState(minutes)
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
            val tomorrow = app.getString(expectedTimeResource, app.getString(R.string.control_tomorrow_time, "12:31"))
            val confirm = compose.onNodeWithText(app.getString(R.string.control_set_timer))
            fun assertFullDay() {
                val duration = localizedTimerDurationLabel(1440, app)
                reading.assertIsDisplayed().assertTextEquals(duration)
                slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, duration))
                assertEquals(48f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
                plus.assertIsDisplayed().assertIsNotEnabled()
                minus.assertIsDisplayed().assertIsEnabled()
                hour.assertIsNotSelected()
                compose.onNodeWithText(tomorrow).assertIsDisplayed()
                confirm.assertIsDisplayed().assertIsEnabled()
            }
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(48f)) }
            assertFullDay()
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
            assertFullDay()
            hour.performClick().assertIsSelected()
            reading.assertTextEquals(localizedTimerDurationLabel(60, app))
            capture("${prefix}_editing", dialog = true)
            // Dismiss on the scrim without submitting the draft.
            compose.onNode(isDialog()).performTouchInput { click(Offset(centerX, height * .1f)) }
            assertStoredTimer(1440)
            assertEquals(1, sent.size)

            timerButton().performClick()
            assertFullDay()
            capture("${prefix}_reopened", dialog = true)
            slider.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0f)) }
            val disabled = app.getString(R.string.control_disable_timer)
            reading.assertTextEquals(disabled)
            slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, disabled))
            assertEquals(0f, slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
            minus.assertIsNotEnabled()
            plus.assertIsEnabled()
            hour.assertIsNotSelected()
            compose.onNodeWithText(tomorrow).assertDoesNotExist()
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

    private fun assertTimerState(minutes: Int) {
        val duration = if (minutes > 0) localizedTimerDurationLabel(minutes, app) else app.getString(R.string.control_disabled)
        val state = app.getString(R.string.screen_setting_state, app.getString(R.string.screen_setting), duration)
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
