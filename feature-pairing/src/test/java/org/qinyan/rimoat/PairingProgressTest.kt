package org.qinyan.rimoat

import android.app.Application
import org.qinyan.rimoat.testing.AppStringsResourceRule
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.screens.recommendedPairingKeys
import org.qinyan.rimoat.ui.screens.pairingKeys
import org.qinyan.rimoat.ui.viewmodel.*
import org.qinyan.rimoat.ui.components.isPowerKey
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PairingProgressTest {
    @get:org.junit.Rule val strings = AppStringsResourceRule()

    private fun createTestContext(dir: File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }

    private suspend fun TestScope.cleanupTestResources(
        store: ViewModelStore,
        manager: IrTransmitterManager?,
        repo: RemoteRepository?,
        dir: File
    ) {
        withContext(NonCancellable) {
            val vmJobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
            store.clear()
            runCurrent()
            manager?.release()
            val bgJobs = backgroundScope.coroutineContext[Job]?.children?.toList().orEmpty()
            backgroundScope.coroutineContext.cancelChildren()
            (vmJobs + bgJobs).forEach { it.join() }
            repo?.close()
            Dispatchers.resetMain()
            dir.deleteRecursively()
        }
    }

    private suspend fun TestScope.awaitUiState(
        vm: AddRemoteViewModel,
        timeoutMs: Long = 10_000L,
        predicate: (AddRemoteUiState) -> Boolean
    ) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            runCurrent()
            if (predicate(vm.uiState.value)) return
            check(System.nanoTime() < deadline) {
                "Timed out waiting for AddRemoteUiState (step=${vm.uiState.value.step}, isLoading=${vm.uiState.value.isLoading})"
            }
            withContext(Dispatchers.Default) { delay(5) }
        }
    }

    @Test fun powerStyleFollowsStableIdentityAfterRenaming() {
        val powerKeys = setOf(ButtonKey.POWER, ButtonKey.POWER_ON, ButtonKey.POWER_OFF, ButtonKey.SECOND_POWER)
        for (key in ButtonKey.entries) {
            for (label in listOf("Personal button", "Power", "スイッチ")) {
                assertEquals(key.name, key in powerKeys,
                    RemoteButton("custom", label, key = key, iconName = "menu").isPowerKey())
            }
        }
        assertFalse(RemoteButton("custom", "Power").isPowerKey())
    }

    @Test fun displayMetadataKeepsExistingPairingFingerprintsValid() {
        val button = RemoteButton("catalog", "timer", rawPattern = listOf(9000, 4500, 560), sourceKeyType = 875)
        assertEquals("07abf331874fc3ca", pairingFingerprint(button))
        val translated = button.copy(catalogLabel = CatalogLabelMetadata(fallbackKey = ButtonKey.TIMER))
        assertEquals(pairingFingerprint(button), pairingFingerprint(translated))
        assertNotEquals(pairingFingerprint(button), pairingFingerprint(translated.copy(rawPattern = listOf(9000, 4500, 570))))
    }

    private class Catalog : IrCatalog {
        val category = IrCategory(1, "电视", "TV", "tv")
        val brands = listOf(IrBrand(1, "A", "A", "a", 3), IrBrand(2, "B", "B", "b", 3))
        var changed = false
        override suspend fun getCategories() = listOf(category)
        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = brands
        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = (1..3).map {
            IrRemoteModel("$brandIdx:$it", 1, "电视", brandIdx, "A", "A", it, "model", 1)
        }
        fun button(id: String) = RemoteButton("$id:power", "电源", rawPattern = listOf(9000,4500,if(changed) 570 else 560))
        override suspend fun getTestKeysForRemote(remoteId: String) = button(remoteId) to null
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
            RemoteProfile(model.remoteId, customName ?: "test", buttons = listOf(button(model.remoteId)))
    }

    @Test fun brandPositionsResetAndProcessRestorationNeverTransmit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("experience_pairing_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val catalog = Catalog()
            var handle = SavedStateHandle()
            fun vm(key: String) = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put(key, it) }
            var current = vm("first"); runCurrent()
            current.selectCategory(catalog.category)
            awaitUiState(current) { !it.isLoading && it.brands == catalog.brands }
            current.selectBrand(catalog.brands[0]); runCurrent()
            current.nextModel(); runCurrent()
            assertEquals("1:2", current.uiState.value.currentRemote?.remoteId)
            current.handleBack(); runCurrent()
            current.selectBrand(catalog.brands[1]); runCurrent()
            assertEquals(0, current.uiState.value.currentRemoteIndex)
            current.nextModel(); current.nextModel(); runCurrent()
            current.handleBack(); runCurrent()
            current.selectBrand(catalog.brands[0]); runCurrent()
            assertEquals("1:2", current.uiState.value.currentRemote?.remoteId)
            current.updateCustomName("experience_ユーザー"); runCurrent()
            val serialized = checkNotNull(handle.get<String>("pairing_progress"))
            handle = SavedStateHandle(mapOf("pairing_progress" to serialized))
            current = vm("restored")
            awaitUiState(current) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(AddRemoteStep.WIZARD, current.uiState.value.step)
            assertEquals("1:2", current.uiState.value.currentRemote?.remoteId)
            assertEquals("experience_ユーザー", current.uiState.value.customRemoteName)
            assertFalse(current.uiState.value.canConfirmTest)
            assertNull(current.uiState.value.testedButton)
            assertEquals(0, manager.mockTransmitter.transmitCount.value)
            current.restartMatching(); runCurrent()
            assertEquals(0, current.uiState.value.currentRemoteIndex)
            current.reset(); runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, current.uiState.value.step)
            current.selectCategory(catalog.category)
            awaitUiState(current) { !it.isLoading && it.brands == catalog.brands }
            current.selectBrand(catalog.brands[0]); runCurrent()
            assertEquals(0, current.uiState.value.currentRemoteIndex)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun confirmedRecordRestoresOnlyForUnchangedSignal() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("experience_records_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val button = catalog.button("1:2")
            val draft = PairingProgress(1,1,AddRemoteStep.WIZARD, brands = mapOf("1:1" to
                BrandProgress("1:2", "experience_record", mapOf("1:2" to mapOf(button.id to pairingFingerprint(button))))))
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            fun restore(key: String) = AddRemoteViewModel(catalog, repo, manager,
                SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(draft)))).also { store.put(key,it) }
            val good = restore("good")
            awaitUiState(good) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(setOf(button.id), good.uiState.value.verifiedFunctions)
            good.nextModel(); runCurrent(); assertTrue(good.uiState.value.verifiedFunctions.isEmpty())
            good.prevModel(); runCurrent(); assertEquals(setOf(button.id), good.uiState.value.verifiedFunctions)
            catalog.changed = true
            val changed = restore("changed")
            awaitUiState(changed) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertTrue(changed.uiState.value.verifiedFunctions.isEmpty())
            assertEquals(0, manager.mockTransmitter.transmitCount.value)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }
    @Test fun observationsSurviveActiveSessionProcessRestorationAndMockCannotConfirm() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("experience_pairing_observations_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val button = catalog.button("1:2")
            val draft = PairingProgress(1, 1, AddRemoteStep.WIZARD, brands = mapOf("1:1" to
                BrandProgress(remoteId = "1:2", observations = mapOf("1:2" to mapOf(button.id to
                    PairingObservation(pairingFingerprint(button), PairingResult.INVALID, sent = true))))))
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            var handle = SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(draft)))
            fun restored(name: String) = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put(name, it) }
            val first = restored("first")
            awaitUiState(first) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(PairingResult.INVALID, first.uiState.value.observations[button.id]?.result)
            handle = SavedStateHandle(mapOf("pairing_progress" to checkNotNull(handle.get<String>("pairing_progress"))))
            val second = restored("second")
            awaitUiState(second) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(AddRemoteStep.WIZARD, second.uiState.value.step)
            assertEquals("1:2", second.uiState.value.currentRemote?.remoteId)
            assertEquals(PairingResult.INVALID, second.uiState.value.observations[button.id]?.result)
            second.restartMatching(); runCurrent()
            assertTrue(second.uiState.value.observations.isEmpty())
            assertEquals(0, manager.mockTransmitter.transmitCount.value)
            manager.setForceMockMode(true)
            second.testSignal(checkNotNull(second.uiState.value.primaryTestKey))
            // The hardware manager deliberately uses real Dispatchers.IO. Virtual test time
            // reaching idle does not mean that transaction has completed.
            withContext(Dispatchers.Default) {
                withTimeout(10000) { second.uiState.first { !it.isSendingTest } }
            }
            runCurrent()
            assertEquals(1, manager.mockTransmitter.transmitCount.value)
            assertFalse(second.uiState.value.canConfirmTest)
            second.confirmTest(true); runCurrent()
            assertTrue(second.uiState.value.verifiedFunctions.isEmpty())
            val simulated = second.uiState.value.observations.values.single()
            assertTrue(simulated.sent && simulated.simulated)
            assertEquals(PairingResult.UNTESTED, simulated.result)
            second.reset(); runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, second.uiState.value.step)
            assertNull(handle.get<String>("pairing_progress"))
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun distinguishingKeysIncludeNecAddressFormat() {
        val standard = RemoteButton("power", "Power", signalType = SignalType.NEC,
            necAddress = 0x00FE, necCommand = 0x45, sourceKeyType = 1)
        val extended = standard.copy(id = "other_power", necExtended = true)

        assertEquals(setOf(standard.id), distinguishingPairingKeys(listOf(standard), listOf(extended)))
        assertTrue(distinguishingPairingKeys(listOf(extended), listOf(extended.copy(id = "same_power"))).isEmpty())
    }

    @Test fun distinguishingKeysUseSignalsAndUnambiguousFunctionsOnly() {
        val first = RemoteButton("a", "电源", rawPattern = listOf(9000, 4500, 560), sourceKeyType = 1)
        val same = first.copy(id = "b")
        assertTrue(distinguishingPairingKeys(listOf(first), listOf(same)).isEmpty())
        val different = same.copy(rawPattern = listOf(9000, 4500, 570))
        assertEquals(setOf("a"), distinguishingPairingKeys(listOf(first), listOf(different)))
        assertTrue(distinguishingPairingKeys(listOf(first), listOf(same, different)).isEmpty())
        assertTrue(distinguishingPairingKeys(listOf(first.copy(acAction = AcAction.POWER_ON)), listOf(different)).isEmpty())
        assertTrue(distinguishingPairingKeys(listOf(first), listOf(different.copy(sourceKeyType = 2))).isEmpty())
        assertTrue(distinguishingPairingKeys(listOf(first.copy(sourceKeyType = -100)),
            listOf(different.copy(sourceKeyType = -100, label = "菜单"))).isEmpty())
    }

    @Test fun recommendationsSplitAllKnownCandidatesRegardlessOfCatalogOrder() {
        val candidates = (1..4).associate { number ->
            fun key(key: ButtonKey, pulse: Int) = RemoteButton("r${number}_${key.name}", key.name,
                key = key, sourceSlot = "slot$number", rawPattern = listOf(9000, 4500, pulse))
            "r$number" to listOf(
                key(ButtonKey.POWER, 560), key(ButtonKey.VOLUME_UP, 570),
                key(ButtonKey.OK, if (number == 4) 580 else 590),
                key(ButtonKey.SOURCE, if (number > 2) 600 else 610)
            )
        }
        val first = candidates.getValue("r1")
        val other = candidates.getValue("r2")
        assertNotEquals(pairingFingerprint(first.first()), pairingFingerprint(other.first()))
        for (input in listOf(candidates, candidates.entries.reversed().associate { it.toPair() },
            candidates.entries.shuffled(kotlin.random.Random(7)).associate { it.toPair() })) {
            val index = groupPairingSignals(input)
            val groups = index.getValue("r1")
            val source = groups.getValue("r1_SOURCE")
            assertEquals(setOf("r1", "r2"), source.same)
            assertEquals(setOf("r3", "r4"), source.different)
            assertTrue(source.unknown.isEmpty())
            assertEquals(2, source.groupCount)
            assertEquals(4L, source.separatedPairs)
            assertEquals(3L, groups.getValue("r1_OK").separatedPairs)
            for (button in first.take(2)) {
                assertEquals(1, groups.getValue(button.id).groupCount)
                assertEquals(input.keys, groups.getValue(button.id).same)
            }
            for ((modelId, keys) in candidates) {
                val ranked = rankPairingKeys(keys, index.getValue(modelId))
                assertEquals(listOf("${modelId}_SOURCE", "${modelId}_OK"), ranked)
                assertEquals(listOf(keys[3], keys[2], keys[0], keys[1]), recommendedPairingKeys(keys, ranked))
            }
        }
    }

    @Test fun identitiesAndMissingDataNeverCountAsDifferentSignals() {
        val source = RemoteButton("source", "Source", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 560))
        val changed = source.copy(id = "changed", rawPattern = listOf(9000, 4500, 580))
        val candidates = mapOf(
            "known" to listOf(source),
            "alsoKnown" to listOf(source.copy(id = "input", label = "Input", iconName = "input",
                sourceSlot = "1", captureSource = CaptureSource.HARDWARE)),
            "missing" to emptyList(),
            "unloaded" to null,
            "partial" to listOf(changed.copy(rawPattern = emptyList())),
            "demo" to listOf(changed.copy(captureSource = CaptureSource.DEMO)),
            "stateful" to listOf(changed.copy(acAction = AcAction.POWER_ON)),
            "duplicate" to listOf(changed, source.copy(label = "Input")),
            "sameName" to listOf(changed, source.copy(key = ButtonKey.MENU)),
            "otherFunction" to listOf(changed.copy(key = ButtonKey.MENU)),
            "unidentified" to listOf(changed.copy(key = null, sourceKeyType = -1))
        )
        val group = groupPairingSignals(candidates).getValue("known").getValue(source.id)
        assertEquals(setOf("known", "alsoKnown"), group.same)
        assertTrue(group.different.isEmpty())
        assertEquals(candidates.keys - group.same, group.unknown)
        assertEquals(0L, group.separatedPairs)
        val anonymous = source.copy(key = null)
        assertTrue(distinguishingPairingKeys(listOf(anonymous), listOf(changed.copy(key = null))).isEmpty())
        val disabled = source.copy(id = "disabled", rawPattern = emptyList())
        val keys = listOf(disabled, source) + (1..6).map { source.copy(id = "digit$it", label = it.toString()) }
        assertEquals(keys.drop(1).take(6), recommendedPairingKeys(keys, listOf(disabled.id, source.id, source.id)))
    }

    @Test fun recommendationUsesThePreviewSignalAndKeepsStatefulKeysOutsideTheComparison() {
        val source = RemoteButton("source", "Source", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, 560))
        val disabled = source.copy(id = "empty", rawPattern = emptyList())
        val demo = source.copy(id = "demo", captureSource = CaptureSource.DEMO)
        val invalid = source.copy(id = "invalid", alternateRawPattern = listOf(0))
        val acKey = source.copy(id = "ac", key = ButtonKey.POWER_ON, acAction = AcAction.POWER_ON)
        val preview = listOf(source, disabled, demo, invalid, acKey)
        val state = AddRemoteUiState(primaryTestKey = source.copy(rawPattern = listOf(9000, 4500, 570)),
            secondaryTestKey = source.copy(id = disabled.id), allPreviewButtons = preview)
        assertEquals(preview, pairingKeys(state))
        assertEquals(listOf(source, acKey), recommendedPairingKeys(pairingKeys(state), preview.map { it.id }))
        assertTrue(recommendedPairingKeys(listOf(disabled, demo, invalid), emptyList()).isEmpty())
        assertFalse(acKey.isStaticPairingKey())
    }

    @Test fun commonBalancedRecommendationsStayAheadOfDigits() {
        val candidates = (1..4).associate { i ->
            "model$i" to listOf(
                RemoteButton("number", "0", key = ButtonKey.DIGIT_0,
                    rawPattern = listOf(9000, 4500, if (i < 3) 560 else 570)),
                RemoteButton("power", "Power", key = ButtonKey.POWER,
                    rawPattern = listOf(9000, 4500, if (i < 4) 580 else 590))
            )
        }
        val ranked = rankPairingKeys(candidates.getValue("model1"), groupPairingSignals(candidates).getValue("model1"))
        assertEquals(listOf("power", "number"), ranked)
    }

    @Test fun groupsUseOrderedPressCyclesIncludingCarriersAndNecParameters() {
        val a = listOf(9000, 4500, 560)
        val b = listOf(9000, 4500, 570)
        val base = RemoteButton("power", "Power", key = ButtonKey.POWER, rawPattern = a, alternateRawPattern = b)
        val nec = base.copy(signalType = SignalType.NEC, necAddress = 1, necCommand = 2,
            rawPattern = emptyList(), alternateRawPattern = emptyList())
        val signals = listOf(
            base, base.copy(frequencyHz = 40000), base.copy(alternateFrequencyHz = 40000),
            base.copy(alternateRawPattern = a), base.copy(rawPattern = b, alternateRawPattern = a),
            base.copy(alternateRawPattern = emptyList()), nec, nec.copy(necAddress = 3),
            nec.copy(necCommand = 4), nec.copy(necExtended = true)
        )
        val candidates = signals.mapIndexed { index, key -> "model$index" to listOf(key) }.toMap()
        val index = groupPairingSignals(candidates)
        for ((remoteId, groups) in index) {
            val group = groups.getValue(base.id)
            assertEquals(signals.size, group.groupCount)
            assertEquals(setOf(remoteId), group.same)
            assertEquals(candidates.keys - remoteId, group.different)
        }
        val single = base.copy(alternateRawPattern = emptyList())
        assertTrue(distinguishingPairingKeys(listOf(single), listOf(single.copy(alternateFrequencyHz = 40000))).isEmpty())
        assertTrue(distinguishingPairingKeys(listOf(base), listOf(base.copy(alternateRawPattern = listOf(0)))).isEmpty())
    }

    @Test fun coldEntryAlwaysStartsAtCategoryEvenIfStaleDiskDraftExists() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("experience_pairing_cold_").toFile()
        val context = createTestContext(dir)
        val owner = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val draft = PairingProgress(1, 1, AddRemoteStep.WIZARD, brands = mapOf("1:1" to BrandProgress("1:3")))
            dir.resolve("pairing-progress.json").writeText(Json.encodeToString(draft))
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val handle = SavedStateHandle()
            val vm = AddRemoteViewModel(catalog, repo, manager, handle)
                .also { owner.put("cold", it) }
            vm.uiState.first { !it.isLoading }
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertNull(vm.uiState.value.selectedCategory)
            assertNull(vm.uiState.value.selectedBrand)
            assertNull(handle.get<String>("pairing_progress"))
            assertFalse(vm.uiState.value.canConfirmTest)
            assertEquals(0, manager.mockTransmitter.transmitCount.value)
        } finally { cleanupTestResources(owner, managerRef, repoRef, dir) }
    }

    @Test fun savedBrandsAreBoundedAndFingerprintIsCompact() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("experience_pairing_cap_").toFile()
        val context = createTestContext(dir)
        val owner = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val brands = (1..7).map { IrBrand(it, "Brand$it", "Brand$it", "b$it", 3) }
            val catalog = object : IrCatalog {
                val category = IrCategory(1, "电视", "TV", "tv")
                override suspend fun getCategories() = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = brands
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = (1..2).map {
                    IrRemoteModel("$brandIdx:$it", 1, "电视", brandIdx, "Brand$brandIdx", "Brand$brandIdx", it, "model", 1)
                }
                override suspend fun getTestKeysForRemote(remoteId: String) =
                    RemoteButton("$remoteId:power", "电源", rawPattern = listOf(9000, 4500, 560)) to null
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                    RemoteProfile(model.remoteId, customName ?: "test")
            }
            val button = RemoteButton("power", "电源", rawPattern = listOf(9000, 4500, 560))
            val fp1 = pairingFingerprint(button)
            val fp2 = pairingFingerprint(button.copy(rawPattern = listOf(9000, 4500, 570)))
            assertEquals(16, fp1.length)
            assertNotEquals(fp1, fp2)

            val handle = SavedStateHandle()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager, handle)
                .also { owner.put("cap", it) }
            runCurrent()
            vm.selectCategory(catalog.category)
            awaitUiState(vm) { !it.isLoading && it.brands == brands }
            for (brand in brands) {
                vm.selectBrand(brand); runCurrent()
                vm.nextModel(); runCurrent()
                vm.handleBack(); runCurrent()
            }
            val decoded = Json.decodeFromString<PairingProgress>(checkNotNull(handle.get<String>("pairing_progress")))
            assertEquals(5, decoded.brands.size)
            assertFalse("1:1" in decoded.brands)
            assertFalse("1:2" in decoded.brands)
            assertTrue("1:7" in decoded.brands)
        } finally { cleanupTestResources(owner, managerRef, repoRef, dir) }
    }

    private class FourCandidateCatalog(
        private val includePartialFifthCandidate: Boolean = false,
        private val powerPulses: List<Int> = emptyList()
    ) : IrCatalog {
        val category = IrCategory(1, "电视", "TV", "tv")
        val brandA = IrBrand(1, "示例甲", "BrandA", "branda", if (includePartialFifthCandidate) 5 else 4)
        val brandB = IrBrand(2, "示例乙", "BrandB", "brandb", 2)
        var sourcePulseOffset = 0

        fun modelsFor(brandIdx: Int): List<IrRemoteModel> = when (brandIdx) {
            1 -> {
                val count = if (includePartialFifthCandidate) 5 else 4
                (1..count).map { idx ->
                    IrRemoteModel("r$idx", 1, "电视", 1, "示例甲", "BrandA", idx, "方案$idx", 4)
                }
            }
            else -> (1..2).map { idx ->
                IrRemoteModel("b$idx", 1, "电视", 2, "示例乙", "BrandB", idx, "方案$idx", 2)
            }
        }

        fun buttonsFor(remoteId: String): List<RemoteButton> {
            if (remoteId.startsWith("b")) {
                val num = remoteId.removePrefix("b").toInt()
                return listOf(
                    RemoteButton("${remoteId}_POWER", "Power", key = ButtonKey.POWER,
                        rawPattern = listOf(9000, 4500, if (num == 1) 700 else 710)),
                    RemoteButton("${remoteId}_MUTE", "Mute", key = ButtonKey.MUTE,
                        rawPattern = listOf(9000, 4500, 720))
                )
            }
            val number = remoteId.removePrefix("r").toInt()
            fun key(buttonKey: ButtonKey, pulse: Int) = RemoteButton(
                id = "${remoteId}_${buttonKey.name}",
                label = buttonKey.name,
                key = buttonKey,
                rawPattern = listOf(9000, 4500, pulse)
            )
            if (number == 5) {
                return listOf(
                    key(ButtonKey.POWER, powerPulses.getOrNull(number - 1) ?: 560),
                    key(ButtonKey.OK, 585)
                )
            }
            val sourcePulse = (if (number <= 2) 610 else 600) + sourcePulseOffset
            val okPulse = 580 + number
            return listOf(
                key(ButtonKey.POWER, powerPulses.getOrNull(number - 1) ?: 560),
                key(ButtonKey.VOLUME_UP, 570),
                key(ButtonKey.SOURCE, sourcePulse),
                key(ButtonKey.OK, okPulse)
            )
        }

        override suspend fun getCategories() = listOf(category)
        override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brandA, brandB)
        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = modelsFor(brandIdx)
        override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
            val keys = buttonsFor(remoteId)
            return keys.firstOrNull() to keys.getOrNull(1)
        }
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
            RemoteProfile(model.remoteId, customName ?: model.modelName, buttons = buttonsFor(model.remoteId))
    }

    private suspend fun TestScope.pressAndWait(vm: AddRemoteViewModel, button: RemoteButton) {
        vm.testSignal(button)
        awaitUiState(vm) { !it.isSendingTest }
    }

    @Test fun feedbackUpdatesCandidatesRecommendationsAndDerivedProvenanceWithoutAutoTransmit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_feedback_4set_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = FourCandidateCatalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var transmitCalls = 0
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brandA) { _, _ ->
                transmitCalls++
                Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = false))
            }.also { store.put("vm", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(0, transmitCalls)
            assertEquals("r1", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(setOf("r1", "r2", "r3", "r4"), vm.uiState.value.activeCandidateIds)
            assertEquals(listOf("r1_SOURCE", "r1_OK"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("r1_SOURCE", vm.uiState.value.recommendedKeyId)

            // Confirm SOURCE = VALID on r1 -> narrows active candidates to {r1, r2}, next key becomes r1_OK.
            val r1Source = catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE }
            pressAndWait(vm, r1Source)
            assertEquals(1, transmitCalls)
            vm.confirmTest(true)
            runCurrent()
            assertEquals(1, transmitCalls)
            assertEquals(setOf("r1", "r2"), vm.uiState.value.activeCandidateIds)
            assertEquals(PairingCandidateStatus.NARROWED, vm.uiState.value.candidateStatus)
            assertEquals(listOf("r1_OK"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("r1_OK", vm.uiState.value.recommendedKeyId)
            assertNull(vm.uiState.value.pendingNoResponseButton)

            // Switching to r2 must reuse confirmed SOURCE with traceable provenance and zero auto-transmit.
            vm.nextModel()
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertEquals(1, transmitCalls)
            assertEquals(setOf("r2_SOURCE"), vm.uiState.value.verifiedFunctions)
            val derivedOnR2 = checkNotNull(vm.uiState.value.observations["r2_SOURCE"])
            assertEquals(PairingResult.VALID, derivedOnR2.result)
            assertTrue(derivedOnR2.isDerived)
            assertEquals(
                PairingObservationOrigin(
                    remoteId = "r1",
                    buttonId = "r1_SOURCE",
                    fingerprint = pairingFingerprint(r1Source),
                    sequence = 1L
                ),
                derivedOnR2.derivedFrom
            )
            assertEquals("r2_OK", vm.uiState.value.recommendedKeyId)

            // Modifying feedback on the same signal group (re-testing r2_SOURCE as INVALID) excludes {r1, r2}
            // and auto-advances immediately to r3 without transmitting or forcing a manual Skip click.
            val r2Source = catalog.buttonsFor("r2").single { it.key == ButtonKey.SOURCE }
            pressAndWait(vm, r2Source)
            assertEquals(2, transmitCalls)
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r3" && !it.isLoading }
            assertEquals(2, transmitCalls)
            assertEquals("r3", vm.uiState.value.currentRemote?.remoteId)
            assertNull(vm.uiState.value.pendingNoResponseButton)
            assertEquals(2, vm.uiState.value.autoAdvanceNotice?.eliminatedCount)
            assertEquals(setOf("r3", "r4"), vm.uiState.value.activeCandidateIds)
            assertEquals(listOf("r3_OK"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("r3_OK", vm.uiState.value.recommendedKeyId)

            // Undoing the modified INVALID feedback restores {r1, r2} and returns to r2 without transmitting.
            vm.undoLastFeedback()
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertEquals(2, transmitCalls)
            assertEquals(setOf("r1", "r2"), vm.uiState.value.activeCandidateIds)
            assertNull(vm.uiState.value.autoAdvanceNotice)

            // Restoring all candidates lifts exclusions without transmitting or erasing confirmed badges.
            assertTrue(vm.uiState.value.canRestoreCandidates)
            vm.restoreAllCandidates()
            runCurrent()
            assertEquals(2, transmitCalls)
            assertEquals(setOf("r1", "r2", "r3", "r4"), vm.uiState.value.activeCandidateIds)
            assertEquals(PairingCandidateStatus.RESTORED, vm.uiState.value.candidateStatus)
            assertFalse(vm.uiState.value.canRestoreCandidates)

            // Manual scheme selection jumps directly to r4 without auto-transmitting.
            vm.selectModel(3)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r4" && !it.isLoading }
            assertEquals(2, transmitCalls)
            val derivedPowerUntested = vm.uiState.value.observations["r4_POWER"]
            assertNull(derivedPowerUntested)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun simulatedFailedUntestedAndMissingSignalsNeverPermanentlyExcludeCandidates() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_non_permanent_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = FourCandidateCatalog(includePartialFifthCandidate = true)
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            repo.awaitLoaded()
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var mode = "fail"
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brandA) { _, _ ->
                when (mode) {
                    "fail" -> Result.failure(java.io.IOException("disconnected"))
                    "mock" -> Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = true))
                    else -> Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = false))
                }
            }.also { store.put("vm", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            val allFive = setOf("r1", "r2", "r3", "r4", "r5")
            val r1Source = catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE }

            // 1. Send failure: records no observation and excludes nothing.
            pressAndWait(vm, r1Source)
            assertFalse(vm.uiState.value.canConfirmTest)
            assertTrue(vm.uiState.value.observations.isEmpty())
            assertEquals(allFive, vm.uiState.value.activeCandidateIds)

            // 2. Simulated send: marks simulated/untested, cannot confirm, does not derive or exclude.
            mode = "mock"
            pressAndWait(vm, r1Source)
            assertFalse(vm.uiState.value.canConfirmTest)
            vm.confirmTest(true)
            runCurrent()
            val mockObs = checkNotNull(vm.uiState.value.observations["r1_SOURCE"])
            assertTrue(mockObs.sent && mockObs.simulated)
            assertEquals(PairingResult.UNTESTED, mockObs.result)
            assertEquals(allFive, vm.uiState.value.activeCandidateIds)
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertNull(vm.uiState.value.observations["r2_SOURCE"])

            // 3. Real transmission without user confirmation: does not exclude or derive across models.
            vm.selectModel(0)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r1" && !it.isLoading }
            mode = "real"
            pressAndWait(vm, r1Source)
            assertTrue(vm.uiState.value.canConfirmTest)
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertEquals(allFive, vm.uiState.value.activeCandidateIds)
            assertNull(vm.uiState.value.observations["r2_SOURCE"])

            // 4. Missing signal (r5 lacks SOURCE -> group.unknown): confirming VALID on r1_SOURCE keeps r5 compatible.
            vm.selectModel(0)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r1" && !it.isLoading }
            pressAndWait(vm, r1Source)
            vm.confirmTest(true)
            runCurrent()
            assertEquals(setOf("r1", "r2", "r5"), vm.uiState.value.activeCandidateIds)
            assertEquals(0, vm.uiState.value.candidateMismatchCounts["r5"])

            // 5. Device non-response is never permanent: auto-advance can be undone to return to r1, retry, confirm VALID, and save.
            val r1Ok = catalog.buttonsFor("r1").single { it.key == ButtonKey.OK }
            pressAndWait(vm, r1Ok)
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertFalse("r1" in vm.uiState.value.activeCandidateIds)
            assertTrue(vm.uiState.value.canUndoFeedback)
            vm.undoLastFeedback()
            awaitUiState(vm) { it.currentRemote?.remoteId == "r1" && !it.isLoading }
            assertTrue("r1" in vm.uiState.value.activeCandidateIds)
            pressAndWait(vm, r1Ok)
            vm.confirmTest(true)
            runCurrent()
            assertTrue("r1" in vm.uiState.value.activeCandidateIds)
            assertEquals(setOf("r1_SOURCE", "r1_OK"), vm.uiState.value.verifiedFunctions)

            vm.proceedToConfirm()
            runCurrent()
            var saved: RemoteProfile? = null
            vm.saveRemote("Living Room TV") { saved = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (saved == null) delay(10) }
            }
            runCurrent()
            assertEquals("r1", saved?.id)
            assertEquals(listOf(ButtonKey.SOURCE.name, ButtonKey.OK.name), saved!!.verifiedFunctions)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun allNoResponseContradictoryFeedbackBrandSwitchLegacyDraftAndSignalChange() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_edge_cases_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = FourCandidateCatalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var transmits = 0
            fun createVm(key: String, handle: SavedStateHandle) = AddRemoteViewModel(
                catalog, repo, manager, handle
            ) { _, _ ->
                transmits++
                Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = false))
            }.also { store.put(key, it) }

            val liveHandle = SavedStateHandle()
            val vm = createVm("live", liveHandle)
            awaitUiState(vm) { !it.isLoading && it.categories.isNotEmpty() }
            vm.selectCategory(catalog.category)
            awaitUiState(vm) { !it.isLoading && it.brands.isNotEmpty() }
            vm.selectBrand(catalog.brandA)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            // 1. All no-response: first SOURCE no-response auto-advances to r3; second SOURCE no-response triggers ALL_NO_RESPONSE.
            pressAndWait(vm, catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE })
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r3" && !it.isLoading }
            pressAndWait(vm, catalog.buttonsFor("r3").single { it.key == ButtonKey.SOURCE })
            vm.confirmTest(false)
            runCurrent()
            assertEquals(PairingCandidateStatus.ALL_NO_RESPONSE, vm.uiState.value.candidateStatus)
            assertEquals(setOf("r1", "r2", "r3", "r4"), vm.uiState.value.activeCandidateIds)
            assertEquals("r3_OK", vm.uiState.value.recommendedKeyId)
            assertTrue(vm.uiState.value.canRestoreCandidates)

            // 2. Contradictory feedback: r1_SOURCE (610) = VALID and r3_OK (583) = VALID -> no candidate has both.
            vm.restartMatching()
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading && it.currentRemote?.remoteId == "r1" }
            pressAndWait(vm, catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE })
            vm.confirmTest(true)
            runCurrent()
            vm.selectModel(2)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r3" && !it.isLoading }
            pressAndWait(vm, catalog.buttonsFor("r3").single { it.key == ButtonKey.OK })
            vm.confirmTest(true)
            runCurrent()
            assertEquals(PairingCandidateStatus.CONTRADICTORY, vm.uiState.value.candidateStatus)
            assertEquals(setOf("r1", "r2", "r3"), vm.uiState.value.activeCandidateIds)
            vm.undoLastFeedback()
            runCurrent()
            assertEquals(PairingCandidateStatus.NARROWED, vm.uiState.value.candidateStatus)
            assertEquals(setOf("r1", "r2"), vm.uiState.value.activeCandidateIds)

            // 3. Brand switch: BrandB starts clean; returning to BrandA restores narrowed state with 0 auto-transmits.
            val transmitsBeforeSwitch = transmits
            vm.handleBack()
            runCurrent()
            vm.selectBrand(catalog.brandB)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading && it.selectedBrand == catalog.brandB }
            assertEquals(transmitsBeforeSwitch, transmits)
            assertEquals(PairingCandidateStatus.INITIAL, vm.uiState.value.candidateStatus)
            assertFalse(vm.uiState.value.canUndoFeedback)
            assertTrue(vm.uiState.value.observations.isEmpty())

            vm.handleBack()
            runCurrent()
            vm.selectBrand(catalog.brandA)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading && it.selectedBrand == catalog.brandA }
            assertEquals(transmitsBeforeSwitch, transmits)
            assertEquals(setOf("r1", "r2"), vm.uiState.value.activeCandidateIds)
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            assertEquals(setOf("r2_SOURCE"), vm.uiState.value.verifiedFunctions)
            assertEquals("r2_OK", vm.uiState.value.recommendedKeyId)

            // 4. Legacy v1 draft + signal change: unchanged signal restores & derives; mutated signal is discarded.
            val r1Source = catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE }
            val legacyDraft = PairingProgress(
                categoryId = 1,
                brandId = 1,
                step = AddRemoteStep.WIZARD,
                brands = mapOf(
                    "1:1" to BrandProgress(
                        remoteId = "r2",
                        verified = mapOf("r1" to mapOf("r1_SOURCE" to pairingFingerprint(r1Source)))
                    )
                )
            )
            val restoredLegacy = createVm(
                "legacy_unchanged",
                SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(legacyDraft)))
            )
            awaitUiState(restoredLegacy) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(transmitsBeforeSwitch, transmits)
            assertEquals("r2", restoredLegacy.uiState.value.currentRemote?.remoteId)
            assertEquals(setOf("r2_SOURCE"), restoredLegacy.uiState.value.verifiedFunctions)
            assertEquals("r1", restoredLegacy.uiState.value.observations["r2_SOURCE"]?.derivedFrom?.remoteId)
            assertEquals(setOf("r1", "r2"), restoredLegacy.uiState.value.activeCandidateIds)
            assertEquals("r2_OK", restoredLegacy.uiState.value.recommendedKeyId)
            assertTrue(restoredLegacy.uiState.value.canUndoFeedback)

            catalog.sourcePulseOffset = 50
            val restoredMutated = createVm(
                "legacy_mutated",
                SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(legacyDraft)))
            )
            awaitUiState(restoredMutated) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(transmitsBeforeSwitch, transmits)
            assertTrue(restoredMutated.uiState.value.verifiedFunctions.isEmpty())
            assertEquals(setOf("r1", "r2", "r3", "r4"), restoredMutated.uiState.value.activeCandidateIds)
            assertFalse(restoredMutated.uiState.value.canUndoFeedback)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun simulatedUserRequiresFewerPressesWithFeedbackDrivenRecommendations() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_press_comparison_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = FourCandidateCatalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val targets = listOf("r1", "r2", "r3", "r4")

            fun respondsTo(targetId: String, candidateButton: RemoteButton): Boolean {
                val targetButton = catalog.buttonsFor(targetId).single { it.key == candidateButton.key }
                return targetButton.toIrSignal() == candidateButton.toIrSignal()
            }

            // Strategy 1: Sequential primary-first (POWER -> SOURCE -> OK) without cross-candidate reuse.
            val sequentialPresses = targets.associateWith { targetId ->
                var presses = 0
                for (model in catalog.modelsFor(1)) {
                    val buttons = catalog.buttonsFor(model.remoteId)
                    val ordered = listOf(ButtonKey.POWER, ButtonKey.SOURCE, ButtonKey.OK).map { k ->
                        buttons.single { it.key == k }
                    }
                    var allMatched = true
                    for (btn in ordered) {
                        presses++
                        if (!respondsTo(targetId, btn)) {
                            allMatched = false
                            break
                        }
                    }
                    if (allMatched) {
                        assertEquals(targetId, model.remoteId)
                        break
                    }
                }
                presses
            }

            // Strategy 2: Static signal-group ranking ([SOURCE, OK]) stepping model-by-model without feedback reuse.
            val staticRankedPresses = targets.associateWith { targetId ->
                var presses = 0
                val allMap = catalog.modelsFor(1).associate { it.remoteId to catalog.buttonsFor(it.remoteId) }
                val staticGroups = groupPairingSignals(allMap)
                for (model in catalog.modelsFor(1)) {
                    val buttons = allMap.getValue(model.remoteId)
                    val rankedIds = rankPairingKeys(buttons, staticGroups.getValue(model.remoteId))
                    var allMatched = true
                    for (id in rankedIds) {
                        val btn = buttons.single { it.id == id }
                        presses++
                        if (!respondsTo(targetId, btn)) {
                            allMatched = false
                            break
                        }
                    }
                    if (allMatched) {
                        assertEquals(targetId, model.remoteId)
                        break
                    }
                }
                presses
            }

            // Strategy 3: Feedback-driven candidate filtering, observation reuse, and dynamic next-key recommendation.
            // Stop once active candidates narrow to 1 AND that candidate has at least 1 confirmed VALID response.
            val feedbackDrivenPresses = targets.associateWith { targetId ->
                var presses = 0
                val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brandA) { _, _ ->
                    presses++
                    Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = false))
                }.also { store.put("sim_$targetId", it) }
                awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

                while (true) {
                    val state = vm.uiState.value
                    val currentButtons = catalog.buttonsFor(checkNotNull(state.currentRemote).remoteId)
                    if (state.activeCandidateIds.size == 1 &&
                        state.currentRemote?.remoteId in state.activeCandidateIds &&
                        state.verifiedCount > 0
                    ) {
                        break
                    }
                    val nextId = checkNotNull(state.recommendedKeyId)
                    val nextButton = currentButtons.single { it.id == nextId }
                    pressAndWait(vm, nextButton)
                    val hit = respondsTo(targetId, nextButton)
                    vm.confirmTest(hit)
                    awaitUiState(vm) { !it.isLoading }
                }
                assertEquals(targetId, vm.uiState.value.currentRemote?.remoteId)
                presses
            }

            assertEquals(mapOf("r1" to 3, "r2" to 6, "r3" to 7, "r4" to 10), sequentialPresses)
            assertEquals(mapOf("r1" to 2, "r2" to 4, "r3" to 4, "r4" to 6), staticRankedPresses)
            assertEquals(mapOf("r1" to 2, "r2" to 2, "r3" to 2, "r4" to 3), feedbackDrivenPresses)
            assertTrue(feedbackDrivenPresses.values.sum() < staticRankedPresses.values.sum())
            assertTrue(staticRankedPresses.values.sum() < sequentialPresses.values.sum())
            println(
                "pressComparison sequential=${sequentialPresses.values.sum()}$sequentialPresses " +
                    "staticRanked=${staticRankedPresses.values.sum()}$staticRankedPresses " +
                    "feedbackDriven=${feedbackDrivenPresses.values.sum()}$feedbackDrivenPresses"
            )
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    private data class RecordedAcEncode(
        val protocol: Int,
        val settings: AcSettings,
        val action: AcAction
    )

    private class RecordingAcEncoder(
        private val protocols: Map<String, Int>,
        private val modesByProtocol: Map<Int, List<AcMode>>,
        private val rejectTempInModes: Set<AcMode> = setOf(AcMode.FAN)
    ) : AcSignalEncoder {
        val encoded = mutableListOf<RecordedAcEncode>()

        override suspend fun protocolFor(sourceRemoteId: String): Int? = protocols[sourceRemoteId]

        override suspend fun supportedModes(protocol: Int): List<AcMode> =
            modesByProtocol[protocol] ?: listOf(AcMode.COOL, AcMode.HEAT)

        override suspend fun availableActions(protocol: Int): Set<AcAction> = setOf(
            AcAction.POWER_ON,
            AcAction.POWER_OFF,
            AcAction.TEMP_UP,
            AcAction.TEMP_DOWN,
            AcAction.MODE,
            AcAction.FAN,
            AcAction.TIMER
        )

        override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction): Boolean {
            if ((action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) && settings.mode in rejectTempInModes) {
                return false
            }
            if (action == AcAction.TIMER && !AcTimerOptions.supports(protocol, settings)) {
                return false
            }
            return true
        }

        override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
            encoded += RecordedAcEncode(protocol, settings, action)
            val marker = protocol * 10_000 +
                (if (settings.powerOn) 1_000 else 0) +
                settings.temperature * 10 +
                (settings.counter and 1)
            val first = IrSignal.Raw(38000, intArrayOf(9000, 4500, marker, settings.mode.nativeValue + 100, action.ordinal + 200))
            return if (action == AcAction.POWER_ON) {
                val second = IrSignal.Raw(38000, intArrayOf(9000, 4500, marker + 1, settings.mode.nativeValue + 100, action.ordinal + 200))
                listOf(first, second)
            } else {
                listOf(first)
            }
        }
    }

    private class AcPairingCatalog(
        val encoder: RecordingAcEncoder
    ) : IrCatalog {
        val category = IrCategory(2, "空调", "Air conditioner", "ac")
        val brand = IrBrand(10, "示例空调", "ExampleAC", "shilikongtiao", 2)
        val models = listOf(
            IrRemoteModel("ac_1", 2, "空调", 10, "示例空调", "ExampleAC", 1, "方案1", 7),
            IrRemoteModel("ac_2", 2, "空调", 10, "示例空调", "ExampleAC", 2, "方案2", 7)
        )

        fun buttonsFor(remoteId: String): List<RemoteButton> {
            fun acBtn(action: AcAction, key: ButtonKey, icon: String? = null) = RemoteButton(
                id = "${remoteId}_ac_${action.name.lowercase()}",
                label = action.label,
                key = key,
                iconName = icon,
                sourceKeyType = action.keyType,
                acAction = action,
                rawPattern = listOf(9000, 4500, 560)
            )
            return listOf(
                acBtn(AcAction.POWER_ON, ButtonKey.POWER_ON, "power"),
                acBtn(AcAction.TEMP_UP, ButtonKey.TEMPERATURE_UP, "keyboard_arrow_up"),
                acBtn(AcAction.POWER_OFF, ButtonKey.POWER_OFF, "power"),
                acBtn(AcAction.TEMP_DOWN, ButtonKey.TEMPERATURE_DOWN, "keyboard_arrow_down"),
                acBtn(AcAction.MODE, ButtonKey.MODE, "tune"),
                acBtn(AcAction.FAN, ButtonKey.FAN_SPEED, "air"),
                acBtn(AcAction.TIMER, ButtonKey.TIMER, "timer")
            )
        }

        override suspend fun getCategories() = listOf(category)
        override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
        override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
            val keys = buttonsFor(remoteId)
            return keys[0] to keys[1]
        }
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
            val protocol = encoder.protocolFor(model.remoteId)
            return RemoteProfile(
                id = "saved_${model.remoteId}",
                name = customName?.takeIf { it.isNotBlank() } ?: model.modelName,
                brand = model.brandCn,
                brandIdx = model.brandIdx,
                category = DeviceCategory.AC,
                sourceRemoteId = model.remoteId,
                acProtocolId = protocol,
                buttons = buttonsFor(model.remoteId)
            )
        }
        override suspend fun initialAcTrialSettings(model: IrRemoteModel): AcSettings? {
            val protocol = encoder.protocolFor(model.remoteId) ?: return null
            val modes = encoder.supportedModes(protocol)
            val initialMode = if (AcMode.COOL in modes || modes.isEmpty()) AcMode.COOL else modes.first()
            return AcSettings(mode = initialMode)
        }
        override suspend fun prepareAcTrialStep(
            model: IrRemoteModel,
            button: RemoteButton,
            currentSettings: AcSettings
        ): AcTrialStepResult {
            val action = checkNotNull(button.acAction)
            val protocol = checkNotNull(encoder.protocolFor(model.remoteId))
            return prepareStatefulAcTrialStep(encoder, protocol, currentSettings, action)
        }
    }

    @Test fun acPairingAdvancesIncrementallyWithSharedRulesCandidateIsolationAndFormalDataIsolation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_ac_incremental_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val encoder = RecordingAcEncoder(
                protocols = mapOf("ac_1" to 628, "ac_2" to 637),
                modesByProtocol = mapOf(
                    628 to listOf(AcMode.COOL, AcMode.HEAT, AcMode.FAN),
                    637 to listOf(AcMode.HEAT, AcMode.AUTO)
                )
            )
            val catalog = AcPairingCatalog(encoder)
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            repo.awaitLoaded()
            val formalRemote = RemoteProfile(
                id = "existing_formal_ac",
                name = "Bedroom AC",
                category = DeviceCategory.AC,
                sourceRemoteId = "ac_1",
                acProtocolId = 628,
                acSettings = AcSettings(temperature = 22, mode = AcMode.HEAT, counter = 1)
            )
            repo.saveRemote(formalRemote)
            val formalBaseline = checkNotNull(repo.getRemote(formalRemote.id))
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }

            // Direct IrDatabaseRepository stateful trial path reuses advanceAcState & counter parity.
            val dbRepo = IrDatabaseRepository(context, encoder)
            val directBtn = catalog.buttonsFor("ac_1").single { it.acAction == AcAction.TEMP_UP }
            val step1 = dbRepo.prepareAcTrialStep(catalog.models[0], directBtn, AcSettings(temperature = 26, counter = 0))
            assertTrue(step1 is AcTrialStepResult.Ready)
            step1 as AcTrialStepResult.Ready
            assertEquals(27, step1.targetSettings.temperature)
            assertEquals(0, step1.targetSettings.counter)
            assertEquals(1, step1.committedSettings.counter)
            val blockedMax = dbRepo.prepareAcTrialStep(catalog.models[0], directBtn, AcSettings(temperature = 30, counter = 1))
            assertTrue(blockedMax is AcTrialStepResult.Blocked)
            assertEquals(AcUnavailableReason.TEMPERATURE_MAXIMUM, (blockedMax as AcTrialStepResult.Blocked).reason)
            encoder.encoded.clear()

            val transmitted = mutableListOf<List<IrSignal>>()
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brand) { signals, _ ->
                transmitted += signals
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("ac_vm", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            encoder.encoded.clear()
            assertEquals(0, transmitted.size)
            assertEquals(AcSettings(temperature = 26, mode = AcMode.COOL), vm.uiState.value.acTrialState?.settings)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)

            val ac1Buttons = catalog.buttonsFor("ac_1")
            fun ac1Key(action: AcAction) = ac1Buttons.single { it.acAction == action }

            // Consecutive Up, Up, Down from 26°C -> encoder receives 27, 28, 27°C with alternating counter 0, 1, 0.
            pressAndWait(vm, ac1Key(AcAction.TEMP_UP))
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, vm.uiState.value.acTrialState?.status)
            assertTrue(vm.uiState.value.canConfirmTest)
            assertTrue(vm.uiState.value.verifiedFunctions.isEmpty())
            // User confirms effective -> status distinguishes confirmed from sent without re-transmitting.
            vm.confirmTest(true)
            runCurrent()
            assertEquals(1, transmitted.size)
            assertEquals(AcTrialStatus.CONFIRMED_EFFECTIVE, vm.uiState.value.acTrialState?.status)
            assertEquals(setOf(ac1Key(AcAction.TEMP_UP).id), vm.uiState.value.verifiedFunctions)

            pressAndWait(vm, ac1Key(AcAction.TEMP_UP))
            assertEquals(28, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, vm.uiState.value.acTrialState?.status)

            pressAndWait(vm, ac1Key(AcAction.TEMP_DOWN))
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, vm.uiState.value.acTrialState?.status)

            assertEquals(listOf(27, 28, 27), encoder.encoded.map { it.settings.temperature })
            assertEquals(listOf(0, 1, 0), encoder.encoded.map { it.settings.counter })
            assertEquals(listOf(AcAction.TEMP_UP, AcAction.TEMP_UP, AcAction.TEMP_DOWN), encoder.encoded.map { it.action })
            assertEquals(3, transmitted.size)

            // Supported modes (COOL -> HEAT -> FAN), action restriction in FAN, POWER_OFF, and 2-frame POWER_ON parity.
            pressAndWait(vm, ac1Key(AcAction.MODE))
            assertEquals(AcMode.HEAT, encoder.encoded.last().settings.mode)
            assertEquals(AcMode.HEAT, vm.uiState.value.acTrialState?.settings?.mode)
            pressAndWait(vm, ac1Key(AcAction.MODE))
            assertEquals(AcMode.FAN, encoder.encoded.last().settings.mode)
            val transmitsBeforeRestricted = transmitted.size
            pressAndWait(vm, ac1Key(AcAction.TEMP_UP))
            assertEquals(transmitsBeforeRestricted, transmitted.size)
            assertEquals(AcMode.FAN, vm.uiState.value.acTrialState?.settings?.mode)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertNotNull(vm.uiState.value.error)

            pressAndWait(vm, ac1Key(AcAction.MODE))
            assertEquals(AcMode.COOL, encoder.encoded.last().settings.mode)
            pressAndWait(vm, ac1Key(AcAction.POWER_OFF))
            assertFalse(encoder.encoded.last().settings.powerOn)
            assertEquals(false, vm.uiState.value.acTrialState?.settings?.powerOn)
            val counterAfterOff = checkNotNull(vm.uiState.value.acTrialState?.settings?.counter)
            pressAndWait(vm, ac1Key(AcAction.POWER_ON))
            assertTrue(encoder.encoded.last().settings.powerOn)
            assertEquals(2, transmitted.last().size)
            assertEquals((counterAfterOff + 2) and 1, vm.uiState.value.acTrialState?.settings?.counter)

            // ac_2 was excluded when ac_1 TEMP_UP matched; nextModel() stays on active ac_1, while manual selectModel(1) still opens ac_2.
            val transmitsBeforeSwitch = transmitted.size
            assertEquals(setOf("ac_1"), vm.uiState.value.activeCandidateIds)
            vm.nextModel()
            runCurrent()
            assertEquals("ac_1", vm.uiState.value.currentRemote?.remoteId)
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_2" && !it.isLoading }
            assertEquals(transmitsBeforeSwitch, transmitted.size)
            assertEquals(AcSettings(temperature = 26, mode = AcMode.HEAT), vm.uiState.value.acTrialState?.settings)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)

            val ac2TempUp = catalog.buttonsFor("ac_2").single { it.acAction == AcAction.TEMP_UP }
            pressAndWait(vm, ac2TempUp)
            assertEquals(637, encoder.encoded.last().protocol)
            assertEquals(27, encoder.encoded.last().settings.temperature)
            assertEquals(AcMode.HEAT, encoder.encoded.last().settings.mode)
            assertEquals(0, encoder.encoded.last().settings.counter)

            // Switch back to active candidate ac_1 via prevModel(): 0 auto-transmits, restores ac_1's session trial state.
            val transmitsBeforeReturn = transmitted.size
            vm.prevModel()
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_1" && !it.isLoading }
            assertEquals(transmitsBeforeReturn, transmitted.size)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcMode.COOL, vm.uiState.value.acTrialState?.settings?.mode)
            assertTrue(vm.uiState.value.acTrialState?.settings?.powerOn == true)

            // Before save confirmation, formal repository data is completely isolated and untouched.
            assertEquals(listOf(formalBaseline), repo.remotes.value)
            vm.proceedToConfirm()
            runCurrent()
            assertEquals(listOf(formalBaseline), repo.remotes.value)
            assertEquals(transmitsBeforeReturn, transmitted.size)

            // Back from CONFIRM -> WIZARD keeps session trial state without auto-transmitting.
            assertTrue(vm.handleBack())
            runCurrent()
            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(transmitsBeforeReturn, transmitted.size)

            // Confirm save writes only the new remote; existing formal remote stays untouched.
            vm.proceedToConfirm()
            runCurrent()
            var saved: RemoteProfile? = null
            vm.saveRemote("Living Room AC") { saved = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (saved == null) delay(10) }
            }
            runCurrent()
            assertEquals("saved_ac_1", saved?.id)
            assertEquals(27, saved?.acSettings?.temperature)
            assertEquals(AcMode.COOL, saved?.acSettings?.mode)
            assertEquals(true, saved?.acSettings?.powerOn)
            assertEquals(formalBaseline, repo.getRemote("existing_formal_ac"))
            assertEquals(22, repo.getRemote("existing_formal_ac")?.acSettings?.temperature)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun acPairingGuardsFailureCancellationStaleCallbackRetryUpperBoundDemoAndExit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_ac_guards_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val encoder = RecordingAcEncoder(
                protocols = mapOf("ac_1" to 628, "ac_2" to 637),
                modesByProtocol = mapOf(
                    628 to listOf(AcMode.COOL, AcMode.HEAT),
                    637 to listOf(AcMode.COOL, AcMode.HEAT)
                )
            )
            val catalog = AcPairingCatalog(encoder)
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            repo.awaitLoaded()
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }

            var sendMode = "fail"
            var lateEntered: CompletableDeferred<Unit>? = null
            var lateGate: CompletableDeferred<Result<TransmissionReceipt>>? = null
            var transmitCalls = 0
            val handle = SavedStateHandle()
            fun createVm(key: String, savedHandle: SavedStateHandle = handle) = AddRemoteViewModel(
                catalog, repo, manager, savedHandle
            ) { _, _ ->
                transmitCalls++
                when (sendMode) {
                    "fail" -> Result.failure(java.io.IOException("tx_error"))
                    "late" -> {
                        lateEntered?.complete(Unit)
                        val gate = checkNotNull(lateGate)
                        withContext(NonCancellable) { gate.await() }
                    }
                    "mock" -> Result.success(TransmissionReceipt(simulated = true))
                    else -> Result.success(TransmissionReceipt(simulated = false))
                }
            }.also { store.put(key, it) }

            val vm = createVm("live")
            awaitUiState(vm) { !it.isLoading && it.categories.isNotEmpty() }
            vm.selectCategory(catalog.category)
            awaitUiState(vm) { !it.isLoading && it.brands.isNotEmpty() }
            vm.selectBrand(catalog.brand)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            val ac1TempUp = catalog.buttonsFor("ac_1").single { it.acAction == AcAction.TEMP_UP }
            val ac1PowerOff = catalog.buttonsFor("ac_1").single { it.acAction == AcAction.POWER_OFF }

            // 1. Failed send must not advance temperature or counter.
            pressAndWait(vm, ac1TempUp)
            assertEquals(1, transmitCalls)
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(0, vm.uiState.value.acTrialState?.settings?.counter)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)
            assertFalse(vm.uiState.value.canConfirmTest)

            // Subsequent successful send still targets 27°C with counter 0.
            sendMode = "real"
            pressAndWait(vm, ac1TempUp)
            assertEquals(27, encoder.encoded.last().settings.temperature)
            assertEquals(0, encoder.encoded.last().settings.counter)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(1, vm.uiState.value.acTrialState?.settings?.counter)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, vm.uiState.value.acTrialState?.status)
            // Confirm 27°C effective so ac_1 remains the active candidate while testing later stateful retries below.
            vm.confirmTest(true)
            runCurrent()

            // 2. Cancelled / stale late callback must not advance state or counter.
            sendMode = "late"
            lateEntered = CompletableDeferred()
            lateGate = CompletableDeferred()
            vm.testSignal(ac1TempUp)
            withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    while (!lateEntered!!.isCompleted) {
                        runCurrent()
                        delay(5)
                    }
                }
            }
            assertTrue(vm.uiState.value.isSendingTest)
            vm.onScreenStopped()
            runCurrent()
            assertFalse(vm.uiState.value.isSendingTest)
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_2" && !it.isLoading }
            lateGate.complete(Result.success(TransmissionReceipt(simulated = false)))
            runCurrent()
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)
            vm.prevModel()
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_1" && !it.isLoading }
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(1, vm.uiState.value.acTrialState?.settings?.counter)
            assertFalse(vm.uiState.value.canConfirmTest)

            // 3. No response reverts baseline while keeping counter parity, allowing retry of the same target.
            sendMode = "real"
            pressAndWait(vm, ac1TempUp)
            assertEquals(28, encoder.encoded.last().settings.temperature)
            assertEquals(1, encoder.encoded.last().settings.counter)
            vm.confirmTest(false)
            runCurrent()
            assertEquals(AcTrialStatus.NO_RESPONSE, vm.uiState.value.acTrialState?.status)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(0, vm.uiState.value.acTrialState?.settings?.counter)
            assertEquals(ac1TempUp, vm.uiState.value.pendingNoResponseButton)

            vm.retryNoResponse()
            awaitUiState(vm) { !it.isSendingTest && it.canConfirmTest }
            assertEquals(28, encoder.encoded.last().settings.temperature)
            assertEquals(0, encoder.encoded.last().settings.counter)
            assertEquals(AcTrialStatus.SENT_UNCONFIRMED, vm.uiState.value.acTrialState?.status)
            vm.confirmTest(true)
            runCurrent()
            assertEquals(AcTrialStatus.CONFIRMED_EFFECTIVE, vm.uiState.value.acTrialState?.status)

            // 4. Upper bound (30°C): reaching 30°C allows retry on no-response, then blocks further TEMP_UP without sending.
            pressAndWait(vm, ac1TempUp) // 29°C
            pressAndWait(vm, ac1TempUp) // 30°C
            assertEquals(30, encoder.encoded.last().settings.temperature)
            vm.confirmTest(false)
            runCurrent()
            assertEquals(29, vm.uiState.value.acTrialState?.settings?.temperature)
            vm.retryNoResponse()
            awaitUiState(vm) { !it.isSendingTest && it.canConfirmTest }
            assertEquals(30, encoder.encoded.last().settings.temperature)
            vm.confirmTest(true)
            runCurrent()
            assertEquals(30, vm.uiState.value.acTrialState?.settings?.temperature)
            val callsAtMax = transmitCalls
            val encodedAtMax = encoder.encoded.size
            vm.testSignal(ac1TempUp)
            runCurrent()
            assertEquals(callsAtMax, transmitCalls)
            assertEquals(encodedAtMax, encoder.encoded.size)
            assertEquals(UiText.Resource(R.string.control_reason_temperature_maximum), vm.uiState.value.error)

            // 5. Real vs simulated channel isolation: switching channels never auto-transmits or leaks state.
            sendMode = "mock"
            manager.setForceMockMode(true)
            runCurrent()
            assertEquals(callsAtMax, transmitCalls)
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(true, vm.uiState.value.acTrialState?.simulated)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)

            pressAndWait(vm, ac1TempUp)
            assertEquals(27, encoder.encoded.last().settings.temperature)
            assertEquals(0, encoder.encoded.last().settings.counter)
            assertEquals(AcTrialStatus.SIMULATED, vm.uiState.value.acTrialState?.status)
            assertFalse(vm.uiState.value.canConfirmTest)

            val callsAfterMock = transmitCalls
            sendMode = "real"
            manager.setForceMockMode(false)
            runCurrent()
            assertEquals(callsAfterMock, transmitCalls)
            assertEquals(30, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(false, vm.uiState.value.acTrialState?.simulated)
            assertEquals(AcTrialStatus.CONFIRMED_EFFECTIVE, vm.uiState.value.acTrialState?.status)

            // Power off does not auto-resend on switch or back.
            pressAndWait(vm, ac1PowerOff)
            assertEquals(false, vm.uiState.value.acTrialState?.settings?.powerOn)
            val callsAfterPowerOff = transmitCalls

            // 6. Back out of wizard and re-enter resets ephemeral AC trial state with 0 auto-transmits.
            assertTrue(vm.handleBack())
            runCurrent()
            assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
            assertNull(vm.uiState.value.acTrialState)
            assertEquals(callsAfterPowerOff, transmitCalls)

            vm.selectBrand(catalog.brand)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(callsAfterPowerOff, transmitCalls)
            assertEquals(26, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(true, vm.uiState.value.acTrialState?.settings?.powerOn)
            assertEquals(AcTrialStatus.INITIAL, vm.uiState.value.acTrialState?.status)

            // 7. Process/re-entry restoration starts ephemeral AC trial fresh with 0 auto-transmits.
            pressAndWait(vm, ac1TempUp)
            val callsBeforeReentry = transmitCalls
            val serialized = checkNotNull(handle.get<String>("pairing_progress"))
            val recreated = createVm("recreated", SavedStateHandle(mapOf("pairing_progress" to serialized)))
            awaitUiState(recreated) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals(callsBeforeReentry, transmitCalls)
            assertEquals(26, recreated.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.INITIAL, recreated.uiState.value.acTrialState?.status)

            // 8. Full reset and re-entry resets ephemeral AC trial state with 0 auto-transmits.
            vm.reset()
            awaitUiState(vm) { it.step == AddRemoteStep.CATEGORY && !it.isLoading }
            assertNull(vm.uiState.value.acTrialState)
            assertEquals(callsBeforeReentry, transmitCalls)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun acInitialTrialNoResponseCascadesIdenticalProtocolAndAutoAdvances() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_ac_cascade_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val encoder = RecordingAcEncoder(
                protocols = mapOf("ac_1" to 628, "ac_2" to 628, "ac_3" to 637),
                modesByProtocol = mapOf(
                    628 to listOf(AcMode.COOL, AcMode.HEAT),
                    637 to listOf(AcMode.COOL, AcMode.HEAT)
                )
            )
            val category = IrCategory(2, "空调", "Air conditioner", "ac")
            val brand = IrBrand(10, "示例空调", "ExampleAC", "shilikongtiao", 3)
            val models = listOf(
                IrRemoteModel("ac_1", 2, "空调", 10, "示例空调", "ExampleAC", 1, "方案1", 3),
                IrRemoteModel("ac_2", 2, "空调", 10, "示例空调", "ExampleAC", 2, "方案2", 3),
                IrRemoteModel("ac_3", 2, "空调", 10, "示例空调", "ExampleAC", 3, "方案3", 3)
            )
            fun buttonsFor(remoteId: String): List<RemoteButton> = listOf(
                RemoteButton("${remoteId}_ac_power_on", AcAction.POWER_ON.label, key = ButtonKey.POWER_ON,
                    sourceKeyType = AcAction.POWER_ON.keyType, acAction = AcAction.POWER_ON, rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("${remoteId}_ac_temp_up", AcAction.TEMP_UP.label, key = ButtonKey.TEMPERATURE_UP,
                    sourceKeyType = AcAction.TEMP_UP.keyType, acAction = AcAction.TEMP_UP, rawPattern = listOf(9000, 4500, 561)),
                RemoteButton("${remoteId}_ac_power_off", AcAction.POWER_OFF.label, key = ButtonKey.POWER_OFF,
                    sourceKeyType = AcAction.POWER_OFF.keyType, acAction = AcAction.POWER_OFF, rawPattern = listOf(9000, 4500, 562))
            )
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(category)
                override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
                override suspend fun getTestKeysForRemote(remoteId: String) = buttonsFor(remoteId).let { it[0] to it[1] }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                    id = model.remoteId,
                    name = customName ?: model.modelName,
                    category = DeviceCategory.AC,
                    sourceRemoteId = model.remoteId,
                    acProtocolId = encoder.protocolFor(model.remoteId),
                    buttons = buttonsFor(model.remoteId)
                )
                override suspend fun initialAcTrialSettings(model: IrRemoteModel) = AcSettings(mode = AcMode.COOL)
                override suspend fun prepareAcTrialStep(
                    model: IrRemoteModel,
                    button: RemoteButton,
                    currentSettings: AcSettings
                ) = prepareStatefulAcTrialStep(
                    encoder = encoder,
                    protocol = checkNotNull(encoder.protocolFor(model.remoteId)),
                    base = currentSettings,
                    action = checkNotNull(button.acAction)
                )
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var transmits = 0
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
                transmits++
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("ac_cascade", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals("ac_1", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(setOf("ac_1", "ac_2", "ac_3"), vm.uiState.value.activeCandidateIds)

            // Initial POWER_ON no-response eliminates BOTH ac_1 and identical-protocol ac_2 and jumps straight to ac_3.
            pressAndWait(vm, buttonsFor("ac_1").first())
            assertEquals(1, transmits)
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_3" && !it.isLoading }
            assertEquals(1, transmits)
            assertEquals(setOf("ac_3"), vm.uiState.value.activeCandidateIds)
            assertEquals(2, vm.uiState.value.autoAdvanceNotice?.eliminatedCount)
            assertNull(vm.uiState.value.nextActiveCandidateIndex())
            assertNull(vm.uiState.value.prevActiveCandidateIndex())

            // Undoing restores all 3 AC candidates and returns to ac_1 with 0 extra transmits.
            assertTrue(vm.undoLastFeedback())
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_1" && !it.isLoading }
            assertEquals(1, transmits)
            assertEquals(setOf("ac_1", "ac_2", "ac_3"), vm.uiState.value.activeCandidateIds)

            // Re-eliminate ac_1/ac_2 -> jump to ac_3 -> verify ac_3 POWER_ON -> converged ready-to-save banner active.
            pressAndWait(vm, buttonsFor("ac_1").first())
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "ac_3" && !it.isLoading }
            pressAndWait(vm, buttonsFor("ac_3").first())
            vm.confirmTest(true)
            runCurrent()
            assertTrue(vm.uiState.value.isConvergedReadyToSave)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun emptyAndCustomCategoriesAreFilteredAndStbBrandKindFilterSeparatesOperators() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_cat_stb_filter_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val tvCat = IrCategory(1, "电视", "TV", "tv")
            val stbCat = IrCategory(5, "机顶盒", "STB", "stb")
            val iptvCat = IrCategory(10, "IPTV", "IPTV", "ipt")
            val emptyPurifier = IrCategory(12, "空气净化器", "Air Purifier", "purifier")
            val emptyVacuum = IrCategory(13, "扫地机器人", "Robot Vacuum", "vacuum")
            val customCat = IrCategory(99, "自定义", "Custom", "custom")
            val stbBrands = listOf(
                IrBrand(130, "广东", "Guangdong", "guangdong", 53),
                IrBrand(109, "山东", "Shandong", "shandong", 39),
                IrBrand(58, "创维", "Skyworth", "chuangwei", 32),
                IrBrand(30, "华为", "Huawei", "huawei", 17)
            )
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(tvCat, stbCat, iptvCat, emptyPurifier, emptyVacuum, customCat)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> {
                    val base = when (categoryId) {
                        5, 10 -> stbBrands
                        1 -> listOf(IrBrand(58, "创维", "Skyworth", "chuangwei", 5))
                        else -> emptyList()
                    }
                    return if (searchQuery.isBlank()) base else base.filter {
                        it.nameCn.contains(searchQuery, ignoreCase = true) ||
                            it.nameEn.contains(searchQuery, ignoreCase = true)
                    }
                }
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = emptyList<IrRemoteModel>()
                override suspend fun getTestKeysForRemote(remoteId: String) = null to null
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(model.remoteId, "test")
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager).also { store.put("filter", it) }

            awaitUiState(vm) { !it.isLoading && it.categories.isNotEmpty() }
            assertEquals(listOf(tvCat, stbCat, iptvCat), vm.uiState.value.categories)

            vm.selectCategory(stbCat)
            awaitUiState(vm) { it.step == AddRemoteStep.BRAND && !it.isLoading }
            assertEquals(BrandKindFilter.ALL, vm.uiState.value.brandKindFilter)
            assertEquals(4, vm.uiState.value.brands.size)

            vm.setBrandKindFilter(BrandKindFilter.BROADCAST_OPERATOR)
            awaitUiState(vm) { it.brandKindFilter == BrandKindFilter.BROADCAST_OPERATOR && it.brands.size == 2 }
            assertTrue(vm.uiState.value.brands.all { it.isBroadcastOperator })
            assertEquals(setOf(130, 109), vm.uiState.value.brands.map { it.brandIdx }.toSet())

            vm.setBrandKindFilter(BrandKindFilter.HARDWARE_MANUFACTURER)
            awaitUiState(vm) { it.brandKindFilter == BrandKindFilter.HARDWARE_MANUFACTURER && it.brands.size == 2 }
            assertTrue(vm.uiState.value.brands.all { it.brandKind == IrBrandKind.HARDWARE_MANUFACTURER })
            assertEquals(setOf(58, 30), vm.uiState.value.brands.map { it.brandIdx }.toSet())

            // Searching keeps the active kind filter.
            vm.searchBrand("创")
            awaitUiState(vm) { !it.isLoading && it.brandSearchQuery == "创" }
            assertEquals(listOf(58), vm.uiState.value.brands.map { it.brandIdx })
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun captureToMatchIdentifiesCandidatesAndNavigatesDirectlyToWizard() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_capture_match_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val capturedRaw = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560), captureSource = CaptureSource.HARDWARE)
            var nextCaptureResult: Result<IrSignal.Raw> = Result.success(capturedRaw)
            val fakePhysicalLearner = object : org.qinyan.rimoat.hardware.learning.IrLearner {
                override val type = org.qinyan.rimoat.hardware.learning.LearnerType.HUAWEI_OEM
                override val isAvailable = kotlinx.coroutines.flow.MutableStateFlow(true)
                override val state = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.hardware.learning.LearningState>(
                    org.qinyan.rimoat.hardware.learning.LearningState.Idle
                )
                override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> = nextCaptureResult
                override fun cancel() { state.value = org.qinyan.rimoat.hardware.learning.LearningState.Idle }
            }
            val learnerManager = org.qinyan.rimoat.hardware.learning.IrLearnerManager(
                context = null,
                scope = backgroundScope,
                builtInLearnerProvider = { fakePhysicalLearner }
            )
            val tvCat = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(58, "创维", "Skyworth", "chuangwei", 2)
            val matchedModels = listOf(
                IrRemoteModel("R_tv_58_1", 1, "电视", 58, "创维", "Skyworth", 1, "M1", 2),
                IrRemoteModel("R_tv_58_2", 1, "电视", 58, "创维", "Skyworth", 2, "M2", 2)
            )
            var matchResults: List<IrSignalMatchCandidate> = emptyList()
            val seenScopes = mutableListOf<Pair<Int?, Int?>>()
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(tvCat)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = matchedModels
                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                    val p = RemoteButton("${remoteId}_power", "电源", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))
                    return p to null
                }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                    id = model.remoteId,
                    name = customName ?: model.modelName,
                    brand = model.brandCn,
                    brandIdx = model.brandIdx,
                    category = DeviceCategory.TV,
                    sourceRemoteId = model.remoteId,
                    buttons = listOf(
                        RemoteButton("${model.remoteId}_power", "电源", key = ButtonKey.POWER,
                            rawPattern = listOf(9000, 4500, if (model.modelId == 1) 560 else 580))
                    )
                )
                override suspend fun matchCapturedSignal(
                    signal: IrSignal.Raw,
                    categoryId: Int?,
                    brandIdx: Int?,
                    limit: Int
                ): List<IrSignalMatchCandidate> {
                    seenScopes += categoryId to brandIdx
                    return matchResults
                }
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(
                irDbRepository = catalog,
                remoteRepository = repo,
                transmitterManager = manager,
                learnerManager = learnerManager
            ).also { store.put("capture_match", it) }

            awaitUiState(vm) {
                !it.isLoading &&
                    it.categories.isNotEmpty() &&
                    learnerManager.learnerType.value == org.qinyan.rimoat.hardware.learning.LearnerType.HUAWEI_OEM &&
                    learnerManager.isAvailable.value
            }

            // 1. Timeout shows CaptureMatchState.Timeout cleanly.
            nextCaptureResult = Result.failure(org.qinyan.rimoat.hardware.learning.LearningTimeoutException())
            vm.startCaptureMatch()
            awaitUiState(vm) { it.captureMatchState == CaptureMatchState.Timeout }
            vm.dismissCaptureMatch()
            assertEquals(CaptureMatchState.Idle, vm.uiState.value.captureMatchState)

            // 2. Empty match shows CaptureMatchState.NoMatch.
            nextCaptureResult = Result.success(capturedRaw)
            matchResults = emptyList()
            vm.startCaptureMatch()
            awaitUiState(vm) { it.captureMatchState == CaptureMatchState.NoMatch }
            assertEquals(null to null, seenScopes.last())

            // 3. Matched candidates jump straight to WIZARD and Back returns cleanly to CATEGORY.
            matchResults = matchedModels.mapIndexed { idx, model ->
                IrSignalMatchCandidate(model = model, score = 0.98f - idx * 0.05f, matchedKeyName = "电源", matchedKeyType = 800)
            }
            vm.startCaptureMatch()
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading && it.captureMatchState == CaptureMatchState.Idle }
            assertTrue(vm.uiState.value.isCaptureMatchedSession)
            assertEquals(matchedModels, vm.uiState.value.remotes)
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.captureMatchReturnStep)

            assertTrue(vm.handleBack())
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertFalse(vm.uiState.value.isCaptureMatchedSession)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun capturedIdentityFollowsSwitchesAndFeedbackWithoutChangingSearchScope() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_identity").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        val repo = RemoteRepository(context, backgroundScope)
        val manager = IrTransmitterManager(context, backgroundScope)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        try {
            val receiver = object : org.qinyan.rimoat.hardware.learning.IrLearner {
                override val type = org.qinyan.rimoat.hardware.learning.LearnerType.USB_TIQIAA
                override val isAvailable = kotlinx.coroutines.flow.MutableStateFlow(true)
                override val state = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.hardware.learning.LearningState>(
                    org.qinyan.rimoat.hardware.learning.LearningState.Idle
                )
                override suspend fun startLearning(timeoutSeconds: Int) = Result.success(
                    IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560), CaptureSource.HARDWARE)
                )
                override fun cancel() = Unit
            }
            val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, backgroundScope) { receiver }
            val base = Catalog()
            val stb = IrCategory(5, "机顶盒", "STB", "stb")
            val tv = base.getRemotesForBrand(1, 1).first().copy(modelName = "TV-A1")
            val box = IrRemoteModel("box", 5, "机顶盒", 2, "乙", "B", 42, "BX-42", 1)
            val other = box.copy(remoteId = "other", brandIdx = 1745, brandCn = "", brandEn = "", modelName = "")
            val queries = mutableListOf<Pair<Int?, Int?>>()
            fun trialButton(id: String) = base.button(id).copy(
                key = ButtonKey.POWER,
                rawPattern = listOf(9000, 4500, 560, if (id == tv.remoteId) 1690 else 560, 560)
            )
            val catalog = object : IrCatalog by base {
                override suspend fun getCategories() = listOf(base.category, stb)
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                    RemoteProfile(model.remoteId, customName ?: "test", buttons = listOf(trialButton(model.remoteId)))
                override suspend fun getCategoriesForBrand(brandIdx: Int) = getCategories()
                override suspend fun matchCapturedSignal(
                    signal: IrSignal.Raw, categoryId: Int?, brandIdx: Int?, limit: Int
                ): List<IrSignalMatchCandidate> {
                    queries += categoryId to brandIdx
                    return listOf(tv, box, other).filter {
                        (categoryId == null || it.categoryId == categoryId) &&
                            (brandIdx == null || it.brandIdx == brandIdx)
                    }.map { IrSignalMatchCandidate(it, 1f, "Power", 800) }
                }
                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                    if (remoteId == other.remoteId && entered.complete(Unit)) {
                        withContext(NonCancellable) { release.await() }
                    }
                    return trialButton(remoteId) to null
                }
            }
            val handle = SavedStateHandle()
            fun createVm(brand: IrBrand? = null) = AddRemoteViewModel(
                catalog, repo, manager, handle, initialBrand = brand, learnerManager = learner
            ) { _, _ -> Result.success(TransmissionReceipt(simulated = false)) }.also { store.put("identity", it) }
            val vm = createVm()
            awaitUiState(vm) { !it.isLoading && learner.isAvailable.value && learner.learnerType.value == receiver.type }
            vm.startCaptureMatch()
            awaitUiState(vm) { it.currentRemote == tv && !it.isLoading }
            vm.selectModel(other.remoteId)
            entered.await()
            vm.selectModel(box.remoteId)
            awaitUiState(vm) { it.currentRemote == box && !it.isLoading }
            release.complete(Unit)
            runCurrent()
            assertEquals(stb, vm.uiState.value.selectedCategory)
            assertEquals(box.brandIdx, vm.uiState.value.selectedBrand?.brandIdx)
            assertEquals("B BX-42", vm.uiState.value.defaultRemoteName?.resolve(context))
            assertEquals(trialButton(box.remoteId), vm.uiState.value.primaryTestKey)
            vm.selectModel(other.remoteId)
            awaitUiState(vm) { it.currentRemote == other && !it.isLoading }
            assertEquals(context.getString(R.string.screen_default_remote_name,
                context.getString(R.string.screen_other_brand), context.getString(R.string.screen_category_set_top_box)),
                vm.uiState.value.defaultRemoteName?.resolve(context))
            vm.selectModel(tv.remoteId)
            awaitUiState(vm) { it.currentRemote == tv && !it.isLoading }
            assertEquals("A TV-A1", vm.uiState.value.defaultRemoteName?.resolve(context))
            pressAndWait(vm, trialButton(tv.remoteId))
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote == box && !it.isLoading }
            assertEquals(stb, vm.uiState.value.selectedCategory)
            assertEquals("B BX-42", vm.uiState.value.defaultRemoteName?.resolve(context))
            assertTrue(vm.undoLastFeedback())
            awaitUiState(vm) { it.currentRemote == tv }
            vm.proceedToConfirm()
            val name = "Home  客厅"
            vm.updateCustomName(name)
            assertTrue(vm.handleBack())
            vm.selectModel(box.remoteId)
            awaitUiState(vm) { it.currentRemote == box }
            vm.proceedToConfirm()
            vm.onScreenStopped()
            val restored = createVm()
            awaitUiState(restored) { it.step == AddRemoteStep.CONFIRM && !it.isLoading }
            assertEquals(box, restored.uiState.value.currentRemote)
            assertEquals(stb, restored.uiState.value.selectedCategory)
            assertEquals(name, restored.uiState.value.customRemoteName)
            assertNull(restored.uiState.value.defaultRemoteName)
            assertTrue(restored.handleBack())
            restored.startCaptureMatch()
            awaitUiState(restored) { it.currentRemote == tv && !it.isLoading }
            assertEquals(List(3) { null to null }, queries)
            assertTrue(restored.handleBack())
            assertNull(restored.uiState.value.selectedCategory)
            assertNull(restored.uiState.value.selectedBrand)
            restored.selectCategory(base.category)
            awaitUiState(restored) { !it.isLoading }
            restored.searchBrand("A")
            awaitUiState(restored) { !it.isLoading }
            restored.startCaptureMatch()
            awaitUiState(restored) { it.currentRemote == tv && !it.isLoading }
            assertEquals(1 to null, queries.last())
            restored.restartMatching()
            awaitUiState(restored) { it.currentRemote == tv && !it.isLoading }
            assertTrue(restored.handleBack())
            assertEquals(AddRemoteStep.BRAND, restored.uiState.value.step)
            assertEquals("A", restored.uiState.value.brandSearchQuery)
            assertNull(restored.uiState.value.selectedBrand)
            restored.selectBrand(base.brands.first())
            awaitUiState(restored) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals("", restored.uiState.value.customRemoteName)
            val locked = base.brands.first()
            restored.startFromBrand(locked)
            awaitUiState(restored) { !it.isLoading }
            restored.startCaptureMatch()
            awaitUiState(restored) { it.currentRemote == tv && !it.isLoading }
            assertEquals(null to locked.brandIdx, queries.last())
            restored.onScreenStopped()
            val lockedRestore = createVm(locked)
            awaitUiState(lockedRestore) { it.currentRemote == tv && !it.isLoading }
            assertTrue(lockedRestore.handleBack())
            assertEquals(locked, lockedRestore.uiState.value.lockedBrand)
            assertEquals(locked, lockedRestore.uiState.value.selectedBrand)
        } finally {
            release.complete(Unit)
            cleanupTestResources(store, manager, repo, dir)
        }
    }

    @Test fun additionalKeyKeepsScopeFeedbackAndHistoryAcrossInterruptions() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("capture_keys").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        val repo = RemoteRepository(context, backgroundScope)
        val manager = IrTransmitterManager(context, backgroundScope)
        val blocked = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        try {
            fun frame(code: Int) = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, code, 560), CaptureSource.HARDWARE)
            val power = frame(560)
            val volume = frame(1690)
            var response = Result.success(power)
            val listening = CompletableDeferred<Unit>()
            var waitForDisconnect = false
            val receiver = object : org.qinyan.rimoat.hardware.learning.IrLearner {
                override val type = org.qinyan.rimoat.hardware.learning.LearnerType.USB_TIQIAA
                override val isAvailable = kotlinx.coroutines.flow.MutableStateFlow(true)
                override val state = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.hardware.learning.LearningState>(
                    org.qinyan.rimoat.hardware.learning.LearningState.Idle
                )
                override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
                    if (waitForDisconnect) {
                        listening.complete(Unit)
                        awaitCancellation()
                    }
                    return response
                }
                override fun cancel() = Unit
            }
            val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, backgroundScope) { receiver }
            val base = Catalog()
            val models = base.getRemotesForBrand(1, 1) + base.getRemotesForBrand(1, 2).first()
            val target = models.last()
            val scopes = mutableListOf<Pair<Int?, Int?>>()
            var hold = true
            val catalog = object : IrCatalog by base {
                override suspend fun matchCapturedSignal(
                    signal: IrSignal.Raw, categoryId: Int?, brandIdx: Int?, limit: Int
                ) = models.map { IrSignalMatchCandidate(it, 1f, "Power", 800) }
                override suspend fun captureKeySignals(remoteIds: Set<String>) = models.associate { model ->
                    model.remoteId to buildMap {
                        put(800, setOf("power"))
                        put(804, setOf("shared"))
                        if (model != models[1]) put(807, setOf(model.brandIdx.toString()))
                        put(809, setOf(model.remoteId))
                    }
                }
                override suspend fun matchCaptureKey(
                    signal: IrSignal.Raw, keyType: Int, candidates: List<IrSignalMatchCandidate>,
                    categoryId: Int?, brandIdx: Int?
                ): List<IrSignalMatchCandidate> {
                    scopes += categoryId to brandIdx
                    assertEquals(809, keyType)
                    assertEquals(models, candidates.map { it.model })
                    if (signal == volume && hold) {
                        entered.complete(Unit)
                        withContext(NonCancellable) { blocked.await() }
                    }
                    return when (signal) {
                        volume -> listOf(IrSignalMatchCandidate(target, 1f, "Volume", 809))
                        frame(1234) -> listOf(IrSignalMatchCandidate(models.first(), 1f, "Mute", 804))
                        else -> emptyList()
                    }
                }
            }
            val handle = SavedStateHandle()
            fun create() = AddRemoteViewModel(catalog, repo, manager, handle, learnerManager = learner) { _, _ ->
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("capture", it) }
            val vm = create()
            awaitUiState(vm) { !it.isLoading && learner.isAvailable.value && learner.learnerType.value == receiver.type }
            vm.startCaptureMatch()
            awaitUiState(vm) { it.isCaptureMatchedSession }
            val first = requireNotNull(vm.uiState.value.captureSession)
            assertEquals(listOf(809, 807), first.suggestedKeyTypes)
            val ac = CaptureSession(first.query, first.matches.map {
                it.copy(model = it.model.copy(categoryId = 2), acProtocolId = 628)
            })
            assertTrue(catalog.suggestKeys(ac).suggestedKeyTypes.isEmpty())
            assertNull(catalog.refine(ac, CapturedKey(809, volume, target.remoteId)))
            vm.selectModel(target.remoteId)
            awaitUiState(vm) { it.currentRemote == target }
            vm.updateCustomName("My TV")
            pressAndWait(vm, base.button(target.remoteId))
            vm.confirmTest(true)
            val observations = vm.uiState.value.observations
            assertEquals(1, vm.uiState.value.verifiedCount)
            suspend fun rejected(result: Result<IrSignal.Raw>, check: (CaptureMatchState) -> Boolean) {
                response = result
                vm.captureAdditionalKey(809)
                awaitUiState(vm) { check(it.captureMatchState) }
                vm.dismissCaptureMatch()
                assertEquals(first, vm.uiState.value.captureSession)
                assertEquals(observations, vm.uiState.value.observations)
            }
            for (signal in listOf(power, frame(1234), frame(900))) {
                rejected(Result.success(signal)) { it == CaptureMatchState.NoMatch }
            }
            rejected(Result.failure(org.qinyan.rimoat.hardware.learning.LearningTimeoutException())) {
                it == CaptureMatchState.Timeout
            }
            rejected(Result.success(volume.copy(captureSource = CaptureSource.DEMO))) { it is CaptureMatchState.Error }
            response = Result.success(volume)
            vm.captureAdditionalKey(809)
            entered.await()
            vm.cancelCaptureMatch()
            hold = false
            blocked.complete(Unit)
            runCurrent()
            assertEquals(first, vm.uiState.value.captureSession)
            waitForDisconnect = true
            vm.captureAdditionalKey(809)
            listening.await()
            receiver.isAvailable.value = false
            awaitUiState(vm) { it.captureMatchState is CaptureMatchState.Error }
            assertEquals(first, vm.uiState.value.captureSession)
            vm.dismissCaptureMatch()
            waitForDisconnect = false
            receiver.isAvailable.value = true
            awaitUiState(vm) { learner.isAvailable.value && learner.learnerType.value == receiver.type }
            vm.captureAdditionalKey(809)
            awaitUiState(vm) { it.remotes == listOf(target) }
            assertEquals(observations, vm.uiState.value.observations)
            assertEquals(1, vm.uiState.value.captureSession!!.query.additionalKeys.size)
            vm.captureAdditionalKey(809)
            runCurrent()
            assertEquals(1, vm.uiState.value.captureSession!!.query.additionalKeys.size)
            vm.onScreenStopped()
            receiver.isAvailable.value = false
            val restored = create()
            awaitUiState(restored) { it.remotes == listOf(target) && !it.isLoading }
            assertEquals("My TV", restored.uiState.value.customRemoteName)
            assertEquals(observations, restored.uiState.value.observations)
            restored.undoCaptureKey()
            awaitUiState(restored) { it.remotes == models && !it.isLoading }
            assertEquals(target, restored.uiState.value.currentRemote)
            assertEquals(first, restored.uiState.value.captureSession)
            assertEquals(observations, restored.uiState.value.observations)
            assertTrue(scopes.isNotEmpty() && scopes.all { it == (null to null) })
            restored.skipCaptureSuggestion()
            assertTrue(restored.uiState.value.captureSession!!.query.skipped)
            restored.proceedToConfirm()
            assertEquals(AddRemoteStep.CONFIRM, restored.uiState.value.step)
        } finally {
            blocked.complete(Unit)
            cleanupTestResources(store, manager, repo, dir)
        }
    }

    @Test fun captureRestoresCompleteHitsByIdAndIgnoresCancelledSearchResults() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_capture_restore_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        val repo = RemoteRepository(context, backgroundScope)
        val manager = IrTransmitterManager(context, backgroundScope)
        val oldSearch = CompletableDeferred<Unit>()
        val enteredSearch = CompletableDeferred<Unit>()
        try {
            val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560), CaptureSource.HARDWARE)
            var captures = 0
            val receiver = object : org.qinyan.rimoat.hardware.learning.IrLearner {
                override val type = org.qinyan.rimoat.hardware.learning.LearnerType.USB_TIQIAA
                override val isAvailable = kotlinx.coroutines.flow.MutableStateFlow(true)
                override val state = kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.hardware.learning.LearningState>(
                    org.qinyan.rimoat.hardware.learning.LearningState.Idle
                )
                override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
                    captures++
                    return Result.success(signal)
                }
                override fun cancel() = Unit
            }
            val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, backgroundScope) { receiver }
            val base = Catalog()
            val template = base.getRemotesForBrand(1, 1).first()
            val matches = (1..75).map { n ->
                val model = template.copy(remoteId = "candidate-$n", modelId = n, brandIdx = if (n > 40) 2 else 1)
                IrSignalMatchCandidate(model, 1f, "Power", 800)
            }
            var results = matches
            val queries = mutableListOf<Triple<IrSignal.Raw, Int?, Int?>>()
            val catalog = object : IrCatalog by base {
                override suspend fun matchCapturedSignal(
                    signal: IrSignal.Raw, categoryId: Int?, brandIdx: Int?, limit: Int
                ): List<IrSignalMatchCandidate> {
                    queries += Triple(signal, categoryId, brandIdx)
                    if (queries.size == 1) {
                        enteredSearch.complete(Unit)
                        withContext(NonCancellable) { oldSearch.await() }
                        return emptyList()
                    }
                    return (results + results.first()).take(limit)
                }
            }
            val handle = SavedStateHandle()
            fun createVm() = AddRemoteViewModel(catalog, repo, manager, handle, learnerManager = learner) { _, _ ->
                error("Restoring capture results must never transmit")
            }.also { store.put("capture", it) }
            val vm = createVm()
            awaitUiState(vm) { !it.isLoading && learner.isAvailable.value && learner.learnerType.value == receiver.type }
            vm.startCaptureMatch()
            enteredSearch.await()
            vm.cancelCaptureMatch()
            vm.startCaptureMatch()
            awaitUiState(vm) { it.isCaptureMatchedSession && !it.isLoading }
            oldSearch.complete(Unit)
            runCurrent()
            assertEquals(CaptureMatchState.Idle, vm.uiState.value.captureMatchState)
            assertEquals(matches, vm.uiState.value.captureSession?.matches)
            val target = matches.last().model
            vm.selectModel(target.remoteId)
            awaitUiState(vm) { it.currentRemote == target && !it.isLoading }
            vm.updateCustomName("My TV")
            vm.proceedToConfirm()
            vm.onScreenStopped()
            assertFalse(handle.get<String>("pairing_progress")!!.contains("candidate-30"))
            results = matches.take(1) + matches.drop(1).reversed()
            val restored = createVm()
            awaitUiState(restored) { it.step == AddRemoteStep.CONFIRM && !it.isLoading }
            assertEquals(results, restored.uiState.value.captureSession?.matches)
            assertEquals(target, restored.uiState.value.currentRemote)
            assertEquals(target.brandIdx, restored.uiState.value.selectedBrand?.brandIdx)
            assertEquals("My TV", restored.uiState.value.customRemoteName)
            assertEquals(2, captures)
            assertEquals(List(3) { Triple(signal, null, null) }, queries)
            assertTrue(restored.handleBack())
            assertTrue(restored.handleBack())
            assertEquals(AddRemoteStep.CATEGORY, restored.uiState.value.step)
            assertNull(restored.uiState.value.captureSession)
        } finally {
            oldSearch.complete(Unit)
            cleanupTestResources(store, manager, repo, dir)
        }
    }

    @Test fun singleKeyStageCyclesWithoutLoopingAndPromptsOnceWhenAllCandidatesUnresponsive() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_single_key_stage_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val category = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(1, "示例", "Example", "example", 2)
            val models = listOf(
                IrRemoteModel("tv_1", 1, "电视", 1, "示例", "Example", 1, "方案1", 3),
                IrRemoteModel("tv_2", 1, "电视", 1, "示例", "Example", 2, "方案2", 3)
            )
            fun keysFor(id: String, powerPulse: Int) = listOf(
                RemoteButton("${id}_power", "电源", key = ButtonKey.POWER, iconName = "power", rawPattern = listOf(9000, 4500, powerPulse)),
                RemoteButton("${id}_vol_up", "音量+", key = ButtonKey.VOLUME_UP, iconName = "volume_up", rawPattern = listOf(9000, 4500, 570)),
                RemoteButton("${id}_mute", "静音", key = ButtonKey.MUTE, iconName = "mute", rawPattern = listOf(9000, 4500, 580))
            )
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(category)
                override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
                override suspend fun getTestKeysForRemote(remoteId: String) =
                    keysFor(remoteId, if (remoteId == "tv_1") 560 else 565).let { it[0] to it[1] }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) =
                    RemoteProfile(
                        model.remoteId,
                        customName ?: model.modelName,
                        buttons = keysFor(model.remoteId, if (model.remoteId == "tv_1") 560 else 565)
                    )
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("single_stage", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            val firstId = checkNotNull(activePairingStageButton(vm.uiState.value)).id
            vm.switchTestKey()
            val secondId = checkNotNull(activePairingStageButton(vm.uiState.value)).id
            vm.switchTestKey()
            val thirdId = checkNotNull(activePairingStageButton(vm.uiState.value)).id
            vm.switchTestKey()
            val wrappedId = checkNotNull(activePairingStageButton(vm.uiState.value)).id
            assertEquals(3, setOf(firstId, secondId, thirdId).size)
            assertEquals(firstId, wrappedId)

            // Switching key while awaiting confirmation cancels pending confirmation cleanly.
            val stageBeforeSend = checkNotNull(activePairingStageButton(vm.uiState.value))
            vm.testSignal(stageBeforeSend)
            awaitUiState(vm) { it.canConfirmTest && !it.isSendingTest }
            vm.switchTestKey()
            assertFalse(vm.uiState.value.canConfirmTest)
            assertNull(vm.uiState.value.testedButton)
            assertNotEquals(stageBeforeSend.id, activePairingStageButton(vm.uiState.value)?.id)

            // Exhaust both candidates -> triggers guided dialog once; dismissing does not re-trigger on further manual tries.
            vm.restartMatching()
            awaitUiState(vm) { it.currentRemote?.remoteId == "tv_1" && !it.isLoading && it.observations.isEmpty() }
            vm.testSignal(checkNotNull(activePairingStageButton(vm.uiState.value)))
            awaitUiState(vm) { it.canConfirmTest && !it.isSendingTest }
            vm.confirmTest(false)
            awaitUiState(vm) { it.currentRemote?.remoteId == "tv_2" && !it.isLoading }
            assertFalse(vm.uiState.value.showAllNoResponseDialog)

            vm.testSignal(checkNotNull(activePairingStageButton(vm.uiState.value)))
            awaitUiState(vm) { it.canConfirmTest && !it.isSendingTest }
            vm.confirmTest(false)
            runCurrent()
            assertEquals(PairingCandidateStatus.ALL_NO_RESPONSE, vm.uiState.value.candidateStatus)
            assertTrue(vm.uiState.value.showAllNoResponseDialog)

            vm.dismissAllNoResponseDialog()
            assertFalse(vm.uiState.value.showAllNoResponseDialog)

            vm.testSignal(checkNotNull(activePairingStageButton(vm.uiState.value)))
            awaitUiState(vm) { it.canConfirmTest && !it.isSendingTest }
            vm.confirmTest(false)
            runCurrent()
            assertFalse(vm.uiState.value.showAllNoResponseDialog)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun acStateCarryoverPersistsRealTrialAndSkipsUntestedOrSimulatedTrials() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_ac_carryover_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val encoder = RecordingAcEncoder(
                protocols = mapOf("ac_1" to 628, "ac_2" to 637),
                modesByProtocol = mapOf(
                    628 to listOf(AcMode.COOL, AcMode.HEAT),
                    637 to listOf(AcMode.COOL, AcMode.HEAT)
                )
            )
            val catalog = AcPairingCatalog(encoder)
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            repo.awaitLoaded()
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var simulatedSend = false
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brand) { _, _ ->
                Result.success(TransmissionReceipt(simulated = simulatedSend))
            }.also { store.put("ac_carryover", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            // 1. Simulated-only trial must NOT persist fake tested state.
            simulatedSend = true
            manager.setForceMockMode(true)
            runCurrent()
            val ac1TempUp = catalog.buttonsFor("ac_1").single { it.acAction == AcAction.TEMP_UP }
            val ac1Mode = catalog.buttonsFor("ac_1").single { it.acAction == AcAction.MODE }
            pressAndWait(vm, ac1TempUp)
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcTrialStatus.SIMULATED, vm.uiState.value.acTrialState?.status)
            vm.proceedToConfirm()
            runCurrent()
            var savedSimulated: RemoteProfile? = null
            vm.saveRemote("Simulated AC") { savedSimulated = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (savedSimulated == null) delay(10) }
            }
            runCurrent()
            assertEquals(26, savedSimulated?.acSettings?.temperature)
            assertEquals(AcMode.COOL, savedSimulated?.acSettings?.mode)

            // 2. Real tested trial (27°C + HEAT, plus a trailing NO_RESPONSE that reverts back to 27°C/HEAT) carries over cleanly.
            vm.reset()
            awaitUiState(vm) { it.step == AddRemoteStep.CATEGORY && !it.isLoading }
            simulatedSend = false
            manager.setForceMockMode(false)
            vm.selectCategory(catalog.category)
            awaitUiState(vm) { it.step == AddRemoteStep.BRAND && !it.isLoading }
            vm.selectBrand(catalog.brand)
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            pressAndWait(vm, ac1TempUp)
            vm.confirmTest(true)
            runCurrent()
            pressAndWait(vm, ac1Mode)
            vm.confirmTest(true)
            runCurrent()
            pressAndWait(vm, ac1TempUp) // 28°C -> No response -> reverts to 27°C HEAT while keeping real tested state
            vm.confirmTest(false)
            runCurrent()
            assertEquals(27, vm.uiState.value.acTrialState?.settings?.temperature)
            assertEquals(AcMode.HEAT, vm.uiState.value.acTrialState?.settings?.mode)
            assertTrue(vm.uiState.value.acTrialState?.hasRealTestedState == true)

            vm.proceedToConfirm()
            runCurrent()
            var savedReal: RemoteProfile? = null
            vm.saveRemote("Tested AC") { savedReal = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (savedReal == null) delay(10) }
            }
            runCurrent()
            val carried = checkNotNull(savedReal)
            assertEquals(27, carried.acSettings.temperature)
            assertEquals(AcMode.HEAT, carried.acSettings.mode)
            assertTrue(carried.acSettings.powerOn)
            assertEquals(carried.acSettings, repo.getRemote(carried.id)?.acSettings)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun sweepSignalIncludesCarrierPressPhaseAndAllAcFrames() {
        val power = FourCandidateCatalog().buttonsFor("r1").first()
        val alternate = power.copy(alternateRawPattern = listOf(9000, 4500, 670))
        assertEquals(sweepSignal(power, 0), sweepSignal(power.copy(id = "other"), 1))
        assertNotEquals(sweepSignal(power, 0), sweepSignal(power.copy(frequencyHz = 40000), 0))
        assertNotEquals(sweepSignal(power, 0), sweepSignal(alternate, 0))
        assertNotEquals(sweepSignal(alternate, 0), sweepSignal(alternate, 1))
        assertNotEquals(sweepSignal(alternate, 0), sweepSignal(alternate.copy(alternateFrequencyHz = 40000), 0))
        val first = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560))
        val second = IrSignal.Raw(38000, intArrayOf(9000, 4500, 570))
        assertNotEquals(sweepFrames(listOf(first, second)), sweepFrames(listOf(first, first)))
        assertNotEquals(sweepFrames(listOf(first, second)), sweepFrames(listOf(second, first)))
        assertNull(sweepFrames(emptyList()))
        assertNull(sweepSignal(power.copy(frequencyHz = 0), 0))
    }

    @Test fun autoSweepStepsThroughCandidatesStopsAtEndOnConfirmAndOnLifecycleStop() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_auto_sweep_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        val repo = RemoteRepository(context, backgroundScope)
        val manager = IrTransmitterManager(context, backgroundScope)
        try {
            val catalog = FourCandidateCatalog(true, listOf(560, 560, 570, 560, 580))
            val sent = mutableListOf<Pair<Long, Int>>()
            var fail = false
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = catalog.brandA) { signals, _ ->
                sent += testScheduler.currentTime to (signals.single() as IrSignal.Raw).patternMicros.last()
                if (fail) Result.failure(IllegalStateException()) else Result.success(TransmissionReceipt(false))
            }.also { store.put("auto_sweep", it) }
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            val started = testScheduler.currentTime
            fun advance(ms: Long) {
                advanceTimeBy(ms)
                runCurrent()
            }
            vm.startAutoSweep()
            runCurrent()
            assertTrue(vm.uiState.value.isAutoSweeping)
            assertFalse(vm.uiState.value.canReturnToPreviousGroup)
            assertEquals("r1_POWER", vm.uiState.value.testedButton?.id)
            assertEquals("r3_POWER", vm.uiState.value.nextSweepKey?.id)
            assertTrue(vm.uiState.value.canConfirmTest)
            vm.previousSweepGroup()
            advance(1_499)
            assertEquals(listOf(started to 560), sent)
            advance(1)
            assertEquals(listOf(started to 560, started + 1_500 to 570), sent)
            assertEquals("r3_POWER", vm.uiState.value.testedButton?.id)
            assertEquals("r5_POWER", vm.uiState.value.nextSweepKey?.id)
            vm.stopAutoSweep()
            vm.startAutoSweep()
            vm.stopAutoSweep()
            advance(5_000)
            assertEquals(2, sent.size)
            assertTrue(vm.uiState.value.canReturnToPreviousGroup)
            vm.previousSweepGroup()
            runCurrent()
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertFalse(vm.uiState.value.canReturnToPreviousGroup)
            assertEquals("r1_POWER", vm.uiState.value.focusedKeyId)
            assertTrue(vm.uiState.value.canConfirmTest)
            assertFalse(vm.uiState.value.canUndoFeedback)
            vm.confirmTest(true)
            runCurrent()
            assertTrue("r1_POWER" in vm.uiState.value.verifiedFunctions)
            assertEquals(setOf("r1", "r2", "r4"), vm.uiState.value.activeCandidateIds)
            assertTrue(vm.undoLastFeedback())
            runCurrent()
            assertTrue(vm.uiState.value.verifiedFunctions.isEmpty())
            assertEquals(5, vm.uiState.value.activeCandidateIndices().size)
            assertEquals(2, sent.size)
            vm.startAutoSweep()
            advance(1_500)
            assertEquals(listOf(560, 570, 580), sent.map { it.second })
            assertEquals("r5_POWER", vm.uiState.value.testedButton?.id)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertTrue(vm.uiState.value.autoSweepComplete)
            vm.startAutoSweep()
            advance(5_000)
            assertEquals(3, sent.size)
            vm.previousSweepGroup()
            runCurrent()
            assertEquals("r3_POWER", vm.uiState.value.testedButton?.id)
            vm.testSignal(checkNotNull(vm.uiState.value.testedButton))
            runCurrent()
            assertEquals(listOf(560, 570, 580, 570), sent.map { it.second })

            vm.selectModel(0)
            runCurrent()
            vm.startAutoSweep()
            runCurrent()
            assertTrue(vm.uiState.value.isAutoSweeping)
            vm.confirmTest(true)
            advance(5_000)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertTrue("r1_POWER" in vm.uiState.value.verifiedFunctions)
            assertEquals(5, sent.size)
            assertTrue(vm.undoLastFeedback())
            vm.startAutoSweep()
            advance(1_499)
            assertEquals(5, sent.size)
            advance(1)
            assertTrue(vm.uiState.value.isAutoSweeping)
            vm.onScreenStopped()
            advance(5_000)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertEquals(6, sent.size)
            vm.selectModel(0)
            runCurrent()
            vm.startAutoSweep()
            runCurrent()
            assertTrue(vm.handleBack())
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
            advance(5_000)
            assertEquals(7, sent.size)
            fail = true
            vm.startAutoSweep()
            advance(5_000)
            assertEquals(8, sent.size)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertFalse(vm.uiState.value.canConfirmTest)

            fail = false
            vm.selectModel(0)
            vm.startAutoSweep()
            runCurrent()
            assertTrue(vm.uiState.value.isAutoSweeping)
            vm.startCaptureMatch()
            advance(3_000)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertEquals(9, sent.size)
            vm.startAutoSweep()
            runCurrent()
            vm.proceedToConfirm()
            advance(3_000)
            assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
            assertFalse(vm.uiState.value.isAutoSweeping)
            assertEquals(9, sent.size)
        } finally {
            cleanupTestResources(store, manager, repo, dir)
        }
    }

    @Test fun largeBrandOpensFirstCandidateImmediatelyAndIndexesProgressivelyInBackground() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("pairing_progressive_large_").toFile()
        val context = createTestContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val category = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(59, "大品牌", "LargeBrand", "dapinpai", 25)
            val models = (1..25).map { idx ->
                IrRemoteModel("lg_$idx", 1, "电视", 59, "大品牌", "LargeBrand", idx, "方案$idx", 2)
            }
            val batchGate = CompletableDeferred<Unit>()
            val builtIds = java.util.concurrent.CopyOnWriteArrayList<String>()
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(category)
                override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                    val power = RemoteButton("${remoteId}_power", "电源", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560))
                    return power to null
                }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                    if (model.remoteId != "lg_1") {
                        batchGate.await()
                    }
                    builtIds += model.remoteId
                    val sourcePulse = if (model.modelId <= 12) 610 else 620
                    return RemoteProfile(
                        id = model.remoteId,
                        name = customName ?: model.modelName,
                        buttons = listOf(
                            RemoteButton("${model.remoteId}_power", "电源", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, 560)),
                            RemoteButton("${model.remoteId}_source", "信源", key = ButtonKey.SOURCE, rawPattern = listOf(9000, 4500, sourcePulse))
                        )
                    )
                }
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("progressive", it) }

            // First candidate becomes interactive immediately even while remaining 24 candidates are blocked on batchGate!
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            assertEquals("lg_1", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(25, vm.uiState.value.remotes.size)
            assertEquals(listOf("lg_1"), builtIds.toList())

            // Release background indexing -> distinguishing key lg_1_source is discovered progressively across all 25 models.
            batchGate.complete(Unit)
            awaitUiState(vm) { "lg_1_source" in it.distinguishingKeys && builtIds.size == 25 }
            assertEquals("lg_1_source", vm.uiState.value.recommendedKeyId)
            assertEquals(25, builtIds.toSet().size)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

}
