package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import android.hardware.ConsumerIrManager
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.BuiltInIrTransmitter
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.widget.WidgetSnapshot
import org.qinyan.rimoat.widget.widgetAcPendingConfirmation
import org.qinyan.rimoat.widget.widgetAcSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import androidx.lifecycle.ViewModelStore
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeConsumerIrManager::class])
class RemoteControlViewModelTest {
    @get:org.junit.Rule val strings = AppStringsResourceRule()

    private val dispatcher = StandardTestDispatcher()
    private val stores = ViewModelStore()
    private var nextVm = 0
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() { org.qinyan.rimoat.clearViewModelsAndAwait(stores, dispatcher); Dispatchers.resetMain() }

    private fun tracked(vm: RemoteControlViewModel) = vm.also { stores.put("vm${nextVm++}", it) }

    private class RecordingEncoder : AcSignalEncoder {
        val requests = mutableListOf<Pair<AcSettings, AcAction>>()
        var modes = AcMode.entries.toList()
        var unsupported = emptySet<AcAction>()
        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction) = action !in unsupported
        override suspend fun protocolFor(sourceRemoteId: String) = 27
        override suspend fun supportedModes(protocol: Int) = modes
        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            assertEquals(27, protocol)
            delay(10) // Catch rapid clicks that read stale state before a previous send finishes.
            requests.add(settings to action)
            return listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560, 560)))
        }
    }
    private fun profile(settings: AcSettings = AcSettings()) = RemoteProfile("ac", "美的", category = DeviceCategory.AC,
        acProtocolId = 27, acSettings = settings)

    @Test fun stopDiscardsPendingSendsAndResumeAcceptsNewInput() {
        val encoder = RecordingEncoder()
        val sent = mutableListOf<IrSignal>()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder,
            onTransmitSignal = { sent.add(it) }))
        vm.increaseTemp(); vm.increaseTemp()
        dispatcher.scheduler.runCurrent() // First request is encoding, second is waiting for its lock.
        vm.onScreenStopped()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(sent.isEmpty())
        assertFalse(vm.isTransmitting.value)
        vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(sent.isEmpty())
        vm.onScreenStarted(); vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(27, vm.acState.value.temperature)
    }

    @Test fun stoppingAfterAcceptedSendKeepsCommittedState() {
        val encoder = RecordingEncoder()
        lateinit var vm: RemoteControlViewModel
        vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder,
            onTransmitSignal = { vm.onScreenStopped() }))
        vm.increaseTemp(); vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, encoder.requests.size)
        assertEquals(27, vm.acState.value.temperature)
        assertFalse(vm.isTransmitting.value)
    }

    @Test fun retainedControllerReloadsReplacedRemoteSettings() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder))
        dispatcher.scheduler.advanceUntilIdle()
        // Same Activity ViewModel survives removal and restoring/importing this remote ID.
        vm.setProfileForTesting(profile(AcSettings(temperature = 19, mode = AcMode.HEAT)))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(19, vm.acState.value.temperature)
        vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(20, encoder.requests.single().first.temperature)
        assertEquals(AcMode.HEAT, encoder.requests.single().first.mode)
    }

    @Test fun rapidTemperatureChangesCarryDifferentCompleteTargets() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder))
        vm.increaseTemp(); vm.increaseTemp(); vm.decreaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(27, 28, 27), encoder.requests.map { it.first.temperature })
        assertEquals(27, vm.acState.value.temperature)
    }

    @Test fun modeFanAndSwingRemainInputsWhenTemperatureChanges() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder))
        vm.cycleAcMode(); vm.cycleAcFanSpeed(); vm.toggleAcSwing(); vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        val final = encoder.requests.last().first
        assertEquals(AcMode.HEAT, final.mode)
        assertEquals(AcFanSpeed.LOW, final.fanSpeed)
        assertTrue(final.isSwingOn)
        assertEquals(27, final.temperature)
    }

    @Test fun failedTransmissionDoesNotAdvanceDisplayedState() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder,
            onTransmitSignal = { error("USB detached") }))
        vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(26, vm.acState.value.temperature)
        assertEquals(
            UiText.resource(R.string.msg_send_incomplete, UiText.Resource(R.string.control_unknown_error)),
            vm.operationError.value
        )
        assertTrue(vm.operationError.value !is UiText.Dynamic)
        assertFalse(vm.isTransmitting.value)
    }

    @Test fun restoredSettingsAndSupportedModesAreRespected() {
        val encoder = RecordingEncoder().apply { modes = listOf(AcMode.COOL, AcMode.FAN) }
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(temperature = 30)), acSignalEncoder = encoder))
        vm.increaseTemp(); vm.cycleAcMode()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, encoder.requests.size)
        assertEquals(AcMode.FAN, vm.acState.value.mode)
        assertEquals(30, vm.acState.value.temperature)
    }

    @Test fun temperatureBoundsStopSilentlyWithoutErrorOrTransmission() {
        for ((temperature, action) in listOf(
            16 to AcAction.TEMP_DOWN,
            30 to AcAction.TEMP_UP
        )) {
            val encoder = RecordingEncoder()
            val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(temperature = temperature)), acSignalEncoder = encoder))
            if (action == AcAction.TEMP_UP) vm.increaseTemp() else vm.decreaseTemp()
            dispatcher.scheduler.advanceUntilIdle()
            assertNull(vm.operationError.value)
            assertNull(vm.operationAppError.value)
            assertEquals(temperature, vm.acState.value.temperature)
            assertTrue(encoder.requests.isEmpty())
        }
    }

    @Test fun rapidQueuedTemperatureAndModeTapsExecuteInOrderAndStopQuietlyAtBoundary() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(temperature = 29, mode = AcMode.COOL)), acSignalEncoder = encoder))
        vm.increaseTemp()
        vm.increaseTemp()
        vm.cycleAcMode()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(AcAction.TEMP_UP, AcAction.MODE), encoder.requests.map { it.second })
        assertEquals(30, vm.acState.value.temperature)
        assertEquals(AcMode.HEAT, vm.acState.value.mode)
        assertNull(vm.operationError.value)
    }

    @Test fun powerUsesExplicitOnOffActionsAndKeepsPreviousSettings() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(mode = AcMode.HEAT, temperature = 22)), acSignalEncoder = encoder))
        vm.toggleAcPower(); vm.toggleAcPower()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(AcAction.POWER_OFF, AcAction.POWER_ON), encoder.requests.map { it.second })
        assertTrue(vm.acState.value.powerOn)
        assertEquals(22, vm.acState.value.temperature)
        assertEquals(AcMode.HEAT, vm.acState.value.mode)
    }

    @Test fun staticLearnedAcCannotPretendToChangeTemperature() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile().copy(useStaticAcButtons = true), acSignalEncoder = encoder))
        vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(encoder.requests.isEmpty())
        assertEquals(26, vm.acState.value.temperature)
    }

    @Test fun learningTemperatureKeyKeepsDynamicControlsAndReplaysOnlyItsRecordedSignal() {
        val encoder = RecordingEncoder()
        val sent = mutableListOf<IrSignal>()
        val button = RemoteButton("temperature", AcAction.TEMP_UP.label, acAction = AcAction.TEMP_UP)
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile().copy(buttons = listOf(button)),
            acSignalEncoder = encoder, onTransmitSignal = { sent += it }))
        val recorded = IrSignal.Raw(39500, intArrayOf(2400, 1200, 600))
        vm.saveLearnedButton(button, recorded)
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.remoteProfile.value!!.useStaticAcButtons)
        val learned = vm.remoteProfile.value!!.buttons.single()
        assertTrue(learned.isLearned)
        vm.sendButton(learned)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(recorded), sent)
        assertEquals(26, vm.acState.value.temperature)
        assertTrue(encoder.requests.isEmpty())
        vm.increaseTemp(); vm.cycleAcMode()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(27, vm.acState.value.temperature)
        assertEquals(AcMode.HEAT, vm.acState.value.mode)
        assertEquals(listOf(AcAction.TEMP_UP, AcAction.MODE), encoder.requests.map { it.second })
    }

    @Test fun learningAndMissingKeysDoNotEmitSignals() {
        val sent = mutableListOf<IrSignal>()
        val vm = tracked(RemoteControlViewModel("tv", onTransmitSignal = { sent.add(it) }))
        vm.sendButton(RemoteButton("num_1", "1"))
        val up = RemoteButton("up", "上", signalType = SignalType.NEC, necAddress = 1, necCommand = 2)
        vm.setLearningMode(true); vm.sendButton(up)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(sent.isEmpty())
        assertEquals(up, vm.learningDialogButton.value)
    }

    @Test fun greeFactoryFunctionsContainDistinctRealFrames() {
        val buttons = PresetRemotes.greeAc.buttons
        assertEquals(6, buttons.map { it.toIrSignal() }.toSet().size)
        assertTrue(buttons.all { it.rawPattern.size > 100 })
        assertEquals(184, PresetRemotes.greeAc.acProtocolId)
    }
    @Test fun unsupportedTemperatureDoesNotSendOrChangeStateAndModeStillWorks() {
        val encoder = RecordingEncoder().apply { unsupported = setOf(AcAction.TEMP_UP, AcAction.TEMP_DOWN) }
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(mode = AcMode.FAN)), acSignalEncoder = encoder))
        vm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(encoder.requests.isEmpty())
        assertEquals(26, vm.acState.value.temperature)
        assertEquals(
            UiText.resource(
                R.string.msg_send_incomplete,
                UiText.resource(R.string.msg_mode_no_temperature, UiText.Resource(R.string.control_fan))
            ),
            vm.operationError.value
        )
        vm.cycleAcMode()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(AcMode.AUTO, vm.acState.value.mode)
    }

    @Test fun directChoiceSendsOnlyTheChosenStateAndKeepsUnrelatedFields() {
        val encoder = RecordingEncoder()
        val original = AcSettings(temperature = 22, fanSpeed = AcFanSpeed.HIGH, isSwingOn = true, timerMinutes = 60)
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(original), acSignalEncoder = encoder))
        vm.selectAcState(AcStateChoice.forAction(AcAction.MODE).single { it.index == AcMode.AUTO.ordinal })
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, encoder.requests.size)
        val sent = encoder.requests.single()
        assertEquals(AcAction.MODE, sent.second)
        assertEquals(AcMode.AUTO, sent.first.mode)
        assertEquals(22, sent.first.temperature)
        assertEquals(AcFanSpeed.HIGH, sent.first.fanSpeed)
        assertTrue(sent.first.isSwingOn)
        assertEquals(0, sent.first.timerMinutes)
    }

    @Test fun openingChoicesDoesNotSendAndUnsupportedModesAreExcluded() = runTest(dispatcher) {
        val encoder = RecordingEncoder().apply { modes = listOf(AcMode.COOL, AcMode.FAN) }
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder))
        assertEquals(listOf("制冷", "送风"), vm.availableAcChoices(AcAction.MODE).map { it.label })
        assertTrue(encoder.requests.isEmpty())
        vm.selectAcState(AcStateChoice.forAction(AcAction.MODE).single { it.label == "制热" })
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(encoder.requests.isEmpty())
        assertEquals(AcMode.COOL, vm.acState.value.mode)
    }

    @Test fun directFanWindAndDisplayPreserveOtherStateAndFailedSendDoesNotCommit() {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = encoder))
        for (action in listOf(AcAction.FAN, AcAction.WIND_DIRECTION, AcAction.TEMPERATURE_DISPLAY)) {
            vm.selectAcState(AcStateChoice.forAction(action)[2])
        }
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(3, encoder.requests.size)
        assertEquals(AcFanSpeed.MEDIUM, vm.acState.value.fanSpeed)
        assertEquals(AcWindDirection.MIDDLE, vm.acState.value.windDirection)
        assertEquals(AcTemperatureDisplay.TARGET, vm.acState.value.temperatureDisplay)
        encoder.unsupported = setOf(AcAction.FAN)
        vm.selectAcState(AcStateChoice.forAction(AcAction.FAN)[3])
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(3, encoder.requests.size)
        assertEquals(AcFanSpeed.MEDIUM, vm.acState.value.fanSpeed)
    }

    @Test fun learnedAndLearningKeysHaveNoExplicitChoiceMenu() = runTest(dispatcher) {
        val encoder = RecordingEncoder()
        val vm = tracked(RemoteControlViewModel("ac", initialProfile = profile().copy(useStaticAcButtons = true), acSignalEncoder = encoder))
        assertTrue(vm.availableAcChoices(AcAction.MODE).isEmpty())
        vm.setProfileForTesting(profile())
        vm.setLearningMode(true)
        assertTrue(vm.availableAcChoices(AcAction.MODE).isEmpty())
        assertTrue(encoder.requests.isEmpty())
    }

    @Test fun operationErrorsKeepUiTextResourceIdentity() {
        val vm = tracked(RemoteControlViewModel("tv"))
        vm.sendButton(RemoteButton("num_1", "1"))
        assertEquals(
            org.qinyan.rimoat.i18n.UiText.Resource(R.string.msg_button_learn_first),
            vm.operationError.value
        )

        val acVm = tracked(RemoteControlViewModel("ac", initialProfile = profile(AcSettings(mode = AcMode.FAN)),
            acSignalEncoder = RecordingEncoder().apply { unsupported = setOf(AcAction.TEMP_UP) }))
        acVm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            org.qinyan.rimoat.i18n.UiText.resource(
                R.string.msg_send_incomplete,
                org.qinyan.rimoat.i18n.UiText.resource(
                    R.string.msg_mode_no_temperature,
                    org.qinyan.rimoat.i18n.UiText.Resource(R.string.control_fan)
                )
            ),
            acVm.operationError.value
        )

        val failingVm = tracked(RemoteControlViewModel("ac", initialProfile = profile(),
            acSignalEncoder = RecordingEncoder(), onTransmitSignal = { throw IllegalStateException() }))
        failingVm.increaseTemp()
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            org.qinyan.rimoat.i18n.UiText.resource(
                R.string.msg_send_incomplete,
                org.qinyan.rimoat.i18n.UiText.Resource(R.string.control_unknown_error)
            ),
            failingVm.operationError.value
        )
    }

    @Test fun saveLearnedButtonCompletesPersistenceAfterViewModelCleared() = runTest(dispatcher) {
        val dir = java.nio.file.Files.createTempDirectory("remote-save-learned-").toFile()
        val context = object : android.content.ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
            override fun getSystemService(name: String): Any? = null
        }
        val repoScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        try {
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            val button = RemoteButton("power", "电源", signalType = SignalType.NEC, necAddress = 0x10, necCommand = 0x20)
            val savedProfile = RemoteProfile("tv_save_clear", "客厅电视", category = DeviceCategory.TV, buttons = listOf(button))
            repo.saveRemote(savedProfile)

            val vm = tracked(RemoteControlViewModel(savedProfile.id, repository = repo, initialProfile = savedProfile))
            val learned = IrSignal.Raw(39500, intArrayOf(9000, 4500, 560, 1690))
            vm.startLearningButton(button)
            vm.saveLearnedButton(button, learned)
            // Leave screen immediately so ViewModel.onCleared() cancels viewModelScope while IO save is pending/running.
            stores.clear()

            withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    while (true) {
                        dispatcher.scheduler.advanceUntilIdle()
                        val updated = repo.getRemote(savedProfile.id)?.buttons?.single()
                        if (updated?.isLearned == true && updated.rawPattern == learned.patternMicros.toList()) break
                        delay(10)
                    }
                }
            }

            val persisted = repo.getRemote(savedProfile.id)!!.buttons.single()
            assertTrue(persisted.isLearned)
            assertEquals(SignalType.RAW, persisted.signalType)
            assertEquals(39500, persisted.frequencyHz)
            assertEquals(learned.patternMicros.toList(), persisted.rawPattern)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                repoScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
                repoRef?.close()
                dir.deleteRecursively()
            }
        }
    }

    @Test fun missingSignalEmitsLearnActionAndMissingAcEncoderEmitsReloadAction() {
        val emptyButton = RemoteButton("power", "电源")
        val remoteWithEmpty = RemoteProfile("tv_empty", "电视", category = DeviceCategory.TV, buttons = listOf(emptyButton))
        val tvVm = tracked(RemoteControlViewModel(remoteWithEmpty.id, initialProfile = remoteWithEmpty))
        tvVm.sendButton(emptyButton)
        val learnErr = tvVm.operationAppError.value
        assertNotNull(learnErr)
        assertEquals(UiText.Resource(R.string.msg_button_learn_first), learnErr!!.message)
        assertEquals(org.qinyan.rimoat.i18n.ErrorAction.Learn("power"), learnErr.action)
        assertTrue(tvVm.operationError.value !is UiText.Dynamic)
        tvVm.learnButtonById("power")
        assertEquals(emptyButton, tvVm.learningDialogButton.value)

        val acVm = tracked(RemoteControlViewModel("ac", initialProfile = profile(), acSignalEncoder = null))
        acVm.toggleAcPower()
        dispatcher.scheduler.advanceUntilIdle()
        val acErr = acVm.operationAppError.value
        assertNotNull(acErr)
        assertEquals(
            UiText.resource(R.string.msg_send_incomplete, UiText.Resource(R.string.msg_ac_state_library_unavailable)),
            acErr!!.message
        )
        assertEquals(org.qinyan.rimoat.i18n.ErrorAction.Reload, acErr.action)
        assertTrue(acVm.operationError.value !is UiText.Dynamic)
    }

    private fun isolatedTestContext(dir: File): ContextWrapper {
        val base = RuntimeEnvironment.getApplication()
        return object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getFilesDir() = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5_000, predicate: suspend () -> Boolean) {
        withContext(Dispatchers.Default) {
            withTimeout(timeoutMs) {
                while (!predicate()) {
                    dispatcher.scheduler.advanceUntilIdle()
                    delay(10)
                }
            }
        }
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun saveFailureAdvancesFrom26To27Then28AcrossExecutorPanelRepositoryAndWidget() = runBlocking {
        val dir = Files.createTempDirectory("ac-save-fail-advance-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        var repoRef: RemoteRepository? = null
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val encoder = RecordingEncoder()
            val repo = RemoteRepository(context, ioScope, acSignals = encoder).also { repoRef = it }
            repo.awaitLoaded()
            val initial = profile(AcSettings(temperature = 26, mode = AcMode.COOL))
            repo.saveRemote(initial)

            val journalFile = File(dir, "remote-commands.json")
            val journal = RemoteCommandJournal(journalFile)
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = encoder,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = initial.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(initial.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor
                )
            )
            fun currentWidgetSnapshot() = WidgetSnapshot(
                loaded = true,
                profiles = repo.remotes.value,
                records = journal.records.value,
                simulated = false,
                pendingAcSaves = executor.pendingAcSaves.value,
                profileVersions = repo.instanceVersions.value
            )

            // 1) 26°C -> 27°C: make the first persistence write fail after physical transmission.
            var remainingWriteFailures = 1
            repo.beforeWriteForTest = {
                if (remainingWriteFailures > 0) {
                    remainingWriteFailures -= 1
                    throw IOException("Simulated disk write failure")
                }
            }
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }

            assertEquals(listOf(27), encoder.requests.map { it.first.temperature })
            assertEquals(1, irHardware.transmitCount)
            assertEquals(27, vm.acState.value.temperature)
            assertTrue(vm.hasPendingAcSave.value)
            assertEquals(ErrorAction.Retry, vm.operationAppError.value?.action)
            assertEquals(26, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(27, widgetAcSettings(repo.getRemote(initial.id)!!, currentWidgetSnapshot()).temperature)

            // 2) Next Temp Up must advance from sent 27°C to 28°C (not repeat 27°C from stale 26°C in repository).
            vm.increaseTemp()
            awaitCondition {
                !vm.isTransmitting.value &&
                    irHardware.transmitCount == 2 &&
                    repo.getRemote(initial.id)?.acSettings?.temperature == 28
            }

            assertEquals(listOf(27, 28), encoder.requests.map { it.first.temperature })
            assertEquals(2, irHardware.transmitCount)
            assertEquals(28, vm.acState.value.temperature)
            assertFalse(vm.hasPendingAcSave.value)
            assertNull(vm.operationAppError.value)
            assertEquals(28, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(28, widgetAcSettings(repo.getRemote(initial.id)!!, currentWidgetSnapshot()).temperature)

            // Verify cold persistence in Room SQLite remains 28°C.
            val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var coldRepo: RemoteRepository? = null
            try {
                coldRepo = RemoteRepository(context, coldScope, acSignals = encoder)
                coldRepo.awaitLoaded()
                assertEquals(28, coldRepo.getRemote(initial.id)!!.acSettings.temperature)
            } finally {
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo?.close()
            }
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun retryPersistsWithoutRetransmittingHandlesRepeatedTapsAndNeverOverwritesNewerSuccess() = runBlocking {
        val dir = Files.createTempDirectory("ac-retry-isolation-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        var repoRef: RemoteRepository? = null
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val encoder = RecordingEncoder()
            val repo = RemoteRepository(context, ioScope, acSignals = encoder).also { repoRef = it }
            repo.awaitLoaded()
            val initial = profile(AcSettings(temperature = 26, mode = AcMode.COOL))
            repo.saveRemote(initial)

            val journal = RemoteCommandJournal(File(dir, "remote-commands.json"))
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = encoder,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = initial.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(initial.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor
                )
            )

            // Both 26->27 and 27->28 fail persistence, then repeated retry taps persist 28°C once with 0 extra sends.
            var failWrites = true
            val writeAttempts = AtomicInteger(0)
            repo.beforeWriteForTest = {
                writeAttempts.incrementAndGet()
                if (failWrites) throw IOException("Storage unavailable")
            }
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }
            val firstSeq = checkNotNull(executor.pendingAcSaves.value[initial.id]).sequence

            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 2 }
            val secondSeq = checkNotNull(executor.pendingAcSaves.value[initial.id]).sequence
            assertTrue(secondSeq > firstSeq)
            assertEquals(28, vm.acState.value.temperature)
            assertEquals(26, repo.getRemote(initial.id)!!.acSettings.temperature)

            // Stale retry token from 27°C must not overwrite pending 28°C.
            failWrites = false
            writeAttempts.set(0)
            assertFalse(executor.retryPendingAcSave(initial.id, expectedSequence = firstSeq))
            assertEquals(0, writeAttempts.get())
            assertEquals(26, repo.getRemote(initial.id)!!.acSettings.temperature)

            // Repeated retry clicks persist 28°C once and never emit IR.
            vm.retrySaveAcSettings()
            vm.retrySaveAcSettings()
            vm.retrySaveAcSettings()
            awaitCondition { !vm.hasPendingAcSave.value && repo.getRemote(initial.id)?.acSettings?.temperature == 28 }

            assertEquals(2, irHardware.transmitCount)
            assertEquals(1, writeAttempts.get())
            assertEquals(28, vm.acState.value.temperature)
            assertEquals(28, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertNull(vm.operationAppError.value)

            // Subsequent successful command 28->29°C cannot be rolled back by a stale retry of sequence 2.
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 3 }
            assertEquals(29, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertFalse(executor.retryPendingAcSave(initial.id, expectedSequence = secondSeq))
            vm.retrySaveAcSettings()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(3, irHardware.transmitCount)
            assertEquals(29, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(29, vm.acState.value.temperature)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun hardwareFailureJournalOnlyFailureAndMockSwitchKeepRealAndSimulatedStatesIsolated() = runBlocking {
        val dir = Files.createTempDirectory("ac-failure-modes-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        var repoRef: RemoteRepository? = null
        try {
            manager.refreshHardware()
            manager.mockTransmitter.simulateDelayMs = 0
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val encoder = RecordingEncoder()
            val repo = RemoteRepository(context, ioScope, acSignals = encoder).also { repoRef = it }
            repo.awaitLoaded()
            val initial = profile(AcSettings(temperature = 26, mode = AcMode.COOL))
            repo.saveRemote(initial)

            val journalFile = File(dir, "journal-dir/remote-commands.json").apply { parentFile?.mkdirs() }
            val journal = RemoteCommandJournal(journalFile)
            journal.load()
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = encoder,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = initial.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(initial.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor
                )
            )

            // 1) Hardware transmission failure must not advance state or create pending save.
            irHardware.transmitFailure = IllegalStateException("Emitter hardware fault")
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && vm.operationError.value != null }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(26, vm.acState.value.temperature)
            assertEquals(26, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertFalse(vm.hasPendingAcSave.value)
            assertNull(journal.records.value[initial.id])
            vm.clearOperationError()
            irHardware.transmitFailure = null

            // 2) Journal-only write failure: physical send + repository save succeed, surfaces record warning without Retry.
            assertTrue(journalFile.delete() || !journalFile.exists())
            assertTrue(journalFile.mkdir()) // Directory blocks journal file write while Room SQLite remains writable.
            vm.increaseTemp()
            awaitCondition {
                !vm.isTransmitting.value &&
                    irHardware.transmitCount == 1 &&
                    repo.getRemote(initial.id)?.acSettings?.temperature == 27
            }
            assertEquals(27, vm.acState.value.temperature)
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertFalse(vm.hasPendingAcSave.value)
            assertEquals(UiText.Resource(R.string.msg_sent_record_failed), vm.operationError.value)
            assertNull(vm.operationAppError.value?.action)
            assertTrue(journalFile.delete())
            vm.clearOperationError()

            // 3) Pending real save (27->28°C) survives switching to MOCK simulation (28->29°C) and back to BUILT_IN.
            var failDb = true
            repo.beforeWriteForTest = { if (failDb) throw IOException("DB locked") }
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 2 }
            assertEquals(28, vm.acState.value.temperature)
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertTrue(vm.hasPendingAcSave.value)

            manager.setForceMockMode(true)
            awaitCondition { vm.isDemonstrating.value }
            assertEquals(28, vm.acState.value.temperature)
            vm.increaseTemp() // Simulated 28 -> 29°C
            awaitCondition { !vm.isTransmitting.value && vm.acState.value.temperature == 29 }
            assertEquals(2, irHardware.transmitCount) // Zero physical IR emitted in MOCK mode
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)

            manager.setForceMockMode(false)
            awaitCondition { !vm.isDemonstrating.value && vm.acState.value.temperature == 28 }
            assertTrue(vm.hasPendingAcSave.value)

            failDb = false
            vm.retrySaveAcSettings()
            awaitCondition { !vm.hasPendingAcSave.value && repo.getRemote(initial.id)?.acSettings?.temperature == 28 }
            assertEquals(2, irHardware.transmitCount)
            assertEquals(28, vm.acState.value.temperature)
            assertEquals(28, repo.getRemote(initial.id)!!.acSettings.temperature)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun deleteImportReplacementAndColdProcessUncertainStateValidateIdentityAndNeverAutoTransmit() = runBlocking {
        val dir = Files.createTempDirectory("ac-identity-recreate-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        var repoRef: RemoteRepository? = null
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val encoder = RecordingEncoder()
            val repo = RemoteRepository(context, ioScope, acSignals = encoder).also { repoRef = it }
            repo.awaitLoaded()
            val initial = profile(AcSettings(temperature = 26, mode = AcMode.COOL))
            repo.saveRemote(initial)

            val journalFile = File(dir, "remote-commands.json")
            val journal = RemoteCommandJournal(journalFile)
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = encoder,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = initial.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(initial.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor
                )
            )

            // 1) Import replacement invalidates pending save even if imported remote also carries 26°C.
            var failDb = true
            repo.beforeWriteForTest = { if (failDb) throw IOException("DB write failed") }
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }
            val preImportSeq = checkNotNull(executor.pendingAcSaves.value[initial.id]).sequence
            assertEquals(27, vm.acState.value.temperature)

            failDb = false
            val importedReplacement = initial.copy(
                name = "导入空调",
                acSettings = AcSettings(temperature = 24, mode = AcMode.HEAT)
            )
            repo.importBackup(
                RemoteBackup(remotes = listOf(importedReplacement)),
                mapOf(initial.id to ConflictChoice.OVERWRITE)
            )
            awaitCondition { !vm.hasPendingAcSave.value && vm.acState.value.temperature == 24 }
            assertFalse(executor.retryPendingAcSave(initial.id, expectedSequence = preImportSeq))
            vm.retrySaveAcSettings()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(24, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(AcMode.HEAT, repo.getRemote(initial.id)!!.acSettings.mode)

            // 2) Delete + restore invalidates pending save and rejects stale retry against restored version.
            failDb = true
            vm.increaseTemp() // 24 -> 25°C sent, DB fails
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 2 }
            val preDeleteSeq = checkNotNull(executor.pendingAcSaves.value[initial.id]).sequence
            assertEquals(25, vm.acState.value.temperature)

            failDb = false
            assertTrue(repo.deleteRemote(initial.id))
            awaitCondition { !vm.hasPendingAcSave.value && repo.getRemote(initial.id) == null }
            repo.restoreDeleted(initial.id)
            awaitCondition { repo.getRemote(initial.id) != null && vm.acState.value.temperature == 24 }
            assertFalse(executor.retryPendingAcSave(initial.id, expectedSequence = preDeleteSeq))
            assertEquals(24, repo.getRemote(initial.id)!!.acSettings.temperature)

            // 3) Simulate process crash while transmission outcome / post-send persistence was left uncertain on disk.
            val currentRestored = checkNotNull(repo.getRemote(initial.id))
            journal.record(
                initial.id,
                RemoteCommandRecord(
                    label = AcAction.TEMP_UP.label,
                    sentAt = System.currentTimeMillis(),
                    acStateUncertain = true,
                    uncertainAcBaseStamp = RemoteAcBaseStamp.from(currentRestored)
                )
            )
            clearViewModelsAndAwait(stores, dispatcher)
            repo.close()
            repoRef = null

            val coldTxCountBeforeRestart = irHardware.transmitCount
            val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var coldRepo: RemoteRepository? = null
            try {
                val repo2 = RemoteRepository(context, coldScope, acSignals = encoder).also { coldRepo = it }
                repo2.awaitLoaded()
                val journal2 = RemoteCommandJournal(journalFile)
                journal2.load()
                val executor2 = RemoteCommandExecutor.create(
                    repository = repo2,
                    encoder = encoder,
                    transmitterManager = manager,
                    journal = journal2,
                    invalidationScope = coldScope
                )
                val vm2 = tracked(
                    RemoteControlViewModel(
                        remoteId = initial.id,
                        repository = repo2,
                        transmitterManager = manager,
                        initialProfile = repo2.getRemote(initial.id),
                        acSignalEncoder = encoder,
                        commandExecutor = executor2
                    )
                )
                vm2.onVisible()
                awaitCondition { vm2.isAcStatePendingConfirmation.value }

                val coldWidgetSnapshot = WidgetSnapshot(
                    loaded = true,
                    profiles = repo2.remotes.value,
                    records = journal2.records.value,
                    simulated = false,
                    pendingAcSaves = executor2.pendingAcSaves.value,
                    profileVersions = repo2.instanceVersions.value
                )
                // Must explicitly mark state pending confirmation on both panel and widget, with ZERO auto-transmission.
                assertEquals(coldTxCountBeforeRestart, irHardware.transmitCount)
                assertTrue(vm2.isAcStatePendingConfirmation.value)
                assertTrue(widgetAcPendingConfirmation(repo2.getRemote(initial.id)!!, coldWidgetSnapshot))

                // User explicitly triggers a command -> sends once, persists, and clears pending confirmation.
                vm2.increaseTemp()
                awaitCondition {
                    !vm2.isTransmitting.value &&
                        !vm2.isAcStatePendingConfirmation.value &&
                        repo2.getRemote(initial.id)?.acSettings?.temperature == 25
                }
                assertEquals(coldTxCountBeforeRestart + 1, irHardware.transmitCount)
                assertFalse(vm2.isAcStatePendingConfirmation.value)
                assertFalse(
                    widgetAcPendingConfirmation(
                        repo2.getRemote(initial.id)!!,
                        coldWidgetSnapshot.copy(
                            profiles = repo2.remotes.value,
                            records = journal2.records.value
                        )
                    )
                )
            } finally {
                clearViewModelsAndAwait(stores, dispatcher)
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo?.close()
            }
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun provenanceStaticButtonIsolationLocalCalibrationAndProtocol670ActiveSendOrder() = runBlocking {
        val dir = Files.createTempDirectory("ac-provenance-p670-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        val signalStore = AcSignalStore(RuntimeEnvironment.getApplication())
        var repoRef: RemoteRepository? = null
        var clockMs = 1_794_175_200_000L // 2026-11-08T22:00:00Z
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val repo = RemoteRepository(context, ioScope, acSignals = signalStore).also { repoRef = it }
            repo.awaitLoaded()
            val staticExtraButton = RemoteButton(
                id = "learned_extra_light",
                label = "灯光",
                signalType = SignalType.RAW,
                frequencyHz = 38_000,
                rawPattern = listOf(9000, 4500, 560, 1690),
                isLearned = true
            )
            val initial = RemoteProfile(
                id = "ac_p670",
                name = "客厅空调",
                category = DeviceCategory.AC,
                sourceRemoteId = "R_air_58_1",
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO),
                buttons = listOf(staticExtraButton)
            )
            repo.saveRemote(initial)

            val journalFile = File(dir, "remote-commands.json")
            val journal = RemoteCommandJournal(journalFile)
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = signalStore,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope,
                nowMillis = { clockMs }
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = initial.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(initial.id),
                    acSignalEncoder = signalStore,
                    commandExecutor = executor,
                    timerNowMillis = { clockMs }
                )
            )
            awaitCondition { AcAction.POWER_ON in vm.protocolDeclaredAcActions.value }

            // 1. Initial default: no real send record, no timestamp.
            assertEquals(AcSettingProvenance.INITIAL_DEFAULT, vm.resolvedAcState.value.provenance)
            assertNull(vm.resolvedAcState.value.lastRealSend)
            assertEquals(0L, repo.getRemote(initial.id)!!.lastSentAt)

            // 2. Pressing an unrelated learned static button must NEVER become the AC setting's real-send time.
            val tStaticBefore = clockMs + 60_000L
            clockMs = tStaticBefore
            vm.sendButton(staticExtraButton)
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }
            assertEquals(tStaticBefore, journal.records.value[initial.id]?.sentAt)
            assertEquals(staticExtraButton.id, journal.records.value[initial.id]?.buttonId)
            assertEquals(AcSettingProvenance.INITIAL_DEFAULT, vm.resolvedAcState.value.provenance)
            assertNull(vm.resolvedAcState.value.lastRealSend)
            assertEquals(0L, repo.getRemote(initial.id)!!.lastSentAt)

            // 3. Real stateful AC send records authoritative REAL_SENT provenance + timestamp.
            val tRealSend = clockMs + 120_000L
            clockMs = tRealSend
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 2 }
            assertEquals(AcSettingProvenance.REAL_SENT, vm.resolvedAcState.value.provenance)
            assertEquals(tRealSend, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertEquals(27, vm.resolvedAcState.value.lastRealSend?.settings?.temperature)
            assertEquals(tRealSend, vm.resolvedAcState.value.lastRealSend?.sentAtEpochMs)
            assertEquals(tRealSend, repo.getRemote(initial.id)!!.lastSentAt)

            // 4. Subsequent unrelated static button press must NOT overwrite the AC real-send timestamp.
            val tStaticAfter = clockMs + 120_000L
            clockMs = tStaticAfter
            vm.sendButton(staticExtraButton)
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 3 }
            assertEquals(tStaticAfter, journal.records.value[initial.id]?.sentAt)
            assertEquals(AcSettingProvenance.REAL_SENT, vm.resolvedAcState.value.provenance)
            assertEquals(tRealSend, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertEquals(tRealSend, vm.resolvedAcState.value.lastRealSend?.sentAtEpochMs)

            // 5. Simulate OEM remote changing AC to 22°C -> local calibration emits ZERO IR and never fabricates lastSentAt.
            val tCalibrate = clockMs + 180_000L
            clockMs = tCalibrate
            val calibratedTarget = vm.acState.value.copy(temperature = 22, powerOn = true, mode = AcMode.COOL)
            vm.calibrateAcSettingsLocally(calibratedTarget)
            awaitCondition { !vm.isCalibratingAc.value && vm.acState.value.temperature == 22 }
            assertEquals(3, irHardware.transmitCount)
            assertEquals(AcSettingProvenance.LOCALLY_CALIBRATED, vm.resolvedAcState.value.provenance)
            assertEquals(tCalibrate, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertEquals(AcSettingOrigin.LOCAL_CALIBRATION, repo.getRemote(initial.id)!!.acSettings.settingOrigin)
            assertEquals(tRealSend, repo.getRemote(initial.id)!!.lastSentAt)
            // Prior real send (27°C at tRealSend) remains distinguishable from locally calibrated 22°C.
            assertEquals(27, vm.resolvedAcState.value.lastRealSend?.settings?.temperature)
            assertEquals(tRealSend, vm.resolvedAcState.value.lastRealSend?.sentAtEpochMs)

            // 6. Cold restart preserves LOCALLY_CALIBRATED + prior real-send reference with ZERO emissions.
            clearViewModelsAndAwait(stores, dispatcher)
            repo.close()
            repoRef = null

            val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var coldRepo: RemoteRepository? = null
            try {
                val repo2 = RemoteRepository(context, coldScope, acSignals = signalStore).also { coldRepo = it }
                repo2.awaitLoaded()
                val journal2 = RemoteCommandJournal(journalFile)
                journal2.load()
                val executor2 = RemoteCommandExecutor.create(
                    repository = repo2,
                    encoder = signalStore,
                    transmitterManager = manager,
                    journal = journal2,
                    invalidationScope = coldScope,
                    nowMillis = { clockMs }
                )
                val vm2 = tracked(
                    RemoteControlViewModel(
                        remoteId = initial.id,
                        repository = repo2,
                        transmitterManager = manager,
                        initialProfile = repo2.getRemote(initial.id),
                        acSignalEncoder = signalStore,
                        commandExecutor = executor2,
                        timerNowMillis = { clockMs }
                    )
                )
                awaitCondition { AcAction.POWER_ON in vm2.protocolDeclaredAcActions.value }
                assertEquals(3, irHardware.transmitCount)
                assertEquals(AcSettingProvenance.LOCALLY_CALIBRATED, vm2.resolvedAcState.value.provenance)
                assertEquals(22, vm2.acState.value.temperature)
                assertEquals(27, vm2.resolvedAcState.value.lastRealSend?.settings?.temperature)
                assertEquals(tRealSend, vm2.resolvedAcState.value.lastRealSend?.sentAtEpochMs)

                // 7. User actively sends target setting (23°C, COOL, HIGH, powerOn=true) -> 1 command submission,
                // Protocol 670 dual-frame order [POWER_ON wake, TEMP_UP restore].
                val tActiveSend = clockMs + 180_000L
                clockMs = tActiveSend
                val targetSettings = vm2.acState.value.copy(
                    powerOn = true,
                    temperature = 23,
                    mode = AcMode.COOL,
                    fanSpeed = AcFanSpeed.HIGH
                )
                val expectedDualFrames = signalStore.encode(
                    670,
                    targetSettings.copy(counter = vm2.acState.value.counter).forProtocolEncoding(AcAction.POWER_ON),
                    AcAction.POWER_ON
                )
                assertEquals(2, expectedDualFrames.size)
                val countBeforeActive = irHardware.transmitCount
                vm2.sendAcTargetSettings(targetSettings)
                awaitCondition { !vm2.isTransmitting.value && irHardware.transmitCount == countBeforeActive + 2 }
                assertEquals(countBeforeActive + 2, irHardware.transmitCount)
                assertArrayEquals(
                    BuiltInIrTransmitter.sanitizeAndValidate(expectedDualFrames[0].frequencyHz, expectedDualFrames[0].patternMicros).getOrThrow().second,
                    irHardware.transmittedPatterns[countBeforeActive]
                )
                assertArrayEquals(
                    BuiltInIrTransmitter.sanitizeAndValidate(expectedDualFrames[1].frequencyHz, expectedDualFrames[1].patternMicros).getOrThrow().second,
                    irHardware.transmittedPatterns[countBeforeActive + 1]
                )
                assertEquals(AcSettingProvenance.REAL_SENT, vm2.resolvedAcState.value.provenance)
                assertEquals(23, vm2.acState.value.temperature)
                assertEquals(AcFanSpeed.HIGH, vm2.acState.value.fanSpeed)
                assertEquals(tActiveSend, vm2.resolvedAcState.value.provenanceTimestampEpochMs)
                assertEquals(tActiveSend, repo2.getRemote(initial.id)!!.lastSentAt)

                // 8. Explicit Power Off (1 frame) and Explicit Power On (2 ordered frames) follow Protocol 670.
                val tOff = clockMs + 60_000L
                clockMs = tOff
                val countBeforeOff = irHardware.transmitCount
                vm2.sendExplicitAcPower(powerOn = false)
                awaitCondition { !vm2.isTransmitting.value && irHardware.transmitCount == countBeforeOff + 1 }
                assertFalse(vm2.acState.value.powerOn)
                assertEquals(AcSettingProvenance.REAL_SENT, vm2.resolvedAcState.value.provenance)
                assertEquals(tOff, repo2.getRemote(initial.id)!!.lastSentAt)

                val tOn = clockMs + 60_000L
                clockMs = tOn
                val countBeforeOn = irHardware.transmitCount
                val expectedPowerOnFrames = signalStore.encode(
                    670,
                    vm2.acState.value.copy(powerOn = true).forProtocolEncoding(AcAction.POWER_ON),
                    AcAction.POWER_ON
                )
                vm2.sendExplicitAcPower(powerOn = true)
                awaitCondition { !vm2.isTransmitting.value && irHardware.transmitCount == countBeforeOn + 2 }
                assertTrue(vm2.acState.value.powerOn)
                assertArrayEquals(
                    BuiltInIrTransmitter.sanitizeAndValidate(expectedPowerOnFrames[0].frequencyHz, expectedPowerOnFrames[0].patternMicros).getOrThrow().second,
                    irHardware.transmittedPatterns[countBeforeOn]
                )
                assertArrayEquals(
                    BuiltInIrTransmitter.sanitizeAndValidate(expectedPowerOnFrames[1].frequencyHz, expectedPowerOnFrames[1].patternMicros).getOrThrow().second,
                    irHardware.transmittedPatterns[countBeforeOn + 1]
                )
                assertEquals(tOn, repo2.getRemote(initial.id)!!.lastSentAt)
            } finally {
                clearViewModelsAndAwait(stores, dispatcher)
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                coldRepo?.close()
            }
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                signalStore.closeDatabaseForTest()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun failedSendChannelSwitchRestoreAndStaticAcNeverFabricateResponseOrSendTime() = runBlocking {
        val dir = Files.createTempDirectory("ac-provenance-guards-").toFile()
        val context = isolatedTestContext(dir)
        val consumerIr = checkNotNull(context.getSystemService(ConsumerIrManager::class.java))
        val irHardware = Shadow.extract<FakeConsumerIrManager>(consumerIr).apply {
            resetTransmissions()
            hasEmitter = true
        }
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(context, ioScope)
        var repoRef: RemoteRepository? = null
        var clockMs = 1_794_175_200_000L
        try {
            manager.refreshHardware()
            manager.mockTransmitter.simulateDelayMs = 0
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val encoder = RecordingEncoder()
            val repo = RemoteRepository(context, ioScope, acSignals = encoder).also { repoRef = it }
            repo.awaitLoaded()

            val acProfile = profile(AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL))
            val staticProfile = RemoteProfile(
                id = "static_ac",
                name = "学习空调",
                category = DeviceCategory.AC,
                useStaticAcButtons = true,
                buttons = listOf(
                    RemoteButton(
                        id = "static_power",
                        label = "电源",
                        key = ButtonKey.POWER,
                        acAction = AcAction.POWER_ON,
                        rawPattern = listOf(9000, 4500, 560, 560),
                        isLearned = true
                    )
                )
            )
            repo.saveRemote(acProfile)
            repo.saveRemote(staticProfile)

            val journal = RemoteCommandJournal(File(dir, "remote-commands.json"))
            val executor = RemoteCommandExecutor.create(
                repository = repo,
                encoder = encoder,
                transmitterManager = manager,
                journal = journal,
                invalidationScope = ioScope,
                nowMillis = { clockMs }
            )
            val vm = tracked(
                RemoteControlViewModel(
                    remoteId = acProfile.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(acProfile.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor,
                    timerNowMillis = { clockMs }
                )
            )

            // 1. Local calibration on an unsent remote keeps lastSentAt == 0 and lastRealSend == null.
            val tCal = clockMs + 60_000L
            clockMs = tCal
            vm.calibrateAcSettingsLocally(AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL))
            awaitCondition { !vm.isCalibratingAc.value && vm.acState.value.temperature == 24 }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(AcSettingProvenance.LOCALLY_CALIBRATED, vm.resolvedAcState.value.provenance)
            assertEquals(tCal, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertNull(vm.resolvedAcState.value.lastRealSend)
            assertEquals(0L, repo.getRemote(acProfile.id)!!.lastSentAt)

            // 2. Failed hardware send never fabricates response, timestamp, or state change.
            clockMs += 60_000L
            irHardware.transmitFailure = IllegalStateException("IR busy")
            vm.sendAcTargetSettings(AcSettings(powerOn = true, temperature = 21, mode = AcMode.COOL))
            awaitCondition { !vm.isTransmitting.value && vm.acSyncNotice.value != null }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(24, vm.acState.value.temperature)
            assertEquals(AcSettingProvenance.LOCALLY_CALIBRATED, vm.resolvedAcState.value.provenance)
            assertNull(vm.resolvedAcState.value.lastRealSend)
            assertEquals(0L, repo.getRemote(acProfile.id)!!.lastSentAt)
            irHardware.transmitFailure = null
            vm.clearAcSyncNotice()

            // 3. Channel switch to MOCK and simulated send never overwrite calibrated real state or lastSentAt.
            manager.setForceMockMode(true)
            awaitCondition { vm.isDemonstrating.value }
            clockMs += 60_000L
            vm.sendAcTargetSettings(AcSettings(powerOn = true, temperature = 20, mode = AcMode.COOL))
            awaitCondition { !vm.isTransmitting.value && vm.acState.value.temperature == 20 }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(AcSettingProvenance.SIMULATED, vm.resolvedAcState.value.provenance)
            assertTrue(vm.resolvedAcState.value.hasSimulatedChanges)
            assertNull(vm.resolvedAcState.value.lastRealSend)
            assertEquals(24, repo.getRemote(acProfile.id)!!.acSettings.temperature)
            assertEquals(0L, repo.getRemote(acProfile.id)!!.lastSentAt)

            // Switching back to BUILT_IN restores calibrated 24°C with 0 IR emissions.
            manager.setForceMockMode(false)
            awaitCondition { !vm.isDemonstrating.value && vm.acState.value.temperature == 24 }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(AcSettingProvenance.LOCALLY_CALIBRATED, vm.resolvedAcState.value.provenance)
            assertNull(vm.resolvedAcState.value.lastRealSend)

            // 4. Real send succeeds physically but DB write fails -> SENT_PENDING_SAVE; retry saves with original time.
            val tSentPending = clockMs + 60_000L
            clockMs = tSentPending
            var failDb = true
            repo.beforeWriteForTest = { if (failDb) throw IOException("Disk full") }
            vm.sendAcTargetSettings(AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL))
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }
            assertEquals(AcSettingProvenance.SENT_PENDING_SAVE, vm.resolvedAcState.value.provenance)
            assertEquals(tSentPending, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertTrue(vm.hasPendingAcSave.value)

            clockMs = tSentPending + 300_000L
            failDb = false
            vm.retrySaveAcSettings()
            awaitCondition { !vm.hasPendingAcSave.value && repo.getRemote(acProfile.id)?.acSettings?.temperature == 25 }
            assertEquals(1, irHardware.transmitCount)
            assertEquals(AcSettingProvenance.REAL_SENT, vm.resolvedAcState.value.provenance)
            assertEquals(tSentPending, vm.resolvedAcState.value.provenanceTimestampEpochMs)
            assertEquals(tSentPending, repo.getRemote(acProfile.id)!!.lastSentAt)

            // 5. Delete + restore from trash emits 0 IR and never fabricates a newer send timestamp.
            clockMs += 600_000L
            assertTrue(repo.deleteRemote(acProfile.id))
            awaitCondition { repo.getRemote(acProfile.id) == null }
            repo.restoreDeleted(acProfile.id)
            awaitCondition { repo.getRemote(acProfile.id) != null }
            assertEquals(1, irHardware.transmitCount)
            assertEquals(tSentPending, repo.getRemote(acProfile.id)!!.lastSentAt)
            assertEquals(tSentPending, vm.resolvedAcState.value.provenanceTimestampEpochMs)

            // 6. Static learned-button AC remote rejects stateful calibration and emits 0 IR.
            val staticVm = tracked(
                RemoteControlViewModel(
                    remoteId = staticProfile.id,
                    repository = repo,
                    transmitterManager = manager,
                    initialProfile = repo.getRemote(staticProfile.id),
                    acSignalEncoder = encoder,
                    commandExecutor = executor,
                    timerNowMillis = { clockMs }
                )
            )
            staticVm.sendButton(staticProfile.buttons.single())
            awaitCondition { !staticVm.isTransmitting.value && irHardware.transmitCount == 2 }
            assertNull(staticVm.resolvedAcState.value.lastRealSend)
            assertEquals(0L, repo.getRemote(staticProfile.id)!!.lastSentAt)

            staticVm.calibrateAcSettingsLocally(AcSettings(powerOn = true, temperature = 22))
            awaitCondition { !staticVm.isCalibratingAc.value && staticVm.acSyncNotice.value != null }
            assertEquals(2, irHardware.transmitCount)
            assertEquals(0L, repo.getRemote(staticProfile.id)!!.lastSentAt)
            assertNull(staticVm.resolvedAcState.value.lastRealSend)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(stores, dispatcher)
                manager.release()
                ioScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                irHardware.resetTransmissions()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun explicitPowerAndSupportedModesFollowProtocolDeclaredCapabilities() = runBlocking {
        val restrictedEncoder = object : AcSignalEncoder {
            val requests = mutableListOf<Pair<AcSettings, AcAction>>()
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = listOf(AcMode.COOL, AcMode.FAN)
            override suspend fun availableActions(protocol: Int) = setOf(
                AcAction.POWER_ON,
                AcAction.TEMP_UP,
                AcAction.TEMP_DOWN,
                AcAction.MODE,
                AcAction.FAN
            )
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
                requests += settings to action
                return listOf(IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560, 560)))
            }
        }
        val vm = tracked(
            RemoteControlViewModel(
                remoteId = "ac",
                initialProfile = profile(),
                acSignalEncoder = restrictedEncoder
            )
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(AcMode.COOL, AcMode.FAN), vm.supportedAcModes.value)
        assertTrue(AcAction.POWER_ON in vm.protocolDeclaredAcActions.value)
        assertFalse(AcAction.POWER_OFF in vm.protocolDeclaredAcActions.value)

        // Unsupported explicit POWER_OFF emits zero IR and surfaces a notice without mutating state.
        vm.sendExplicitAcPower(powerOn = false)
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(restrictedEncoder.requests.isEmpty())
        assertTrue(vm.acState.value.powerOn)
        assertNotNull(vm.acSyncNotice.value)

        // Supported explicit POWER_ON submits exactly 1 command.
        vm.sendExplicitAcPower(powerOn = true)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, restrictedEncoder.requests.size)
        assertEquals(AcAction.POWER_ON, restrictedEncoder.requests.single().second)
    }

}
