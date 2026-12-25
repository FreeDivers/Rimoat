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
import org.qinyan.rimoat.ui.viewmodel.FavoriteChannelSaveResult
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.widget.WidgetSnapshot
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
    fun physicalAcSendPersistsDirectlyAndIsolatesSimulationAndFailures() = runBlocking {
        val dir = Files.createTempDirectory("ac-direct-persist-").toFile()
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
            fun currentWidgetSnapshot(simulated: Boolean = false) = WidgetSnapshot(
                loaded = true,
                profiles = repo.remotes.value,
                records = journal.records.value,
                simulated = simulated,
                profileVersions = repo.instanceVersions.value
            )

            // 1) Hardware transmission failure must not advance state.
            irHardware.transmitFailure = IllegalStateException("Emitter hardware fault")
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && vm.operationError.value != null }
            assertEquals(0, irHardware.transmitCount)
            assertEquals(26, vm.acState.value.temperature)
            assertEquals(26, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertNull(journal.records.value[initial.id])
            vm.clearOperationError()
            irHardware.transmitFailure = null

            // 2) Journal-only write failure: physical send + repository save succeed, surfaces record warning.
            assertTrue(journalFile.delete() || !journalFile.exists())
            assertTrue(journalFile.mkdir())
            vm.increaseTemp()
            awaitCondition {
                !vm.isTransmitting.value &&
                    irHardware.transmitCount == 1 &&
                    repo.getRemote(initial.id)?.acSettings?.temperature == 27
            }
            assertEquals(27, vm.acState.value.temperature)
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(27, widgetAcSettings(repo.getRemote(initial.id)!!, currentWidgetSnapshot()).temperature)
            assertEquals(UiText.Resource(R.string.msg_sent_record_failed), vm.operationError.value)
            assertNull(vm.operationAppError.value?.action)
            assertTrue(journalFile.delete())
            vm.clearOperationError()

            // 3) DB write failure surfaces warning without fabricating persisted settings.
            var failDb = true
            repo.beforeWriteForTest = { if (failDb) throw IOException("DB locked") }
            vm.increaseTemp()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 2 }
            assertEquals(UiText.Resource(R.string.msg_sent_settings_failed), vm.operationError.value)
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(27, vm.acState.value.temperature)
            failDb = false
            vm.clearOperationError()

            // 4) Simulation mode uses in-memory demoSettings without mutating saved 27°C or emitting physical IR.
            manager.setForceMockMode(true)
            awaitCondition { vm.isDemonstrating.value }
            vm.increaseTemp() // Simulated 27 -> 28°C
            awaitCondition { !vm.isTransmitting.value && vm.acState.value.temperature == 28 }
            assertEquals(2, irHardware.transmitCount)
            assertEquals(27, repo.getRemote(initial.id)!!.acSettings.temperature)
            assertEquals(28, widgetAcSettings(repo.getRemote(initial.id)!!, currentWidgetSnapshot(simulated = true)).temperature)

            // Switching back to physical channel restores persisted 27°C.
            manager.setForceMockMode(false)
            awaitCondition { !vm.isDemonstrating.value && vm.acState.value.temperature == 27 }
            assertEquals(27, widgetAcSettings(repo.getRemote(initial.id)!!, currentWidgetSnapshot(simulated = false)).temperature)

            // 5) Import replacement and delete/restore reload cleanly with zero auto-transmission.
            val importedReplacement = initial.copy(
                name = "导入空调",
                acSettings = AcSettings(temperature = 24, mode = AcMode.HEAT)
            )
            repo.importBackup(
                RemoteBackup(remotes = listOf(importedReplacement)),
                mapOf(initial.id to ConflictChoice.OVERWRITE)
            )
            awaitCondition { vm.acState.value.temperature == 24 && vm.acState.value.mode == AcMode.HEAT }
            assertTrue(repo.deleteRemote(initial.id))
            awaitCondition { repo.getRemote(initial.id) == null }
            repo.restoreDeleted(initial.id)
            awaitCondition { repo.getRemote(initial.id) != null && vm.acState.value.temperature == 24 }
            assertEquals(2, irHardware.transmitCount)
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
    fun protocol670PowerToggleEmitsOrderedSingleAndDualFrames() = runBlocking {
        val dir = Files.createTempDirectory("ac-p670-frames-").toFile()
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
        val clockMs = 1_794_175_200_000L
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.BUILT_IN)
            val repo = RemoteRepository(context, ioScope, acSignals = signalStore).also { repoRef = it }
            repo.awaitLoaded()
            val initial = RemoteProfile(
                id = "ac_p670",
                name = "客厅空调",
                category = DeviceCategory.AC,
                sourceRemoteId = "R_air_58_1",
                acProtocolId = 670,
                acSettings = AcSettings(powerOn = true, temperature = 23, mode = AcMode.COOL, fanSpeed = AcFanSpeed.HIGH)
            )
            repo.saveRemote(initial)

            val journal = RemoteCommandJournal(File(dir, "remote-commands.json"))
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

            // Power Off emits 1 frame.
            vm.toggleAcPower()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == 1 }
            assertFalse(vm.acState.value.powerOn)
            assertFalse(repo.getRemote(initial.id)!!.acSettings.powerOn)

            // Power On emits 2 ordered frames (wake + state restore).
            val countBeforeOn = irHardware.transmitCount
            val expectedPowerOnFrames = signalStore.encode(
                670,
                vm.acState.value.copy(powerOn = true).forProtocolEncoding(AcAction.POWER_ON),
                AcAction.POWER_ON
            )
            assertEquals(2, expectedPowerOnFrames.size)
            vm.toggleAcPower()
            awaitCondition { !vm.isTransmitting.value && irHardware.transmitCount == countBeforeOn + 2 }
            assertTrue(vm.acState.value.powerOn)
            assertArrayEquals(
                BuiltInIrTransmitter.sanitizeAndValidate(expectedPowerOnFrames[0].frequencyHz, expectedPowerOnFrames[0].patternMicros).getOrThrow().second,
                irHardware.transmittedPatterns[countBeforeOn]
            )
            assertArrayEquals(
                BuiltInIrTransmitter.sanitizeAndValidate(expectedPowerOnFrames[1].frequencyHz, expectedPowerOnFrames[1].patternMicros).getOrThrow().second,
                irHardware.transmittedPatterns[countBeforeOn + 1]
            )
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
    fun repeatButtonKeepsRc5Rc6TogglePhaseConstantAcrossHoldAndAdvancesOnNewPress() {
        val phase0Pattern = listOf(889, 889, 1778, 889)
        val phase1Pattern = listOf(1778, 889, 889, 889)
        val rc5VolUp = RemoteButton(
            id = "vol_up",
            label = "音量+",
            signalType = SignalType.RAW,
            frequencyHz = 36_000,
            rawPattern = phase0Pattern,
            alternateFrequencyHz = 36_000,
            alternateRawPattern = phase1Pattern
        )
        val tvProfile = RemoteProfile(
            id = "tv_rc5",
            name = "客厅电视",
            category = DeviceCategory.TV,
            buttons = listOf(rc5VolUp)
        )
        val sentPatterns = mutableListOf<List<Int>>()
        val vm = tracked(
            RemoteControlViewModel(
                remoteId = tvProfile.id,
                initialProfile = tvProfile,
                onTransmitSignal = { signal ->
                    sentPatterns += (signal as IrSignal.Raw).patternMicros.toList()
                }
            )
        )

        // First hold: initial press selects phase 0; all repeats stay on phase 0.
        vm.sendButton(rc5VolUp)
        dispatcher.scheduler.advanceUntilIdle()
        repeat(3) {
            vm.repeatButton(rc5VolUp)
            dispatcher.scheduler.advanceUntilIdle()
        }

        // Second hold: distinct press flips to phase 1; all repeats stay on phase 1.
        vm.sendButton(rc5VolUp)
        dispatcher.scheduler.advanceUntilIdle()
        repeat(3) {
            vm.repeatButton(rc5VolUp)
            dispatcher.scheduler.advanceUntilIdle()
        }

        // Third distinct press flips back to phase 0.
        vm.sendButton(rc5VolUp)
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            listOf(
                phase0Pattern, phase0Pattern, phase0Pattern, phase0Pattern,
                phase1Pattern, phase1Pattern, phase1Pattern, phase1Pattern,
                phase0Pattern
            ),
            sentPatterns
        )
    }

    @Test
    fun executorRepeatWithoutInitialPressStaysConstantAndIsolatesSimulatedToggles() = runBlocking {
        val phase0Pattern = listOf(889, 889, 1778, 889)
        val phase1Pattern = listOf(1778, 889, 889, 889)
        val button = RemoteButton(
            id = "ch_up",
            label = "频道+",
            signalType = SignalType.RAW,
            frequencyHz = 36_000,
            rawPattern = phase0Pattern,
            alternateFrequencyHz = 36_000,
            alternateRawPattern = phase1Pattern
        )
        val tvProfile = RemoteProfile(
            id = "tv_rc6",
            name = "卧室电视",
            category = DeviceCategory.TV,
            buttons = listOf(button)
        )
        val journal = RemoteCommandJournal()
        var currentRoute = TransmitterType.BUILT_IN
        val emitted = mutableListOf<List<Int>>()
        val executor = RemoteCommandExecutor(
            readProfile = { id -> tvProfile.takeIf { it.id == id } },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { currentRoute },
            transmit = { signals, _, route, before ->
                before()
                emitted += (signals.single() as IrSignal.Raw).patternMicros.toList()
                org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = route == TransmitterType.MOCK)
            },
            journal = journal
        )

        // Direct repeat calls with no prior toggle record stay constant on phase 0 without advancing toggle state.
        executor.executeButton(tvProfile.id, button.id, isRepeat = true)
        executor.executeButton(tvProfile.id, button.id, isRepeat = true)
        // First distinct press uses phase 0 and advances stored next toggle to 1.
        executor.executeButton(tvProfile.id, button.id, isRepeat = false)
        // Repeat reuses phase 0.
        executor.executeButton(tvProfile.id, button.id, isRepeat = true)
        // Mock press + repeat uses its own isolated toggle key.
        currentRoute = TransmitterType.MOCK
        executor.executeButton(tvProfile.id, button.id, isRepeat = false)
        executor.executeButton(tvProfile.id, button.id, isRepeat = true)
        // Back on physical route, distinct press advances to phase 1.
        currentRoute = TransmitterType.BUILT_IN
        executor.executeButton(tvProfile.id, button.id, isRepeat = false)
        executor.executeButton(tvProfile.id, button.id, isRepeat = true)

        assertEquals(
            listOf(
                phase0Pattern, phase0Pattern,
                phase0Pattern, phase0Pattern,
                phase0Pattern, phase0Pattern,
                phase1Pattern, phase1Pattern
            ),
            emitted
        )
    }

    @Test
    fun saveFavoriteChannelReportsValidationLimitAndMissingRemoteFailures() {
        val baseTv = RemoteProfile(
            id = "tv_fav_macro",
            name = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV
        )
        val vm = tracked(RemoteControlViewModel(baseTv.id, initialProfile = baseTv))

        assertEquals(
            FavoriteChannelSaveResult.Failure.BlankName,
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "", digits = "101"))
        )
        assertEquals(
            FavoriteChannelSaveResult.Failure.BlankName,
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "   ", digits = "101"))
        )
        for (invalidDigits in listOf("", "   ", "12a", "12345", "1 2")) {
            assertEquals(
                "Expected InvalidDigits for '$invalidDigits'",
                FavoriteChannelSaveResult.Failure.InvalidDigits,
                vm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "CCTV-1", digits = invalidDigits))
            )
        }
        dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.remoteProfile.value!!.favoriteChannels.isEmpty())

        assertEquals(
            FavoriteChannelSaveResult.Saved,
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "CCTV-1", digits = "101", stepDelayMs = 220))
        )
        dispatcher.scheduler.advanceUntilIdle()
        val created = vm.remoteProfile.value!!.favoriteChannels.single()
        assertEquals("CCTV-1", created.name)
        assertEquals("101", created.digits)

        // Fill up to MAX_MACROS_PER_REMOTE - 1, then verify queued save #32 succeeds and immediate #33 rejects.
        val prefilled = (1 until FavoriteChannelMacro.MAX_MACROS_PER_REMOTE).map { index ->
            FavoriteChannelMacro(id = "ch_$index", name = "CH-$index", digits = index.toString())
        }
        vm.setProfileForTesting(baseTv.copy(panelLayout = RemotePanelLayout(favoriteChannels = prefilled)))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            FavoriteChannelSaveResult.Saved,
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "ch_32", name = "CH-32", digits = "32"))
        )
        assertEquals(
            FavoriteChannelSaveResult.Failure.LimitReached(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE),
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "ch_33", name = "CH-33", digits = "33"))
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE, vm.remoteProfile.value!!.favoriteChannels.size)
        assertTrue(vm.remoteProfile.value!!.favoriteChannels.none { it.id == "ch_33" })

        // Editing an existing channel at the limit must succeed.
        assertEquals(
            FavoriteChannelSaveResult.Saved,
            vm.saveFavoriteChannel(FavoriteChannelMacro(id = "ch_1", name = "CH-1 HD", digits = "108"))
        )
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(FavoriteChannelMacro.MAX_MACROS_PER_REMOTE, vm.remoteProfile.value!!.favoriteChannels.size)
        assertEquals("CH-1 HD", vm.remoteProfile.value!!.favoriteChannels.first { it.id == "ch_1" }.name)

        val missingVm = tracked(RemoteControlViewModel("missing_tv"))
        assertEquals(
            FavoriteChannelSaveResult.Failure.RemoteUnavailable,
            missingVm.saveFavoriteChannel(FavoriteChannelMacro(id = "", name = "CCTV-1", digits = "101"))
        )
    }

    @Test
    fun legacyAcSettingsJsonWithRetiredProvenanceFieldsDeserializesCleanly() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            AcSettings.serializer(),
            """{"powerOn":true,"temperature":24,"mode":"COOL","settingOrigin":"LOCAL_CALIBRATION","lastRealSentAtEpochMs":1700000000000,"calibratedAtEpochMs":1700000005000}"""
        )
        assertTrue(decoded.powerOn)
        assertEquals(24, decoded.temperature)
        assertEquals(AcMode.COOL, decoded.mode)
    }

}
