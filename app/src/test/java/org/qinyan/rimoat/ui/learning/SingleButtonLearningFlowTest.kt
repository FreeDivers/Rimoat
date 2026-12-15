package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.StaticButtonSignalKey
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.findCatalogButtonRepairCandidates
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.testing.attachTestReceiver
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairSourceKind
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairTrialPhase
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import kotlinx.coroutines.Dispatchers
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
    fun catalogCandidateLookupDeduplicatesFullSignalEquivalenceAndSkipsCurrentAndAmbiguous() = runBlocking {
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val stbCategory = IrCategory(5, "机顶盒", "STB", "stb")
        val brandA = IrBrand(10, "星河", "Starlight", "xinghe", 6)
        val model1 = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "星河", "Starlight", 1, "TV-1", 3)
        val model2 = IrRemoteModel("R_tv_10_2", 1, "电视", 10, "星河", "Starlight", 2, "TV-2", 3)
        val model3 = IrRemoteModel("R_tv_10_3", 1, "电视", 10, "星河", "Starlight", 3, "TV-3", 3)
        val model4 = IrRemoteModel("R_tv_10_4", 1, "电视", 10, "星河", "Starlight", 4, "TV-4", 3)
        val model5 = IrRemoteModel("R_tv_10_5", 1, "电视", 10, "星河", "Starlight", 5, "TV-5", 3)
        val model6 = IrRemoteModel("R_tv_10_6", 1, "电视", 10, "星河", "Starlight", 6, "TV-6", 3)
        val model7 = IrRemoteModel("R_tv_10_7", 1, "电视", 10, "星河", "Starlight", 7, "TV-7", 3)
        val stbModel = IrRemoteModel("R_stb_10_1", 5, "机顶盒", 10, "星河", "Starlight", 1, "STB-1", 2)

        val currentSource = RemoteButton(
            id = "tv_source",
            label = "HDMI 输入",
            builtinLabel = ButtonKey.SOURCE.name,
            key = ButtonKey.SOURCE,
            signalType = SignalType.RAW,
            frequencyHz = 38000,
            rawPattern = listOf(9000, 4500, 560, 620),
            captureSource = CaptureSource.HARDWARE
        )
        val profile = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "saved_tv",
                name = "客厅电视",
                brand = "星河",
                brandIdx = 10,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                sourceRemoteId = model1.remoteId,
                buttons = listOf(
                    RemoteButton("tv_power", "电源", builtinLabel = "POWER", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560, 560)),
                    currentSource
                )
            )
        )

        val catalogButtons = mapOf(
            // Same waveform as currentSource (without captureSource) -> must be skipped.
            model1.remoteId to listOf(
                RemoteButton("m1_src", "信源", key = ButtonKey.SOURCE, frequencyHz = 38000, rawPattern = listOf(9000, 4500, 560, 620))
            ),
            // Candidate A: supported by 2 models (model2 & model3) -> deduplicated into 1 with count 2.
            model2.remoteId to listOf(
                RemoteButton("m2_src", "信源", key = ButtonKey.SOURCE, frequencyHz = 38000, rawPattern = listOf(9000, 4500, 560, 1690))
            ),
            model3.remoteId to listOf(
                RemoteButton("m3_src", "信源", key = ButtonKey.SOURCE, frequencyHz = 38000, rawPattern = listOf(9000, 4500, 560, 1690))
            ),
            // Candidate B: same raw pattern as Candidate A, DIFFERENT carrier frequency -> distinct!
            model4.remoteId to listOf(
                RemoteButton("m4_src", "信源", key = ButtonKey.SOURCE, frequencyHz = 36000, rawPattern = listOf(9000, 4500, 560, 1690))
            ),
            // Candidate C: same primary raw pattern as Candidate A, HAS alternate toggle pattern -> distinct!
            model5.remoteId to listOf(
                RemoteButton(
                    id = "m5_src",
                    label = "信源",
                    key = ButtonKey.SOURCE,
                    frequencyHz = 38000,
                    rawPattern = listOf(9000, 4500, 560, 1690),
                    alternateFrequencyHz = 38000,
                    alternateRawPattern = listOf(9000, 4500, 560, 2250)
                )
            ),
            // Ambiguous remote: two SOURCE buttons in one model -> must be excluded!
            model6.remoteId to listOf(
                RemoteButton("m6_src_1", "信源1", key = ButtonKey.SOURCE, rawPattern = listOf(4500, 4500, 560, 999)),
                RemoteButton("m6_src_2", "信源2", key = ButtonKey.SOURCE, rawPattern = listOf(4500, 4500, 560, 888))
            ),
            // Ambiguous negative sourceKeyType with no ButtonKey -> must be excluded!
            model7.remoteId to listOf(
                RemoteButton("m7_neg", "信源", key = null, sourceKeyType = -1, rawPattern = listOf(4500, 4500, 560, 777))
            ),
            // Different appliance category (STB) -> must never be returned for TV!
            stbModel.remoteId to listOf(
                RemoteButton("stb_src", "信源", key = ButtonKey.SOURCE, rawPattern = listOf(4500, 4500, 560, 1234))
            )
        )

        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(tvCategory, stbCategory)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brandA)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) =
                if (categoryId == tvCategory.id && brandIdx == 10) {
                    listOf(model1, model2, model3, model4, model5, model6, model7)
                } else {
                    listOf(stbModel)
                }
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                category = DeviceCategory.TV,
                sourceRemoteId = model.remoteId,
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
                buttons = catalogButtons[model.remoteId].orEmpty()
            )
        }

        val result = findCatalogButtonRepairCandidates(catalog, profile, profile.buttons.single { it.id == "tv_source" })
        assertEquals(CatalogButtonRepairLookupStatus.FOUND, result.status)
        assertEquals(3, result.candidates.size)
        // Highest supportingRemoteCount ranked first.
        assertEquals(2, result.candidates[0].supportingRemoteCount)
        assertEquals(
            StaticButtonSignalKey.Raw(38000, listOf(9000, 4500, 560, 1690)),
            result.candidates[0].signalKey
        )
        assertEquals(
            StaticButtonSignalKey.Raw(36000, listOf(9000, 4500, 560, 1690)),
            result.candidates[1].signalKey
        )
        assertEquals(
            StaticButtonSignalKey.Raw(
                frequencyHz = 38000,
                rawPattern = listOf(9000, 4500, 560, 1690),
                alternateFrequencyHz = 38000,
                alternateRawPattern = listOf(9000, 4500, 560, 2250)
            ),
            result.candidates[2].signalKey
        )

        // Ambiguous custom button with no ButtonKey and negative/null sourceKeyType returns AMBIGUOUS_FUNCTION.
        val ambiguousButton = RemoteButton(
            id = "custom_ambiguous",
            label = "自定义键",
            key = null,
            sourceKeyType = -2,
            rawPattern = listOf(9000, 4500, 560, 620)
        )
        val ambiguousProfile = profile.copy(buttons = profile.buttons + ambiguousButton)
        val ambiguousResult = findCatalogButtonRepairCandidates(catalog, ambiguousProfile, ambiguousButton)
        assertEquals(CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION, ambiguousResult.status)
        assertTrue(ambiguousResult.candidates.isEmpty())
    }

    @Test
    fun buttonRepairSeparatesTrialFromSaveGuardsDemoStatefulAcAndConflicts() = runBlocking {
        val power = RemoteButton(
            id = "tv_power",
            label = "电源",
            builtinLabel = "POWER",
            key = ButtonKey.POWER,
            rawPattern = listOf(9000, 4500, 560, 560)
        )
        val source = RemoteButton(
            id = "tv_source",
            label = "HDMI 输入",
            builtinLabel = "SOURCE",
            key = ButtonKey.SOURCE,
            row = 2,
            col = 1,
            rawPattern = listOf(9000, 4500, 560, 620)
        )
        val base = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "tv_vm_repair",
                name = "客厅电视",
                brand = "星河",
                brandIdx = 10,
                room = "客厅",
                isFavorite = true,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                sourceRemoteId = "R_tv_10_1",
                panelLayout = RemotePanelLayout(order = listOf("key:tv_source", "key:tv_power")),
                buttons = listOf(power, source)
            )
        )
        val seeded = base.copy(
            buttons = base.buttons.map { btn ->
                when (btn.id) {
                    "tv_power" -> btn.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "POWER",
                            signalVersion = base.signalVersionFor(btn),
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                    "tv_source" -> btn.copy(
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

        val candidatePattern = listOf(9000, 4500, 560, 1690)
        val catalog = object : IrCatalog {
            override suspend fun getCategories() = listOf(IrCategory(1, "电视", "TV", "tv"))
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
                listOf(IrBrand(10, "星河", "Starlight", "xinghe", 1))
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) =
                listOf(IrRemoteModel("R_tv_10_2", 1, "电视", 10, "星河", "Starlight", 2, "TV-2", 1))
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                category = DeviceCategory.TV,
                sourceRemoteId = model.remoteId,
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
                buttons = listOf(
                    RemoteButton("c_src", "信源", key = ButtonKey.SOURCE, rawPattern = candidatePattern)
                )
            )
        }

        var sendMode = "demo"
        val sentSignals = mutableListOf<IrSignal>()
        val executor = RemoteCommandExecutor(
            readProfile = { seeded },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { if (sendMode == "demo") TransmitterType.MOCK else TransmitterType.BUILT_IN },
            transmit = { signals, _, _, before ->
                before()
                when (sendMode) {
                    "demo" -> TransmissionReceipt(simulated = true)
                    "fail" -> throw IOException("emitter busy")
                    else -> {
                        sentSignals += signals
                        TransmissionReceipt(simulated = false)
                    }
                }
            }
        )

        val vm = RemoteControlViewModel(
            remoteId = seeded.id,
            learnerManager = learnerManager,
            initialProfile = seeded,
            commandExecutor = executor,
            irCatalog = catalog
        ).also { stores.put("repair_vm", it) }

        assertTrue(vm.openButtonRepair("tv_source"))
        run {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (vm.repairState.value.isLoadingCandidates) {
                testDispatcher.scheduler.runCurrent()
                assertTrue("Timed out waiting for repair candidates", System.nanoTime() < deadline)
                withContext(Dispatchers.Default) { delay(5) }
            }
            testDispatcher.scheduler.runCurrent()
        }
        assertEquals(1, vm.repairState.value.catalogOptions.size)
        assertEquals("catalog_0", vm.repairState.value.selectedOptionId)

        // 1. Demo trial blocks confirmation and never mutates profile.
        sendMode = "demo"
        vm.sendRepairTrial()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ButtonRepairTrialPhase.DEMO_BLOCKED, vm.repairState.value.trialPhase)
        assertFalse(vm.repairState.value.canConfirmSave)
        vm.confirmAndSaveRepair()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(seeded, vm.remoteProfile.value)

        // 2. Failed trial blocks confirmation.
        sendMode = "fail"
        vm.sendRepairTrial()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ButtonRepairTrialPhase.SEND_FAILED, vm.repairState.value.trialPhase)
        assertFalse(vm.repairState.value.canConfirmSave)

        // 3. Real trial succeeds -> profile STILL unchanged before explicit confirm!
        sendMode = "real"
        vm.sendRepairTrial()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ButtonRepairTrialPhase.AWAITING_CONFIRMATION, vm.repairState.value.trialPhase)
        assertTrue(vm.repairState.value.canConfirmSave)
        assertEquals(seeded, vm.remoteProfile.value)

        // 4. Switching options revokes confirmation for the untested option.
        vm.selectRepairOption(RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID)
        assertFalse(vm.repairState.value.canConfirmSave)

        // 5. Demo learned signal is rejected inside repair flow (demo isolation).
        val demoLearned = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 900), CaptureSource.DEMO)
        vm.acceptRepairLearnedSignal(demoLearned)
        assertNull(vm.repairState.value.learnedOption)
        assertEquals(UiText.Resource(R.string.learning_demo_preview), vm.repairState.value.notice)

        // 6. Hardware learned signal enters ephemeral trial stage, still not saved until real trial + confirm.
        val hardwareLearned = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1990), CaptureSource.HARDWARE)
        vm.acceptRepairLearnedSignal(hardwareLearned)
        assertEquals(ButtonRepairSourceKind.LEARNED_CAPTURE, vm.repairState.value.selectedOption?.sourceKind)
        assertFalse(vm.repairState.value.canConfirmSave)
        assertEquals(seeded, vm.remoteProfile.value)

        // 7. Concurrent edit before save is rejected cleanly with BUTTON_MODIFIED conflict.
        vm.sendRepairTrial()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.repairState.value.canConfirmSave)
        val concurrentlyEdited = seeded.copy(
            buttons = seeded.buttons.map { if (it.id == "tv_source") it.copy(label = "外部修改名称") else it }
        )
        vm.setProfileForTesting(concurrentlyEdited)
        vm.confirmAndSaveRepair()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ButtonRepairTrialPhase.CONFLICT, vm.repairState.value.trialPhase)
        assertEquals(ButtonRepairConflictKind.BUTTON_MODIFIED, vm.repairState.value.conflictKind)
        assertEquals("外部修改名称", vm.remoteProfile.value?.buttons?.single { it.id == "tv_source" }?.label)

        // 8. Reload after conflict, real trial on candidate 1, confirm -> saves ONLY SOURCE & updates verifiedFunctions!
        vm.reloadButtonRepair()
        run {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (vm.repairState.value.isLoadingCandidates) {
                testDispatcher.scheduler.runCurrent()
                assertTrue("Timed out waiting for repair candidates", System.nanoTime() < deadline)
                withContext(Dispatchers.Default) { delay(5) }
            }
            testDispatcher.scheduler.runCurrent()
        }
        vm.sendRepairTrial("catalog_0")
        testDispatcher.scheduler.advanceUntilIdle()
        var savedCallbackCount = 0
        vm.confirmAndSaveRepair { savedCallbackCount++ }
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, savedCallbackCount)
        assertFalse(vm.repairState.value.isOpen)
        val updated = checkNotNull(vm.remoteProfile.value)
        val updatedSource = updated.buttons.single { it.id == "tv_source" }
        val updatedPower = updated.buttons.single { it.id == "tv_power" }
        assertEquals("外部修改名称", updatedSource.label)
        assertEquals(2, updatedSource.row)
        assertEquals(1, updatedSource.col)
        assertEquals(candidatePattern, updatedSource.rawPattern)
        assertEquals(ResolvedMatchState.USER_VERIFIED, updated.resolveMatchConclusion(updatedSource).state)
        assertEquals(ResolvedMatchState.USER_VERIFIED, updated.resolveMatchConclusion(updatedPower).state)
        assertEquals(listOf("POWER", "SOURCE"), updated.verifiedFunctions)
        assertEquals("客厅", updated.room)
        assertTrue(updated.isFavorite)
        assertEquals(seeded.panelLayout, updated.panelLayout)

        // 9. Stateful AC action is excluded from static single-button repair.
        val dynamicAc = RemoteProfile(
            id = "dynamic_ac",
            name = "卧室空调",
            category = DeviceCategory.AC,
            acProtocolId = 184,
            useStaticAcButtons = false,
            buttons = listOf(
                RemoteButton(
                    id = "ac_mode",
                    label = "模式",
                    key = ButtonKey.MODE,
                    acAction = AcAction.MODE,
                    rawPattern = listOf(9000, 4500, 560, 560)
                )
            )
        )
        val acVm = RemoteControlViewModel(
            remoteId = dynamicAc.id,
            initialProfile = dynamicAc
        ).also { stores.put("ac_vm", it) }
        assertFalse(acVm.openButtonRepair("ac_mode"))
        assertFalse(acVm.repairState.value.isOpen)
    }
}

