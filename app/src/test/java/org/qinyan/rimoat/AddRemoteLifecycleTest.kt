package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.viewModelScope
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.viewmodel.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AddRemoteLifecycleTest {
    @get:org.junit.Rule val strings = org.qinyan.rimoat.testing.AppStringsResourceRule()

    private fun createTestContext(dir: File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }

    private suspend fun TestScope.cleanupTestResources(
        store: androidx.lifecycle.ViewModelStore,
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

    @Test fun brandCodeLoadingStateClearsOnSearchFailureAndBack() = scenario { vm, catalog ->
        val brand = IrBrand(59, "Source", "Example", "example", 1)
        vm.selectCategory(catalog.category)
        runCurrent()
        catalog.brands.getValue("").complete(listOf(brand))
        awaitUiState(vm) { !it.isLoading && it.brands == listOf(brand) }
        vm.selectBrand(brand)
        advanceTimeBy(50L)
        runCurrent()
        assertFalse("Fast brand load (<180ms) should not flash isLoading=true", vm.uiState.value.isLoading)
        assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
        advanceTimeBy(150L)
        runCurrent()
        assertTrue("Slow brand load (>180ms) should expose true busy state", vm.uiState.value.isLoading)
        assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
        vm.searchBrand("Example")
        runCurrent()
        assertTrue(vm.uiState.value.isLoading)
        catalog.brands.getValue("Example").complete(listOf(brand))
        awaitUiState(vm) { !it.isLoading && it.brands == listOf(brand) }
        assertFalse(vm.uiState.value.isLoading)
        vm.selectBrand(brand)
        advanceTimeBy(50L)
        runCurrent()
        assertFalse(vm.uiState.value.isLoading)
        advanceTimeBy(150L)
        runCurrent()
        assertTrue(vm.uiState.value.isLoading)
        catalog.models.complete(emptyList())
        runCurrent()
        assertFalse(vm.uiState.value.isLoading)
        assertNotNull(vm.uiState.value.error)
        vm.handleBack()
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test fun selectedCatalogBrandSurvivesDraftAndSaveWhileManualBrandRemainsLiteral() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("brand-draft-").toFile()
        val store = androidx.lifecycle.ViewModelStore()
        try {
            val brand = IrBrand(59, "Source name", "Display name", "source", 1)
            val initial = org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState(
                remoteName = "Personal remote", keyQueue = listOf(org.qinyan.rimoat.ui.learning.WizardKeyItem(
                    id = "power", label = "Power", key = ButtonKey.POWER,
                    status = org.qinyan.rimoat.ui.learning.KeyLearnStatus.LEARNED,
                    capturedSignal = org.qinyan.rimoat.hardware.IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))))
            val draft = java.io.File(dir, "draft.json")
            val vm = org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("wizard_state" to Json.encodeToString(initial))),
                draftFile = draft).also { store.put("wizard", it) }
            runCurrent()
            vm.selectCatalogBrand(brand)
            vm.setRoom("  Study  ")
            vm.onScreenStopped()
            withContext(Dispatchers.IO) { withTimeout(10000) { while (!draft.exists()) delay(10) } }
            val restored = Json { ignoreUnknownKeys = true }.decodeFromString<org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState>(draft.readText())
            assertEquals(brand.canonicalName, restored.brand)
            assertEquals(brand, restored.catalogBrand)
            assertEquals("Study", restored.room)
            vm.saveRemote()
            withTimeout(10000) { while (vm.savedRemote.value == null) { runCurrent(); delay(10) } }
            assertEquals(brand.canonicalName, vm.savedRemote.value!!.brand)
            assertEquals(brand.brandIdx, vm.savedRemote.value!!.brandIdx)
            assertEquals("Study", vm.savedRemote.value!!.room)
            vm.setBrand("  Personal brand  ")
            assertNull(vm.uiState.value.catalogBrand)
            assertEquals("  Personal brand  ", vm.uiState.value.brand)
            assertNull(Json.decodeFromString<org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState>("{}").catalogBrand)
        } finally { store.clear(); runCurrent(); Dispatchers.resetMain(); dir.deleteRecursively() }
    }

    @Test fun suggestedNameRetainsResourceIdentityUntilTheUserEditsIt() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        val brand = IrBrand(1, "测试", "Test", "test", 1)
        catalog.brands.getValue("").complete(listOf(brand))
        catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
        vm.selectBrand(brand)
        runCurrent()
        assertEquals("", vm.uiState.value.customRemoteName)
        assertFalse(vm.uiState.value.isLoading)
        val suggested = vm.uiState.value.defaultRemoteName as UiText.Resource
        assertEquals(R.string.screen_default_remote_name, suggested.id)
        assertEquals(UiText.CatalogBrand("测试", "Test"), suggested.arguments[0])
        assertEquals(UiText.Resource(R.string.screen_category_tv), suggested.arguments[1])
        vm.updateCustomName("My own remote")
        assertEquals("My own remote", vm.uiState.value.customRemoteName)
        assertNull(vm.uiState.value.defaultRemoteName)
        vm.proceedToConfirm()
        assertEquals("My own remote", vm.uiState.value.customRemoteName)
        assertNull(vm.uiState.value.defaultRemoteName)
    }
    private class Catalog : IrCatalog {
        val category = IrCategory(1, "电视", "TV", "tv")
        var categoriesAction: suspend () -> List<IrCategory> = { listOf(category) }
        val brands = mutableMapOf<String, CompletableDeferred<List<IrBrand>>>()
        val models = CompletableDeferred<List<IrRemoteModel>>()
        var remotesErrorGate: CompletableDeferred<Throwable>? = null
        var buildProfileGate: CompletableDeferred<Unit>? = null
        var buildProfileErrorGate: CompletableDeferred<Throwable>? = null
        var testGate: CompletableDeferred<Unit>? = null
        var brandCategoryQueries = 0
        override suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> {
            check(++brandCategoryQueries == 1)
            return emptyList()
        }
        override suspend fun getCategories() = categoriesAction()
        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
            brands.getOrPut(searchQuery) { CompletableDeferred() }.await()
        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> {
            remotesErrorGate?.let { gate ->
                val error = withContext(NonCancellable) { gate.await() }
                throw error
            }
            return models.await()
        }
        override suspend fun getTestKeysForRemote(remoteId: String) = null to null
        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
            buildProfileErrorGate?.let { gate ->
                val error = withContext(NonCancellable) { gate.await() }
                throw error
            }
            buildProfileGate?.let { gate -> withContext(NonCancellable) { gate.await() } }
            return RemoteProfile("model", "电视")
        }
        override suspend fun testSignalsFor(model: IrRemoteModel, button: RemoteButton): List<org.qinyan.rimoat.hardware.IrSignal> {
            testGate?.await()
            return listOf(org.qinyan.rimoat.hardware.IrSignal.Raw(patternMicros = intArrayOf(9000, 4500, 560)))
        }
    }

    @Test fun missingInitialBrandReturnsToCategoryPicker() = scenario(
        initialBrand = IrBrand(1, "测试", "Test", "test", 1)
    ) { vm, catalog ->
        assertEquals(1, catalog.brandCategoryQueries)
        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.lockedBrand)
        assertNull(state.selectedBrand)
        assertEquals(AddRemoteStep.CATEGORY, state.step)
        assertEquals(listOf(catalog.category), state.categories)
    }

    private fun scenario(
        initialBrand: IrBrand? = null,
        block: suspend TestScope.(AddRemoteViewModel, Catalog) -> Unit
    ) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repo: RemoteRepository? = null
        var manager: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val repository = RemoteRepository(context, backgroundScope).also { repo = it }
            val transmitter = IrTransmitterManager(context, backgroundScope).also { manager = it }
            val vm = AddRemoteViewModel(catalog, repository, transmitter, initialBrand = initialBrand)
            store.put("add", vm)
            runCurrent()
            block(vm, catalog)
        } finally { cleanupTestResources(store, manager, repo, dir) }
    }

    @Test fun backgroundCancelsEncodingTestAndKeepsSelectedModel() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
        catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
        vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
        runCurrent()
        catalog.testGate = CompletableDeferred()
        vm.testSignal(RemoteButton("power", "电源", acAction = AcAction.POWER_ON))
        runCurrent()
        assertTrue(vm.uiState.value.isSendingTest)
        vm.onScreenStopped()
        catalog.testGate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isSendingTest)
        assertFalse(vm.uiState.value.canConfirmTest)
        assertNull(vm.uiState.value.testedButton)
        assertEquals("R_tv_1", vm.uiState.value.currentRemote?.remoteId)
        assertEquals(0, vm.transmitterManager.mockTransmitter.transmitCount.value)
    }

    @Test fun returningDuringBrandOrModelLoadDoesNotNavigateForwardAgain() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        vm.handleBack()
        catalog.brands.getValue("").complete(emptyList())
        runCurrent()
        assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
        assertNull(vm.uiState.value.error)

        vm.selectCategory(catalog.category)
        runCurrent()
        vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
        runCurrent()
        vm.reset()
        catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
        runCurrent()
        assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
        assertTrue(vm.uiState.value.remotes.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    @Test fun olderSearchCannotReplaceTheNewQueryResults() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        vm.searchBrand("new")
        runCurrent()
        val newer = IrBrand(2, "新品牌", "New", "new", 1)
        catalog.brands.getValue("new").complete(listOf(newer))
        awaitUiState(vm) { !it.isLoading && it.brands == listOf(newer) }
        catalog.brands.getValue("").complete(listOf(IrBrand(1, "旧品牌", "Old", "old", 1)))
        runCurrent()
        assertEquals(listOf(newer), vm.uiState.value.brands)
        assertEquals("new", vm.uiState.value.brandSearchQuery)
        assertFalse(vm.uiState.value.isLoading)
        assertNull(vm.uiState.value.error)
    }

    @Test fun unreadErrorKeepsResourceIdentityOnStopAndOldConsumerCannotClearNewError() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        catalog.brands.getValue("").completeExceptionally(java.io.IOException("first external detail"))
        runCurrent()
        val first = checkNotNull(vm.uiState.value.error)
        assertEquals(
            UiText.resource(R.string.msg_brands_load_failed, UiText.Resource(R.string.control_unknown_error)),
            first
        )
        vm.onScreenStopped()
        assertSame(first, vm.uiState.value.error)

        vm.searchBrand("retry")
        runCurrent()
        catalog.brands.getValue("retry").completeExceptionally(SecurityException("second external detail"))
        runCurrent()
        val second = checkNotNull(vm.uiState.value.error)
        assertEquals(
            UiText.resource(R.string.msg_brands_load_failed, UiText.Resource(R.string.error_permission_denied)),
            second
        )
        vm.dismissError(first)
        assertSame(second, vm.uiState.value.error)
        vm.dismissError(second)
        assertNull(vm.uiState.value.error)
    }

    @Test fun saveRemoteKeepsConfirmStepWhileClearingSavedStateHandle() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-save-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.editRoom(null, "Study")
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val handle = androidx.lifecycle.SavedStateHandle()
            val vm = AddRemoteViewModel(catalog, repo, manager, handle)
            store.put("add", vm)
            runCurrent()

            vm.selectCategory(catalog.category)
            runCurrent()
            catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
            catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()
            vm.proceedToConfirm()
            runCurrent()
            assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
            assertNotNull(handle.get<String>("pairing_progress"))

            vm.updateRoom("  sTUDy  ")
            assertEquals("Study", vm.uiState.value.room)
            assertEquals("Study", handle.get<String>("remote_room"))
            val restoredRoom = AddRemoteViewModel(catalog, repo, manager,
                androidx.lifecycle.SavedStateHandle(mapOf("remote_room" to handle.get<String>("remote_room"))))
                .also { store.put("restored", it) }
            assertEquals("Study", restoredRoom.uiState.value.room)

            var savedProfile: RemoteProfile? = null
            vm.saveRemote { savedProfile = it }
            withContext(Dispatchers.Default) {
                withTimeout(10000) {
                    while (savedProfile == null) delay(10)
                }
            }
            runCurrent()

            assertNotNull(savedProfile)
            assertEquals("Study", savedProfile!!.room)
            assertEquals("Study", repo.remotes.value.single().room)
            assertNull(handle.get<String>("remote_room"))
            assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
            assertFalse(vm.uiState.value.isSaving)
            assertFalse(vm.uiState.value.isLoading)
            assertNull(handle.get<String>("pairing_progress"))

            vm.reset()
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertEquals(1, vm.uiState.value.sessionRevision)
            assertEquals("", vm.uiState.value.room)
            assertNull(handle.get<String>("pairing_progress"))
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun simulatedSendEmitsMockTransmitLogAndClearsPendingButton() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
        catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
        vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
        runCurrent()
        vm.transmitterManager.setForceMockMode(true)
        vm.testSignal(RemoteButton("power", "电源", acAction = AcAction.POWER_ON))
        withContext(Dispatchers.Default) {
            withTimeout(10000) {
                while (vm.uiState.value.isSendingTest) delay(10)
            }
        }
        runCurrent()
        val log = checkNotNull(vm.lastTransmitLog.value)
        assertTrue(log.isSuccess)
        assertEquals(org.qinyan.rimoat.hardware.TransmitterType.MOCK, log.transmitterType)
        assertFalse(vm.uiState.value.canConfirmTest)
        assertNull(vm.uiState.value.testedButton)
        assertTrue(vm.uiState.value.observations.getValue("power").simulated)
    }

    @Test fun confirmTestClearsTestedButtonAndRecordsValidOrInvalidResult() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-confirm-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager, transmitSignals = { _, _ ->
                Result.success(org.qinyan.rimoat.hardware.TransmissionReceipt(simulated = false))
            })
            store.put("add", vm)
            runCurrent()
            vm.selectCategory(catalog.category)
            runCurrent()
            catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
            catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()

            val power = RemoteButton("power", "电源", acAction = AcAction.POWER_ON)
            val mute = RemoteButton("mute", "静音", rawPattern = listOf(9000, 4500, 560))

            vm.testSignal(power)
            withContext(Dispatchers.Default) {
                withTimeout(10000) {
                    while (vm.uiState.value.isSendingTest) delay(10)
                }
            }
            runCurrent()
            assertEquals(power, vm.uiState.value.testedButton)
            assertTrue(vm.uiState.value.canConfirmTest)

            vm.confirmTest(true)
            assertNull(vm.uiState.value.testedButton)
            assertFalse(vm.uiState.value.canConfirmTest)
            assertEquals(PairingResult.VALID, vm.uiState.value.observations.getValue(power.id).result)
            assertEquals(setOf(power.id), vm.uiState.value.verifiedFunctions)

            vm.testSignal(mute)
            withContext(Dispatchers.Default) {
                withTimeout(10000) {
                    while (vm.uiState.value.isSendingTest) delay(10)
                }
            }
            runCurrent()
            assertEquals(mute, vm.uiState.value.testedButton)
            assertTrue(vm.uiState.value.canConfirmTest)

            vm.confirmTest(false)
            assertNull(vm.uiState.value.testedButton)
            assertFalse(vm.uiState.value.canConfirmTest)
            assertEquals(PairingResult.INVALID, vm.uiState.value.observations.getValue(mute.id).result)
            assertEquals(setOf(power.id), vm.uiState.value.verifiedFunctions)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun resetDuringInFlightSaveCancelsStaleSaveAndKeepsFreshSessionSaveable() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-save-race-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val handle = androidx.lifecycle.SavedStateHandle()
            val vm = AddRemoteViewModel(catalog, repo, manager, handle)
            store.put("add", vm)
            runCurrent()

            vm.selectCategory(catalog.category)
            runCurrent()
            catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
            catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()
            vm.proceedToConfirm()
            runCurrent()

            val saveGate = CompletableDeferred<Unit>()
            catalog.buildProfileGate = saveGate
            var staleSavedCount = 0
            vm.saveRemote { staleSavedCount++ }
            runCurrent()
            assertTrue(vm.uiState.value.isSaving)

            vm.reset()
            runCurrent()
            saveGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(0, staleSavedCount)
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isSaving)
            assertFalse(vm.uiState.value.isLoading)

            // Verify flowCompleted remained false so a fresh session can still checkpoint and save.
            catalog.buildProfileGate = null
            vm.selectCategory(catalog.category)
            runCurrent()
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()
            vm.proceedToConfirm()
            runCurrent()
            assertNotNull(handle.get<String>("pairing_progress"))

            var freshSaved: RemoteProfile? = null
            vm.saveRemote { freshSaved = it }
            withContext(Dispatchers.Default) {
                withTimeout(10000) {
                    while (freshSaved == null) delay(10)
                }
            }
            runCurrent()
            assertNotNull(freshSaved)
            assertNull(handle.get<String>("pairing_progress"))
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun lateSaveExceptionAfterResetDoesNotLeakError() = scenario { vm, catalog ->
        vm.selectCategory(catalog.category)
        runCurrent()
        catalog.brands.getValue("").complete(listOf(IrBrand(1, "测试", "Test", "test", 1)))
        catalog.models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案", 1)))
        vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
        runCurrent()
        vm.proceedToConfirm()
        runCurrent()

        val errorGate = CompletableDeferred<Throwable>()
        catalog.buildProfileErrorGate = errorGate
        var saved = false
        vm.saveRemote { saved = true }
        runCurrent()

        vm.reset()
        runCurrent()
        errorGate.complete(IllegalStateException("late save failure"))
        advanceUntilIdle()

        assertFalse(saved)
        assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
        assertNull(vm.uiState.value.error)
        assertFalse(vm.uiState.value.isSaving)
        assertFalse(vm.uiState.value.isLoading)
    }

    @Test fun lateNonCancellationLoadErrorsAfterResetDoNotLeakIntoFreshSession() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-load-err-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val catalog = Catalog()
            val firstCategoriesError = CompletableDeferred<Throwable>()
            var categoryCalls = 0
            catalog.categoriesAction = {
                if (categoryCalls++ == 0) {
                    val error = withContext(NonCancellable) { firstCategoriesError.await() }
                    throw error
                }
                listOf(catalog.category)
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager)
            store.put("add", vm)
            runCurrent()

            // Late loadCategories() failure after reset() must not overwrite fresh session.
            vm.reset()
            runCurrent()
            firstCategoriesError.complete(IllegalStateException("late categories failure"))
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertNull(vm.uiState.value.error)
            assertEquals(listOf(catalog.category), vm.uiState.value.categories)

            // Late selectBrand() failure after reset() must not leak error into CATEGORY.
            vm.selectCategory(catalog.category)
            runCurrent()
            val brand = IrBrand(1, "测试", "Test", "test", 1)
            catalog.brands.getValue("").complete(listOf(brand))
            awaitUiState(vm) { !it.isLoading && it.brands == listOf(brand) }
            val remotesErrorGate = CompletableDeferred<Throwable>()
            catalog.remotesErrorGate = remotesErrorGate
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()
            vm.reset()
            runCurrent()
            remotesErrorGate.complete(IllegalStateException("late brand codes failure"))
            advanceUntilIdle()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isLoading)

            // Late updateModelIndex() failure after reset() must not leak error into CATEGORY.
            catalog.remotesErrorGate = null
            catalog.models.complete(
                listOf(
                    IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案1", 1),
                    IrRemoteModel("R_tv_2", 1, "电视", 1, "测试", "Test", 1, "方案2", 2)
                )
            )
            vm.selectCategory(catalog.category)
            runCurrent()
            vm.selectBrand(IrBrand(1, "测试", "Test", "test", 1))
            runCurrent()
            val modelErrorGate = CompletableDeferred<Throwable>()
            catalog.buildProfileErrorGate = modelErrorGate
            vm.nextModel()
            runCurrent()
            vm.reset()
            runCurrent()
            modelErrorGate.complete(IllegalStateException("late model switch failure"))
            advanceUntilIdle()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isLoading)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun interruptedRestoreBySearchResumesCheckpointingSubsequentProgress() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-restore-search-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val sony = IrBrand(2, "索尼", "Sony", "suoni", 2)
            val models = listOf(
                IrRemoteModel("R_tv_1", 1, "电视", 2, "索尼", "Sony", 1, "方案1", 1),
                IrRemoteModel("R_tv_2", 1, "电视", 2, "索尼", "Sony", 2, "方案2", 2)
            )
            val catalog = Catalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val initialDraft = PairingProgress(categoryId = 1, step = AddRemoteStep.BRAND, query = "")
            val handle = androidx.lifecycle.SavedStateHandle(
                mapOf("pairing_progress" to Json.encodeToString(initialDraft))
            )
            val vm = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put("first", it) }
            runCurrent()
            assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
            assertTrue(vm.uiState.value.isLoading)

            // User starts typing while restored brand list is still loading.
            vm.searchBrand("索")
            runCurrent()
            catalog.brands.getValue("索").complete(listOf(sony))
            awaitUiState(vm) { !it.isLoading && it.brands == listOf(sony) }
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(listOf(sony), vm.uiState.value.brands)

            catalog.models.complete(models)
            vm.selectBrand(sony)
            runCurrent()
            vm.nextModel()
            runCurrent()
            vm.updateCustomName("客厅索尼电视")
            vm.proceedToConfirm()
            runCurrent()

            val persisted = checkNotNull(handle.get<String>("pairing_progress"))
            val restoredCatalog = Catalog().apply {
                brands["索"] = CompletableDeferred(listOf(sony))
                this.models.complete(models)
            }
            val restoredHandle = androidx.lifecycle.SavedStateHandle(mapOf("pairing_progress" to persisted))
            val restored = AddRemoteViewModel(restoredCatalog, repo, manager, restoredHandle)
                .also { store.put("restored", it) }
            awaitUiState(restored) { it.step == AddRemoteStep.CONFIRM && !it.isLoading }

            assertEquals(AddRemoteStep.CONFIRM, restored.uiState.value.step)
            assertEquals(sony, restored.uiState.value.selectedBrand)
            assertEquals("R_tv_2", restored.uiState.value.currentRemote?.remoteId)
            assertEquals("客厅索尼电视", restored.uiState.value.customRemoteName)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun failedBrandRestoreResumesCheckpointingSubsequentProgress() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-restore-fail-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val sony = IrBrand(2, "索尼", "Sony", "suoni", 2)
            val models = listOf(
                IrRemoteModel("R_tv_1", 1, "电视", 2, "索尼", "Sony", 1, "方案1", 1),
                IrRemoteModel("R_tv_2", 1, "电视", 2, "索尼", "Sony", 2, "方案2", 2)
            )
            val catalog = Catalog()
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val initialDraft = PairingProgress(categoryId = 1, step = AddRemoteStep.BRAND)
            val handle = androidx.lifecycle.SavedStateHandle(
                mapOf("pairing_progress" to Json.encodeToString(initialDraft))
            )
            val vm = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put("first", it) }
            runCurrent()
            catalog.brands.getValue("").completeExceptionally(java.io.IOException("db busy"))
            runCurrent()
            assertFalse(vm.uiState.value.isLoading)
            assertNotNull(vm.uiState.value.error)

            vm.searchBrand("索")
            runCurrent()
            catalog.brands.getValue("索").complete(listOf(sony))
            awaitUiState(vm) { !it.isLoading && it.brands == listOf(sony) }
            catalog.models.complete(models)
            vm.selectBrand(sony)
            runCurrent()
            vm.nextModel()
            runCurrent()
            vm.updateCustomName("卧室索尼电视")
            runCurrent()

            val persisted = checkNotNull(handle.get<String>("pairing_progress"))
            val restoredCatalog = Catalog().apply {
                brands["索"] = CompletableDeferred(listOf(sony))
                this.models.complete(models)
            }
            val restoredHandle = androidx.lifecycle.SavedStateHandle(mapOf("pairing_progress" to persisted))
            val restored = AddRemoteViewModel(restoredCatalog, repo, manager, restoredHandle)
                .also { store.put("restored", it) }
            awaitUiState(restored) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            assertEquals(AddRemoteStep.WIZARD, restored.uiState.value.step)
            assertEquals(sony, restored.uiState.value.selectedBrand)
            assertEquals("R_tv_2", restored.uiState.value.currentRemote?.remoteId)
            assertEquals("卧室索尼电视", restored.uiState.value.customRemoteName)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun restoringWizardWithSearchQueryKeepsBrandListConsistentOnBack() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-restore-query-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val xiaomi = IrBrand(1, "小米", "Xiaomi", "xiaomi", 1)
            val sony = IrBrand(2, "索尼", "Sony", "suoni", 1)
            val tcl = IrBrand(3, "TCL", "TCL", "tcl", 1)
            val catalog = Catalog().apply {
                brands[""] = CompletableDeferred(listOf(xiaomi, sony, tcl))
                brands["索"] = CompletableDeferred(listOf(sony))
                models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 2, "索尼", "Sony", 1, "方案1", 1)))
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val draft = PairingProgress(
                categoryId = 1,
                brandId = sony.brandIdx,
                step = AddRemoteStep.WIZARD,
                query = "索",
                brands = mapOf("1:2" to BrandProgress(remoteId = "R_tv_1"))
            )
            val handle = androidx.lifecycle.SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(draft)))
            val vm = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put("restored", it) }
            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
            assertEquals(sony, vm.uiState.value.selectedBrand)

            assertTrue(vm.handleBack())
            runCurrent()
            assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
            assertEquals("索", vm.uiState.value.brandSearchQuery)
            assertEquals(listOf(sony), vm.uiState.value.brands)
            assertEquals(listOf(sony), vm.uiState.value.brandGroupsCn?.flatMap { it.brands })
            assertEquals(listOf(sony), vm.uiState.value.brandGroupsEn?.flatMap { it.brands })
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun restoringConfirmFallsBackToFullCatalogWhenSelectedBrandNotInQueryResults() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-restore-fallback-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val sony = IrBrand(2, "索尼", "Sony", "suoni", 1)
            val catalog = Catalog().apply {
                brands["不存在"] = CompletableDeferred(emptyList())
                brands[""] = CompletableDeferred(listOf(sony))
                models.complete(listOf(IrRemoteModel("R_tv_1", 1, "电视", 2, "索尼", "Sony", 1, "方案1", 1)))
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val draft = PairingProgress(
                categoryId = 1,
                brandId = sony.brandIdx,
                step = AddRemoteStep.CONFIRM,
                query = "不存在",
                brands = mapOf("1:2" to BrandProgress(remoteId = "R_tv_1", name = "我的电视"))
            )
            val handle = androidx.lifecycle.SavedStateHandle(mapOf("pairing_progress" to Json.encodeToString(draft)))
            val vm = AddRemoteViewModel(catalog, repo, manager, handle).also { store.put("restored", it) }
            awaitUiState(vm) { it.step == AddRemoteStep.CONFIRM && !it.isLoading }

            assertEquals(AddRemoteStep.CONFIRM, vm.uiState.value.step)
            assertEquals(sony, vm.uiState.value.selectedBrand)
            assertEquals("我的电视", vm.uiState.value.customRemoteName)
            assertTrue(vm.handleBack())
            assertTrue(vm.handleBack())
            runCurrent()
            assertEquals(AddRemoteStep.BRAND, vm.uiState.value.step)
            assertEquals("不存在", vm.uiState.value.brandSearchQuery)
            assertTrue(vm.uiState.value.brands.isEmpty())
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }

    @Test fun switchingModelsAvoidsTransientLoadingFlashCachesVisitedAndBlocksStaleActions() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val dir = Files.createTempDirectory("add-remote-switch-").toFile()
        val context = createTestContext(dir)
        val store = androidx.lifecycle.ViewModelStore()
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val brand = IrBrand(1, "测试", "Test", "test", 3)
            val models = listOf(
                IrRemoteModel("R_tv_1", 1, "电视", 1, "测试", "Test", 1, "方案1", 1),
                IrRemoteModel("R_tv_2", 1, "电视", 1, "测试", "Test", 2, "方案2", 2),
                IrRemoteModel("R_tv_3", 1, "电视", 1, "测试", "Test", 3, "方案3", 3)
            )
            var testKeyFetches = 0
            val model2Gate = CompletableDeferred<Unit>()
            val model3Gate = CompletableDeferred<Unit>()
            val catalog = object : IrCatalog {
                val category = IrCategory(1, "电视", "TV", "tv")
                override suspend fun getCategories() = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = models
                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                    testKeyFetches++
                    if (remoteId == "R_tv_2") model2Gate.await()
                    if (remoteId == "R_tv_3") model3Gate.await()
                    val power = RemoteButton("${remoteId}_power", "电源", rawPattern = listOf(9000, 4500, 560))
                    return power to null
                }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                    val power = RemoteButton("${model.remoteId}_power", "电源", rawPattern = listOf(9000, 4500, 560))
                    return RemoteProfile(model.remoteId, customName ?: model.remoteId, buttons = listOf(power))
                }
            }
            val repo = RemoteRepository(context, backgroundScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager).also { store.put("switch", it) }
            runCurrent()
            vm.selectCategory(catalog.category)
            awaitUiState(vm) { !it.isLoading && it.brands == listOf(brand) }
            vm.selectBrand(brand); runCurrent()
            assertEquals("R_tv_1", vm.uiState.value.currentRemote?.remoteId)
            assertEquals(1, testKeyFetches)

            // Fast switch (< 180ms): stays visually interactive without flashing isLoading = true,
            // while blocking test/confirm on the stale model.
            vm.nextModel()
            advanceTimeBy(50L)
            runCurrent()
            assertFalse("Fast switch should not flash isLoading=true", vm.uiState.value.isLoading)
            assertEquals("R_tv_1", vm.uiState.value.currentRemote?.remoteId)
            vm.proceedToConfirm()
            assertEquals("Cannot confirm stale model while switching", AddRemoteStep.WIZARD, vm.uiState.value.step)
            vm.testSignal(checkNotNull(vm.uiState.value.primaryTestKey))
            assertFalse("Cannot transmit stale model while switching", vm.uiState.value.isSendingTest)

            model2Gate.complete(Unit)
            runCurrent()
            assertEquals("R_tv_2", vm.uiState.value.currentRemote?.remoteId)
            assertFalse(vm.uiState.value.isLoading)
            val fetchesAfterModel2 = testKeyFetches

            // Returning to an already visited model reuses memory cache synchronously with zero DB fetches.
            vm.prevModel()
            assertEquals("R_tv_1", vm.uiState.value.currentRemote?.remoteId)
            assertFalse(vm.uiState.value.isLoading)
            assertEquals(fetchesAfterModel2, testKeyFetches)

            // Rapid multi-step advance while loading targets the latest index, and slow IO (>180ms) does set isLoading=true.
            vm.nextModel() // cached -> R_tv_2 synchronously
            assertEquals("R_tv_2", vm.uiState.value.currentRemote?.remoteId)
            vm.nextModel() // async -> R_tv_3 gated on model3Gate
            advanceTimeBy(200L)
            runCurrent()
            assertTrue("Slow model switch (>180ms) should expose true busy state", vm.uiState.value.isLoading)
            model3Gate.complete(Unit)
            runCurrent()
            assertEquals("R_tv_3", vm.uiState.value.currentRemote?.remoteId)
            assertFalse(vm.uiState.value.isLoading)
        } finally { cleanupTestResources(store, managerRef, repoRef, dir) }
    }
}
