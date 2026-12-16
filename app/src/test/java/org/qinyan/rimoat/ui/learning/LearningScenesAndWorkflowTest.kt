package org.qinyan.rimoat.ui.learning

import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.ui.components.DpadDirection
import org.qinyan.rimoat.ui.components.genericDirectionButtons

@OptIn(ExperimentalCoroutinesApi::class)
class LearningScenesAndWorkflowTest {
    @get:Rule val strings = AppStringsResourceRule()
    @get:Rule val tempDir = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val stores = ViewModelStore()
    private val trackedModels = mutableListOf<ViewModel>()
    private lateinit var learnerManager: IrLearnerManager

    private fun <T : ViewModel> tracked(vm: T): T = vm.also {
        stores.put("vm${trackedModels.size}", it)
        trackedModels.add(it)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        learnerManager = IrLearnerManager(context = null)
        learnerManager.mockLearner.setSimulatedDelayMs(0L)
    }

    @After
    fun tearDown() {
        learnerManager.cancel()
        stores.clear()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (trackedModels.any { it.viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.isCompleted == false }) {
            testDispatcher.scheduler.advanceUntilIdle()
            check(System.nanoTime() < deadline) { "ViewModel jobs did not finish" }
            Thread.sleep(10)
        }
        testDispatcher.scheduler.advanceUntilIdle()
        Dispatchers.resetMain()
    }

