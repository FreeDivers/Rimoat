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
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrTransmitterManager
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
        private val includePartialFifthCandidate: Boolean = false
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
                    key(ButtonKey.POWER, 560),
                    key(ButtonKey.OK, 585)
                )
            }
            val sourcePulse = (if (number <= 2) 610 else 600) + sourcePulseOffset
            val okPulse = 580 + number
            return listOf(
                key(ButtonKey.POWER, 560),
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

            // Modifying feedback on the same signal group (re-testing r2_SOURCE as INVALID) restores {r3, r4}.
            val r2Source = catalog.buttonsFor("r2").single { it.key == ButtonKey.SOURCE }
            pressAndWait(vm, r2Source)
            assertEquals(2, transmitCalls)
            vm.confirmTest(false)
            runCurrent()
            assertEquals(2, transmitCalls)
            // Stay on r2 first so the user can retry or skip.
            assertEquals("r2", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(r2Source, vm.uiState.value.pendingNoResponseButton)
            assertEquals(setOf("r3", "r4"), vm.uiState.value.activeCandidateIds)

            // Skipping after no-response moves directly to r3 without transmitting.
            vm.skipNoResponse()
            awaitUiState(vm) { it.currentRemote?.remoteId == "r3" && !it.isLoading }
            assertEquals(2, transmitCalls)
            assertNull(vm.uiState.value.pendingNoResponseButton)
            assertEquals(listOf("r3_OK"), vm.uiState.value.distinguishingKeys.toList())
            assertEquals("r3_OK", vm.uiState.value.recommendedKeyId)

            // Undoing the modified INVALID feedback restores the earlier VALID feedback and {r1, r2}.
            vm.undoLastFeedback()
            runCurrent()
            assertEquals(2, transmitCalls)
            assertEquals(setOf("r1", "r2"), vm.uiState.value.activeCandidateIds)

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

            // 5. Device non-response is never permanent: an INVALID answer can be retried, confirmed VALID, and saved.
            val r1Ok = catalog.buttonsFor("r1").single { it.key == ButtonKey.OK }
            pressAndWait(vm, r1Ok)
            vm.confirmTest(false)
            runCurrent()
            assertFalse("r1" in vm.uiState.value.activeCandidateIds)
            assertEquals(r1Ok, vm.uiState.value.pendingNoResponseButton)
            vm.retryNoResponse()
            awaitUiState(vm) { !it.isSendingTest && it.canConfirmTest }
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

            // 1. All no-response: both SOURCE groups fail, status becomes ALL_NO_RESPONSE, OK still recommended.
            pressAndWait(vm, catalog.buttonsFor("r1").single { it.key == ButtonKey.SOURCE })
            vm.confirmTest(false)
            runCurrent()
            vm.skipNoResponse()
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
                    runCurrent()
                    if (!hit) {
                        vm.skipNoResponse()
                        awaitUiState(vm) { !it.isLoading }
                    }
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

}
