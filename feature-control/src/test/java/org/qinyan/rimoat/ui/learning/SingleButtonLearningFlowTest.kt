package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.testing.attachTestReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SingleButtonLearningFlowTest {
    @get:org.junit.Rule val strings = org.qinyan.rimoat.testing.AppStringsResourceRule()

    private val stores = androidx.lifecycle.ViewModelStore()
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var learnerManager: IrLearnerManager

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        learnerManager = IrLearnerManager(context = null)
        learnerManager.mockLearner.setSimulatedDelayMs(0L)
    }

    @After
    fun tearDown() {
        learnerManager.cancel()
        org.qinyan.rimoat.clearViewModelsAndAwait(stores, testDispatcher)
        Dispatchers.resetMain()
    }

    private fun createSampleProfile(): RemoteProfile {
        return RemoteProfile(
            id = "test_remote_1",
            name = "测试电视遥控器",
            category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton(
                    id = "btn_power",
                    label = "电源",
                    iconName = "power",
                    signalType = SignalType.NEC,
                    necAddress = 0x00FF,
                    necCommand = 0x45
                ),
                RemoteButton(
                    id = "btn_mute",
                    label = "静音",
                    iconName = "volume_off",
                    signalType = SignalType.RAW,
                    rawPattern = listOf(9000, 4500, 560, 560)
                )
            )
        )
    }

    @Test
    fun testLearningModeToggle() {
        val viewModel = RemoteControlViewModel(
            remoteId = "test_remote_1",
            learnerManager = learnerManager,
            initialProfile = createSampleProfile()
        ).also { stores.put("controller", it) }

        assertFalse(viewModel.isLearningMode.value)

        viewModel.toggleLearningMode()
        assertTrue(viewModel.isLearningMode.value)

        viewModel.setLearningMode(false)
        assertFalse(viewModel.isLearningMode.value)
    }

    @Test
    fun testStartAndDismissLearningDialog() {
        val profile = createSampleProfile()
        val viewModel = RemoteControlViewModel(
            remoteId = "test_remote_1",
            learnerManager = learnerManager,
            initialProfile = profile
        ).also { stores.put("controller", it) }

        assertNull(viewModel.learningDialogButton.value)

        val targetButton = profile.buttons[0]
        viewModel.startLearningButton(targetButton)
        assertEquals(targetButton, viewModel.learningDialogButton.value)

        viewModel.dismissLearningDialog()
        assertNull(viewModel.learningDialogButton.value)
        assertEquals(LearningState.Idle, learnerManager.state.value)
    }

    @Test
    fun capturedSignalStaysInViewModelAcrossScreenStopAndClearsOnDismiss() {
        val profile = createSampleProfile()
        val viewModel = RemoteControlViewModel(
            remoteId = profile.id,
            learnerManager = learnerManager,
            initialProfile = profile
        ).also { stores.put("controller", it) }
        val button = profile.buttons.first()
        val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))

        viewModel.startLearningButton(button)
        viewModel.updateLearningCapture(button.id, signal)
        viewModel.onScreenStopped()

        assertEquals(button.id, viewModel.learningDialogButton.value?.id)
        assertEquals(button.id to signal, viewModel.capturedLearningSignal.value)
        viewModel.dismissLearningDialog()
        assertNull(viewModel.capturedLearningSignal.value)
    }

    @Test
    fun demoSurvivesStopAndModeSwitchUntilSameWaveformIsRecapturedByHardware() = runBlocking {
        val profile = LegacyRemoteMigration.normalizeKeys(createSampleProfile().copy(
            verifiedFunctions = listOf(ButtonKey.POWER.name, ButtonKey.MUTE.name),
            buttons = createSampleProfile().buttons.mapIndexed { i, b ->
                b.copy(key = if (i == 0) ButtonKey.POWER else ButtonKey.MUTE)
            }
        ))
        val vm = RemoteControlViewModel(profile.id, learnerManager = learnerManager, initialProfile = profile)
            .also { stores.put("controller", it) }
        val button = profile.buttons.first()
        val waveform = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))
        vm.startLearningButton(button)
        learnerManager.attachTestReceiver(waveform)
        learnerManager.setForceMockMode(true)
        learnerManager.mockLearner.triggerManualSignal(waveform)
        val demo = learnerManager.startLearning().getOrThrow()
        assertEquals(CaptureSource.DEMO, demo.captureSource)
        vm.updateLearningCapture(button.id, demo)
        learnerManager.setForceMockMode(false)
        vm.onScreenStopped()
        vm.onScreenStarted()
        val restored = requireNotNull(vm.capturedLearningSignal.value).second
        var saves = 0
        vm.saveLearnedButton(button, restored) { saves++ }
        vm.retrySaveLearnedButton()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, saves)
        assertFalse(vm.isSavingButton.value)
        assertEquals(UiText.Resource(R.string.learning_demo_preview), vm.learningError.value)
        assertEquals(button, vm.learningDialogButton.value)
        assertEquals(profile, vm.remoteProfile.value)

        val hardware = learnerManager.startLearning().getOrThrow()
        assertEquals(CaptureSource.HARDWARE, hardware.captureSource)
        assertTrue(demo.patternMicros.contentEquals(hardware.patternMicros))
        assertFalse(demo == hardware)
        vm.updateLearningCapture(button.id, hardware)
        assertEquals(hardware, vm.capturedLearningSignal.value?.second)
        assertNull(vm.learningError.value)
        learnerManager.setForceMockMode(true)
        vm.saveLearnedButton(button, hardware) { saves++ }
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, saves)
        assertNull(vm.learningDialogButton.value)
        assertEquals(profile.copy(
            buttons = listOf(button.withLearnedSignal(hardware), profile.buttons.last()),
            verifiedFunctions = listOf(ButtonKey.MUTE.name)
        ), vm.remoteProfile.value)
    }

    @Test
    fun testSaveLearnedButtonUpdatesSignalToRaw() {
        val profile = createSampleProfile()
        val viewModel = RemoteControlViewModel(
            remoteId = "test_remote_1",
            learnerManager = learnerManager,
            initialProfile = profile
        ).also { stores.put("controller", it) }

        val targetButton = profile.buttons[0]
        assertEquals(SignalType.NEC, targetButton.signalType)
        viewModel.startLearningButton(targetButton)

        val learnedSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))
        viewModel.saveLearnedButton(targetButton, learnedSignal)
        testDispatcher.scheduler.advanceUntilIdle()

        // Dialog should be dismissed
        assertNull(viewModel.learningDialogButton.value)

        // Button in profile should now be updated to RAW with learned pulses
        val updatedProfile = viewModel.remoteProfile.value
        assertNotNull(updatedProfile)
        val updatedButton = updatedProfile?.buttons?.find { it.id == targetButton.id }
        assertNotNull(updatedButton)
        assertEquals(SignalType.RAW, updatedButton?.signalType)
        assertEquals(38000, updatedButton?.frequencyHz)
        assertEquals(listOf(9000, 4500, 560, 560, 560, 1690), updatedButton?.rawPattern)
        assertNull(updatedButton?.necAddress)
        assertNull(updatedButton?.necCommand)
    }

    @Test
    fun testTestTransmitSignalTriggersCallback() {
        var transmittedSignal: IrSignal? = null

        val profile = createSampleProfile()
        val viewModel = RemoteControlViewModel(
            remoteId = "test_remote_1",
            learnerManager = learnerManager,
            initialProfile = profile,
            onTransmitSignal = { transmittedSignal = it }
        ).also { stores.put("controller", it) }

        val testSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))
        viewModel.testTransmitSignal(testSignal)
        testDispatcher.scheduler.advanceUntilIdle()

        // sendButton calls onTransmitSignal
        viewModel.sendButton(profile.buttons[0].withLearnedSignal(testSignal))
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotNull(transmittedSignal)
        assertTrue(transmittedSignal is IrSignal.Raw)
        val raw = transmittedSignal as IrSignal.Raw
        assertEquals(38000, raw.frequencyHz)
        assertEquals(4, raw.patternMicros.size)
    }

    @Test
    fun saveLearnedButtonPersistsRc5AndRc6DualToggleWaveformsAndAlternatesFrames() {
        val transmitted = mutableListOf<IrSignal>()
        val base = LegacyRemoteMigration.normalizeKeys(
            createSampleProfile().copy(
                verifiedFunctions = listOf(ButtonKey.POWER.name, ButtonKey.MUTE.name),
                buttons = createSampleProfile().buttons.mapIndexed { idx, btn ->
                    btn.copy(key = if (idx == 0) ButtonKey.POWER else ButtonKey.MUTE)
                }
            )
        )
        val seeded = base.copy(
            buttons = base.buttons.map { btn ->
                if (btn.id == "btn_power") {
                    btn.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = ButtonKey.POWER.name,
                            signalVersion = base.signalVersionFor(btn),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                } else btn
            }
        )
        val viewModel = RemoteControlViewModel(
            remoteId = seeded.id,
            learnerManager = learnerManager,
            initialProfile = seeded,
            onTransmitSignal = { transmitted += it }
        ).also { stores.put("dual_toggle_vm", it) }

        // 1. Learn Philips RC5 toggle waveform and verify dual waveforms persist & alternate on consecutive presses.
        val rc5Capture = IrProtocolEncoder.encodeRc5(address = 0, command = 12)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val initialPower = seeded.buttons.first { it.id == "btn_power" }
        viewModel.startLearningButton(initialPower)
        viewModel.saveLearnedButton(initialPower, rc5Capture)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.learningDialogButton.value)
        val rc5Saved = checkNotNull(viewModel.remoteProfile.value?.buttons?.first { it.id == "btn_power" })
        assertTrue(rc5Saved.isLearned)
        assertEquals(SignalType.RAW, rc5Saved.signalType)
        assertEquals(36000, rc5Saved.frequencyHz)
        assertEquals(36000, rc5Saved.alternateFrequencyHz)
        assertTrue(rc5Saved.alternateRawPattern.isNotEmpty())
        assertNull(rc5Saved.matchConclusion)
        assertEquals(listOf(ButtonKey.MUTE.name), viewModel.remoteProfile.value?.verifiedFunctions)

        repeat(3) {
            viewModel.sendButton(rc5Saved)
            testDispatcher.scheduler.advanceUntilIdle()
        }
        assertEquals(3, transmitted.size)
        val rc5Press0 = transmitted[0] as IrSignal.Raw
        val rc5Press1 = transmitted[1] as IrSignal.Raw
        val rc5Press2 = transmitted[2] as IrSignal.Raw
        assertEquals(36000, rc5Press0.frequencyHz)
        assertEquals(36000, rc5Press1.frequencyHz)
        assertFalse(rc5Press0.patternMicros.contentEquals(rc5Press1.patternMicros))
        assertTrue(rc5Press0.patternMicros.contentEquals(rc5Press2.patternMicros))

        // 2. Learn Philips RC6 Mode 0 toggle waveform and verify dual waveforms persist & alternate.
        transmitted.clear()
        val rc6Capture = IrProtocolEncoder.encodeRc6(address = 0, command = 12)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val muteBtn = checkNotNull(viewModel.remoteProfile.value?.buttons?.first { it.id == "btn_mute" })
        viewModel.startLearningButton(muteBtn)
        viewModel.saveLearnedButton(muteBtn, rc6Capture)
        testDispatcher.scheduler.advanceUntilIdle()

        val rc6Saved = checkNotNull(viewModel.remoteProfile.value?.buttons?.first { it.id == "btn_mute" })
        assertTrue(rc6Saved.isLearned)
        assertEquals(36000, rc6Saved.frequencyHz)
        assertEquals(36000, rc6Saved.alternateFrequencyHz)
        assertTrue(rc6Saved.alternateRawPattern.isNotEmpty())
        assertNull(rc6Saved.matchConclusion)

        repeat(2) {
            viewModel.sendButton(rc6Saved)
            testDispatcher.scheduler.advanceUntilIdle()
        }
        assertEquals(2, transmitted.size)
        val rc6Press0 = transmitted[0] as IrSignal.Raw
        val rc6Press1 = transmitted[1] as IrSignal.Raw
        assertEquals(36000, rc6Press0.frequencyHz)
        assertEquals(36000, rc6Press1.frequencyHz)
        assertFalse(rc6Press0.patternMicros.contentEquals(rc6Press1.patternMicros))

        // 3. Re-learning with a plain single-frame NEC capture clears alternateRawPattern cleanly.
        val plainCapture = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690), CaptureSource.HARDWARE)
        viewModel.startLearningButton(rc6Saved)
        viewModel.saveLearnedButton(rc6Saved, plainCapture)
        testDispatcher.scheduler.advanceUntilIdle()

        val plainSaved = checkNotNull(viewModel.remoteProfile.value?.buttons?.first { it.id == "btn_mute" })
        assertEquals(38000, plainSaved.frequencyHz)
        assertEquals(38000, plainSaved.alternateFrequencyHz)
        assertTrue(plainSaved.alternateRawPattern.isEmpty())
        assertNull(plainSaved.matchConclusion)
    }

    @Test
    fun unlearnedCustomButtonClickTriggersLearningWhenReceiverReadyOrPromptsOtherwise() = runBlocking {
        val customButton = RemoteButton(
            id = "custom_curtain",
            label = "窗帘",
            signalType = SignalType.RAW,
            rawPattern = emptyList()
        )
        val profile = createSampleProfile().copy(buttons = createSampleProfile().buttons + customButton)
        val viewModel = RemoteControlViewModel(
            remoteId = profile.id,
            learnerManager = learnerManager,
            initialProfile = profile
        ).also { stores.put("custom_click_vm", it) }

        // Without physical receiver ready, tapping an unlearned custom button prompts to learn it first.
        viewModel.sendButton(customButton)
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.learningDialogButton.value)
        assertEquals(UiText.Resource(R.string.msg_button_learn_first), viewModel.operationAppError.value?.message)
        assertEquals(ErrorAction.Learn(customButton.id), viewModel.operationAppError.value?.action)

        // When a physical receiver is ready, tapping the unlearned custom button opens single-button learning directly.
        viewModel.clearOperationError()
        learnerManager.attachTestReceiver(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        withTimeout(5_000L) {
            while (learnerManager.learnerType.value != LearnerType.USB_TIQIAA || !learnerManager.isAvailable.value) {
                withContext(Dispatchers.Default) { delay(5) }
            }
        }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.sendButton(customButton)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(customButton, viewModel.learningDialogButton.value)
        assertNull(viewModel.operationAppError.value)
    }
}