    private fun awaitCondition(timeoutMs: Long = 2000L, condition: () -> Boolean): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            testDispatcher.scheduler.advanceUntilIdle()
            if (condition()) return true
            Thread.sleep(10)
        }
        testDispatcher.scheduler.advanceUntilIdle()
        return condition()
    }

    private class FakeCatalog(
        private val matches: List<IrSignalMatchCandidate> = emptyList(),
        private val models: List<IrRemoteModel> = emptyList()
    ) : IrCatalog {
        val matchCalls = mutableListOf<Pair<Int?, Int?>>()

        override suspend fun getCategories(): List<IrCategory> = listOf(
            IrCategory(id = 1, code = "tv", nameCn = "电视", nameEn = "TV"),
            IrCategory(id = 2, code = "air", nameCn = "空调", nameEn = "AC")
        )

        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> = listOf(
            IrBrand(brandIdx = 10, nameCn = "格力", nameEn = "Gree", pinyin = "geli", remoteCount = models.size)
        )

        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> = models

        override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> =
            RemoteButton(
                id = "${remoteId}_power",
                label = "电源",
                key = ButtonKey.POWER,
                signalType = SignalType.RAW,
                frequencyHz = 38000,
                rawPattern = listOf(9000, 4500, 560, 560, 560, 1690)
            ) to null

        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
            RemoteProfile(
                id = "catalog_${model.remoteId}",
                name = customName ?: "${model.brandCn} ${model.modelName}",
                brand = model.brandCn,
                category = if (model.categoryId == 2) DeviceCategory.AC else DeviceCategory.TV,
                applianceType = if (model.categoryId == 2) ApplianceType.AC else ApplianceType.TV,
                sourceRemoteId = model.remoteId,
                acProtocolId = if (model.categoryId == 2) 27 else null,
                useStaticAcButtons = false,
                buttons = listOf(
                    RemoteButton(
                        id = "${model.remoteId}_ac_power",
                        label = "电源",
                        key = ButtonKey.POWER,
                        acAction = if (model.categoryId == 2) AcAction.POWER_ON else null,
                        signalType = SignalType.RAW,
                        frequencyHz = 38000,
                        rawPattern = listOf(9000, 4500, 560, 560, 560, 1690)
                    )
                )
            )

        override suspend fun matchCapturedSignal(
            signal: IrSignal.Raw,
            categoryId: Int?,
            brandIdx: Int?,
            limit: Int
        ): List<IrSignalMatchCandidate> {
            matchCalls += categoryId to brandIdx
            return matches.take(limit)
        }
    }

    private fun createMockContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
    }

    private fun testTransmitterManager(): IrTransmitterManager =
        IrTransmitterManager(context = createMockContext()).apply {
            mockTransmitter.simulateDelayMs = 0L
        }

    private fun disconnectTestReceiver() {
        val field = IrLearnerManager::class.java.getDeclaredField("_usbLearner").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(learnerManager) as MutableStateFlow<IrLearner?>).value = null
    }

    @Test
    fun acTemplateUsesStateScenesAndDedicatedPowerOffAndSavesStaticAcProfile() {
        val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))
        learnerManager.attachTestReceiver(signal)
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                initialCategory = DeviceCategory.AC
            )
        )

        val initial = viewModel.uiState.value
        assertFalse(initial.hasLearningProgress)
        assertEquals(
            listOf(
                WizardKeyPreset.AC_SCENE_COOL_26,
                WizardKeyPreset.AC_SCENE_HEAT_24,
                WizardKeyPreset.AC_SCENE_DRY,
                null
            ),
            initial.keyQueue.map { it.preset }
        )
        assertEquals(ButtonKey.POWER_OFF, initial.keyQueue.last().key)
        assertEquals(AcAction.POWER_OFF, initial.keyQueue.last().acAction)
        assertTrue(initial.keyQueue.none {
            it.key in setOf(
                ButtonKey.TEMPERATURE_UP,
                ButtonKey.TEMPERATURE_DOWN,
                ButtonKey.MODE,
                ButtonKey.FAN_SPEED,
                ButtonKey.SWING
            )
        })

        viewModel.selectApplianceTypeAndStart(ApplianceType.AC)
        assertEquals(WizardStep.LEARNING, viewModel.uiState.value.step)

        // Learn first default scene (Cool 26°C On)
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED })
        viewModel.confirmCurrentKey()

        // Add custom AC state scene and select it immediately
        viewModel.addCustomKey("睡眠 27℃ 开机", selectAdded = true)
        assertEquals("睡眠 27℃ 开机", viewModel.uiState.value.currentKey?.label)
        assertNull(viewModel.uiState.value.currentKey?.preset)
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED })
        viewModel.confirmCurrentKey()

        // Learn dedicated Power Off key
        val powerOffIdx = viewModel.uiState.value.keyQueue.indexOfFirst { it.acAction == AcAction.POWER_OFF }
        assertTrue(powerOffIdx >= 0)
        viewModel.selectKey(powerOffIdx)
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED })
        viewModel.confirmCurrentKey()

        viewModel.finishEarly()
        viewModel.setRemoteName("卧室空调")
        var saved: RemoteProfile? = null
        viewModel.saveRemote(
            resolvePresetLabel = { preset ->
                when (preset) {
                    WizardKeyPreset.AC_SCENE_COOL_26 -> "制冷 26℃ 开机"
                    WizardKeyPreset.AC_SCENE_HEAT_24 -> "制热 24℃ 开机"
                    WizardKeyPreset.AC_SCENE_DRY -> "除湿开机"
                    else -> preset.name
                }
            }
        ) { saved = it }
        assertTrue(awaitCondition { saved != null })

        val profile = saved!!
        assertEquals(DeviceCategory.AC, profile.category)
        assertTrue(profile.useStaticAcButtons)
        assertNull(profile.acProtocolId)
        assertEquals(3, profile.buttons.size)
        assertEquals("制冷 26℃ 开机", profile.buttons[0].label)
        assertEquals(ButtonKey.POWER_OFF.name, profile.buttons[1].label)
        assertEquals(ButtonKey.POWER_OFF, profile.buttons[1].key)
        assertEquals(AcAction.POWER_OFF, profile.buttons[1].acAction)
        assertEquals("睡眠 27℃ 开机", profile.buttons[2].label)
    }

    @Test
    fun acQuickMatchPromptCapturesMatchesTestsAndAdoptsDynamicAcRemote() {
        val sampleSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560, 560))
        learnerManager.attachTestReceiver(sampleSignal)
        val acModel = IrRemoteModel(
            remoteId = "R_AC_27",
            categoryId = 2,
            categoryName = "空调",
            brandIdx = 10,
            brandCn = "格力",
            brandEn = "Gree",
            modelId = 27,
            modelName = "YB1F2",
            keyCount = 12
        )
        val catalog = FakeCatalog(
            matches = listOf(
                IrSignalMatchCandidate(
                    model = acModel,
                    score = 0.94f,
                    matchedKeyName = "电源",
                    matchedKeyType = 800,
                    acProtocolId = 27
                )
            )
        )
        val transmitter = testTransmitterManager()
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                transmitterManager = transmitter,
                brandLibrary = catalog
            )
        )

        assertTrue(awaitCondition { viewModel.canOfferAcQuickMatch })
        viewModel.selectApplianceTypeAndStart(ApplianceType.AC)
        assertEquals(WizardStep.SETUP, viewModel.uiState.value.step)
        assertEquals(AcQuickMatchPhase.Prompt, viewModel.uiState.value.acQuickMatch?.phase)

        viewModel.startAcQuickMatchCapture()
        assertTrue(awaitCondition { viewModel.uiState.value.acQuickMatch?.phase is AcQuickMatchPhase.Matched })
        val matched = viewModel.uiState.value.acQuickMatch?.phase as AcQuickMatchPhase.Matched
        assertEquals(1, matched.candidates.size)
        assertEquals(27, matched.selectedCandidate?.acProtocolId)

        viewModel.testAcQuickMatchCandidate()
        assertTrue(awaitCondition { transmitter.mockTransmitter.transmitCount.value == 1 })
        val afterTest = viewModel.uiState.value.acQuickMatch?.phase as AcQuickMatchPhase.Matched
        assertFalse(afterTest.isTesting)
        assertFalse(afterTest.feedbackIsError)

        var adopted: RemoteProfile? = null
        viewModel.adoptAcQuickMatchCandidate(customName = "客厅格力空调") { adopted = it }
        assertTrue(awaitCondition { adopted != null })
        assertEquals("客厅格力空调", adopted?.name)
        assertEquals(27, adopted?.acProtocolId)
        assertFalse(adopted!!.useStaticAcButtons)
        assertNull(viewModel.uiState.value.acQuickMatch)
        assertEquals(adopted, viewModel.savedRemote.value)
    }

    @Test
    fun acQuickMatchNoMatchSmoothlyTransitionsToStaticSceneLearning() {
        val sampleSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560, 560))
        learnerManager.attachTestReceiver(sampleSignal)
        val catalog = FakeCatalog(matches = emptyList())
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                brandLibrary = catalog
            )
        )

        assertTrue(awaitCondition { viewModel.canOfferAcQuickMatch })
        viewModel.selectApplianceTypeAndStart(ApplianceType.AC)
        assertEquals(AcQuickMatchPhase.Prompt, viewModel.uiState.value.acQuickMatch?.phase)

        viewModel.startAcQuickMatchCapture()
        assertTrue(awaitCondition { viewModel.uiState.value.acQuickMatch?.phase is AcQuickMatchPhase.NoMatch })

        viewModel.proceedToAcStaticLearning()
        assertNull(viewModel.uiState.value.acQuickMatch)
        assertEquals(WizardStep.LEARNING, viewModel.uiState.value.step)
        assertEquals(ApplianceType.AC, viewModel.uiState.value.selectedApplianceType)
        assertEquals(WizardKeyPreset.AC_SCENE_COOL_26, viewModel.uiState.value.keyQueue.first().preset)
    }

    @Test
    fun newApplianceTypesAndLightHaveTailoredDefaultTemplates() {
        val purifier = CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.AIR_PURIFIER)
        assertEquals(
            listOf(
                ButtonKey.POWER,
                ButtonKey.FAN_SPEED,
                ButtonKey.AUTO,
                ButtonKey.SLEEP,
                ButtonKey.ION,
                ButtonKey.TIMER,
                ButtonKey.MODE
            ),
            purifier.map { it.key }
        )

        val heater = CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.WATER_HEATER)
        assertEquals(
            listOf(
                ButtonKey.POWER,
                ButtonKey.TEMPERATURE_UP,
                ButtonKey.TEMPERATURE_DOWN,
                ButtonKey.KEEP_WARM,
                ButtonKey.BATH_TIMER,
                ButtonKey.MODE
            ),
            heater.map { it.key }
        )

        val vacuum = CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.ROBOT_VACUUM)
        assertEquals(
            listOf(
                WizardKeyPreset.VACUUM_CLEAN_PAUSE,
                WizardKeyPreset.VACUUM_DOCK,
                WizardKeyPreset.VACUUM_SPOT_CLEAN,
                WizardKeyPreset.VACUUM_SUCTION
            ),
            vacuum.mapNotNull { it.preset }
        )
        assertTrue(
            vacuum.mapNotNull { it.key }.containsAll(
                listOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT, ButtonKey.OK)
            )
        )
        val vacuumButtons = vacuum.mapIndexed { idx, item ->
            RemoteButton(
                id = "vac_$idx",
                label = item.label,
                key = item.key,
                signalType = SignalType.RAW,
                rawPattern = listOf(9000, 4500, 560, 560, 560, 560)
            )
        }
        val dpad = genericDirectionButtons(vacuumButtons)
        assertEquals(
            setOf(DpadDirection.UP, DpadDirection.DOWN, DpadDirection.LEFT, DpadDirection.RIGHT, DpadDirection.OK),
            dpad.keys
        )

        val light = CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.LIGHT)
        assertEquals(
            listOf(ButtonKey.POWER, ButtonKey.TIMER),
            light.mapNotNull { it.key }
        )
        assertEquals(
            listOf(
                WizardKeyPreset.LIGHT_BRIGHTNESS_UP,
                WizardKeyPreset.LIGHT_BRIGHTNESS_DOWN,
                WizardKeyPreset.LIGHT_COLOR_TEMP
            ),
            light.mapNotNull { it.preset }
        )
    }

    @Test
    fun rc5Rc5xAndRc6DualStateCapturesPersistAlternatePatternAndStandard36kHzAcrossDraftAndSave() {
        val rc5Raw = IrProtocolEncoder.encodeRc5(address = 0, command = 12, extended = false)
            .primary.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val rc5xRaw = IrProtocolEncoder.encodeRc5(address = 5, command = 72, extended = true)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val rc6Raw = IrProtocolEncoder.encodeRc6(address = 0, command = 12)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)

        val transmitter = testTransmitterManager()
        val draftFile = File(tempDir.newFolder("draft"), "wizard.json")
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                transmitterManager = transmitter,
                initialCategory = DeviceCategory.TV,
                draftFile = draftFile
            )
        )
        assertTrue(awaitCondition { !viewModel.uiState.value.isRestoring })
        viewModel.selectApplianceTypeAndStart(ApplianceType.TV)

        val captures = listOf(
            rc5Raw to "RC5",
            rc5xRaw to "RC5X",
            rc6Raw to "RC6"
        )

        captures.forEachIndexed { index, (raw, expectedProtocol) ->
            learnerManager.attachTestReceiver(raw)
            viewModel.selectKey(index)
            viewModel.startLearningCurrentKey()
            assertTrue(awaitCondition { viewModel.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED })

            val key = viewModel.uiState.value.currentKey!!
            assertEquals(expectedProtocol, key.detectedToggleProtocol)
            assertEquals(36000, key.capturedSignal?.frequencyHz)
            assertNotNull(key.alternateSignal)
            assertEquals(36000, key.alternateSignal?.frequencyHz)
            assertFalse(key.capturedSignal!!.patternMicros.contentEquals(key.alternateSignal!!.patternMicros))

            if (index == 0) {
                // Consecutive test sends alternate toggle=0 and toggle=1 waveforms
                viewModel.testTransmitCurrentKey()
                assertTrue(awaitCondition { transmitter.mockTransmitter.transmitCount.value == 1 && !viewModel.uiState.value.isTestingTransmit })
                val firstSent = transmitter.mockTransmitter.lastSignal.value as IrSignal.Raw
                viewModel.testTransmitCurrentKey()
                assertTrue(awaitCondition { transmitter.mockTransmitter.transmitCount.value == 2 && !viewModel.uiState.value.isTestingTransmit })
                val secondSent = transmitter.mockTransmitter.lastSignal.value as IrSignal.Raw
                assertEquals(36000, firstSent.frequencyHz)
                assertEquals(36000, secondSent.frequencyHz)
                assertFalse(firstSent.patternMicros.contentEquals(secondSent.patternMicros))
            }

            viewModel.confirmCurrentKey()
        }

        // Flush draft persistence and restore into a new ViewModel
        viewModel.onScreenStopped()
        assertTrue(awaitCondition { draftFile.exists() && draftFile.readText().contains("alternateSignal") })
        val restored = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                initialCategory = DeviceCategory.TV,
                draftFile = draftFile
            )
        )
        assertTrue(awaitCondition { !restored.uiState.value.isRestoring && restored.uiState.value.learnedCount == 3 })
        assertEquals("RC5", restored.uiState.value.keyQueue[0].detectedToggleProtocol)
        assertEquals("RC5X", restored.uiState.value.keyQueue[1].detectedToggleProtocol)
        assertEquals("RC6", restored.uiState.value.keyQueue[2].detectedToggleProtocol)

        restored.finishEarly()
        restored.setRemoteName("飞利浦电视")
        var savedProfile: RemoteProfile? = null
        restored.saveRemote { savedProfile = it }
        assertTrue(awaitCondition { savedProfile != null })

        val buttons = savedProfile!!.buttons
        assertEquals(3, buttons.size)
        buttons.forEach { button ->
            assertEquals(36000, button.frequencyHz)
            assertEquals(36000, button.alternateFrequencyHz)
            assertTrue(button.alternateRawPattern.isNotEmpty())
            val first = button.toIrSignal(0) as IrSignal.Raw
            val second = button.toIrSignal(1) as IrSignal.Raw
            assertEquals(36000, first.frequencyHz)
            assertEquals(36000, second.frequencyHz)
            assertFalse(first.patternMicros.contentEquals(second.patternMicros))
        }
    }

    @Test
    fun applySanitizedLearnedSignalPersistsDualToggleAndPreservesPlainNec() {
        val base = RemoteButton(id = "power", label = "电源", key = ButtonKey.POWER)
        val rc6 = IrProtocolEncoder.encodeRc6(address = 0, command = 12)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val updatedRc6 = applySanitizedLearnedSignal(base, rc6)
        assertEquals(36000, updatedRc6.frequencyHz)
        assertEquals(36000, updatedRc6.alternateFrequencyHz)
        assertTrue(updatedRc6.alternateRawPattern.isNotEmpty())
        assertTrue(updatedRc6.isLearned)
        val press0 = updatedRc6.toIrSignal(0) as IrSignal.Raw
        val press1 = updatedRc6.toIrSignal(1) as IrSignal.Raw
        assertFalse(press0.patternMicros.contentEquals(press1.patternMicros))

        val plainNec = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690), CaptureSource.HARDWARE)
        val updatedPlain = applySanitizedLearnedSignal(updatedRc6, plainNec)
        assertEquals(38000, updatedPlain.frequencyHz)
        assertTrue(updatedPlain.alternateRawPattern.isEmpty())
    }

    @Test
    fun continuousCaptureAutoStartsListeningOnNextPendingKey() {
        val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))
        learnerManager.attachTestReceiver(signal)
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                initialCategory = DeviceCategory.TV
            )
        )
        assertTrue(awaitCondition { !viewModel.uiState.value.isRestoring })
        viewModel.selectApplianceTypeAndStart(ApplianceType.TV)
        viewModel.setContinuousCapture(true)
        assertTrue(viewModel.uiState.value.continuousCapture)

        // Capture key 0
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED })

        // Confirming key 0 with continuous capture ON automatically advances to key 1 and starts listening/capturing it
        viewModel.confirmCurrentKey()
        assertEquals(1, viewModel.uiState.value.currentIndex)
        assertTrue(
            awaitCondition {
                val status = viewModel.uiState.value.keyQueue[1].status
                status == KeyLearnStatus.LEARNING || status == KeyLearnStatus.CAPTURED
            }
        )
        assertTrue(awaitCondition { viewModel.uiState.value.keyQueue[1].status == KeyLearnStatus.CAPTURED })
        assertEquals(1, viewModel.uiState.value.learnedCount)
    }

    @Test
    fun midSessionDisconnectFinishWithRealLearnedKeysPromotesRealAndStripsDemo() {
        val hardwareSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))
        learnerManager.attachTestReceiver(hardwareSignal)
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                initialCategory = DeviceCategory.TV
            )
        )
        assertTrue(awaitCondition { !viewModel.uiState.value.isRestoring })
        viewModel.selectApplianceTypeAndStart(ApplianceType.TV)

        // Key 0: learned with real hardware
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.keyQueue[0].status == KeyLearnStatus.CAPTURED })
        viewModel.confirmCurrentKey()

        // Key 1: captured with real hardware, NOT confirmed yet
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.keyQueue[1].status == KeyLearnStatus.CAPTURED })

        // Key 2: captured in DEMO mode
        viewModel.selectKey(2)
        viewModel.setForceMockMode(true)
        viewModel.startLearningCurrentKey()
        assertTrue(awaitCondition { viewModel.uiState.value.keyQueue[2].status == KeyLearnStatus.CAPTURED })
        viewModel.confirmCurrentKey()

        // Simulate receiver disconnect mid-session
        viewModel.setForceMockMode(false)
        disconnectTestReceiver()
        assertEquals(2, viewModel.uiState.value.saveableRealKeyCount)

        viewModel.finishWithRealLearnedKeys()
        val reviewState = viewModel.uiState.value
        assertEquals(WizardStep.REVIEW, reviewState.step)
        assertEquals(2, reviewState.learnedCount)
        assertEquals(2, reviewState.realLearnedCount)
        assertEquals(-1, reviewState.firstKeyToRerecord)
        assertEquals(KeyLearnStatus.LEARNED, reviewState.keyQueue[0].status)
        assertEquals(KeyLearnStatus.LEARNED, reviewState.keyQueue[1].status)
        assertEquals(KeyLearnStatus.PENDING, reviewState.keyQueue[2].status)

        viewModel.setRemoteName("客厅电视")
        var saved: RemoteProfile? = null
        viewModel.saveRemote { saved = it }
        assertTrue(awaitCondition { saved != null })
        assertEquals(2, saved!!.buttons.size)
        assertNotEquals(CaptureSource.DEMO, saved!!.buttons[0].captureSource)
    }

    @Test
    fun catalogFallbackLoadsModelsTestsAndAdoptsProfile() {
        val tvModel = IrRemoteModel(
            remoteId = "R_TV_101",
            categoryId = 1,
            categoryName = "电视",
            brandIdx = 10,
            brandCn = "格力",
            brandEn = "Gree",
            modelId = 101,
            modelName = "TV-A1",
            keyCount = 24
        )
        val catalog = FakeCatalog(models = listOf(tvModel))
        val transmitter = testTransmitterManager()
        val viewModel = tracked(
            CustomRemoteWizardViewModel(
                learnerManager = learnerManager,
                transmitterManager = transmitter,
                brandLibrary = catalog,
                initialCategory = DeviceCategory.TV
            )
        )
        val brand = IrBrand(brandIdx = 10, nameCn = "格力", nameEn = "Gree", pinyin = "geli", remoteCount = 1)
        viewModel.openCatalogFallbackForBrand(brand)
        assertTrue(awaitCondition { viewModel.uiState.value.catalogFallback?.isLoading == false })
        assertEquals(1, viewModel.uiState.value.catalogFallback?.models?.size)

        viewModel.testCatalogFallbackModel()
        assertTrue(awaitCondition { transmitter.mockTransmitter.transmitCount.value == 1 })

        var adopted: RemoteProfile? = null
        viewModel.adoptCatalogFallbackModel { adopted = it }
        assertTrue(awaitCondition { adopted != null })
        assertEquals("R_TV_101", adopted?.sourceRemoteId)
        assertNull(viewModel.uiState.value.catalogFallback)
    }
}
