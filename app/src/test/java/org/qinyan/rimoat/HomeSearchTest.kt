package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.effectiveCategory
import org.qinyan.rimoat.data.expandSearchQueries
import org.qinyan.rimoat.data.matchingJapaneseBrandIds
import org.qinyan.rimoat.data.normalizeHiraganaToKatakana
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.ui.motion.backPreview
import org.qinyan.rimoat.ui.screens.HomeApplianceFilterOption
import org.qinyan.rimoat.ui.screens.buildHomeApplianceFilterOptions
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.HomeSearchFilter
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeSearchTest {
    @get:Rule
    val strings = org.qinyan.rimoat.testing.AppStringsResourceRule()

    private fun createTestContext(dir: File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
            override fun getApplicationContext(): Context = this
        }

    @Test
    fun hiraganaNormalizesToKatakanaAndMatchesJapaneseBrandAliases() {
        assertEquals("パナソニック", normalizeHiraganaToKatakana("ぱなそにっく"))
        assertEquals("ソニー", normalizeHiraganaToKatakana("そにー"))
        assertTrue(48 in matchingJapaneseBrandIds("パナソニック"))
        assertTrue(48 in matchingJapaneseBrandIds("ぱなそにっく"))
        assertTrue(59 in matchingJapaneseBrandIds("そにー"))
        assertTrue(61 in matchingJapaneseBrandIds("東芝"))
        assertTrue(18 in matchingJapaneseBrandIds("だいきん"))
        assertTrue(expandSearchQueries("ぱなそにっく").contains("パナソニック"))
    }

    @Test
    fun singleRoomsRouteReturnsToCallerFromBothHomeSearchAndSettings() {
        val fromHome = mutableListOf<androidx.navigation3.runtime.NavKey>(AppScreen.RemoteList)
        AppBackStackOperations.push(fromHome, AppScreen.Rooms)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.Rooms), fromHome)
        AppBackStackOperations.pop(fromHome)
        assertEquals(listOf(AppScreen.RemoteList), fromHome)

        val fromSettings = mutableListOf<androidx.navigation3.runtime.NavKey>(AppScreen.RemoteList)
        AppBackStackOperations.push(fromSettings, AppScreen.Settings)
        AppBackStackOperations.push(fromSettings, AppScreen.Rooms)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.Settings, AppScreen.Rooms), fromSettings)
        AppBackStackOperations.pop(fromSettings)
        assertEquals(listOf(AppScreen.RemoteList, AppScreen.Settings), fromSettings)
    }

    @Test
    fun homeSearchFiltersRoomsPopularBrandsAndJapaneseAliases() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("home-search-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.editRoom(null, "Living Room")
            repo.editRoom(null, "Empty Study")
            val panasonic = RemoteProfile(
                id = "r1",
                name = "Living AC",
                brand = "松下",
                brandIdx = 48,
                category = DeviceCategory.AC,
                room = "Living Room"
            )
            val sony = RemoteProfile(
                id = "r2",
                name = "Bedroom TV",
                brand = "索尼",
                brandIdx = 59,
                category = DeviceCategory.TV,
                room = ""
            )
            repo.saveRemote(panasonic)
            repo.saveRemote(sony)

            val popular = listOf(
                IrBrand(483, "小米", "Xiaomi", "xiaomi", 25),
                IrBrand(59, "索尼", "Sony", "suoni", 158)
            )
            val catalogBrands = mapOf(
                48 to IrBrand(48, "松下", "Panasonic", "songxia", 76),
                59 to IrBrand(59, "索尼", "Sony", "suoni", 158)
            )

            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = RemoteListViewModel(
                repository = repo,
                transmitterManager = manager,
                loadBrands = { ids -> catalogBrands.filterKeys { it in ids } },
                searchCatalogBrands = { query, _ ->
                    if (query.contains("sony", ignoreCase = true) || query.contains("そにー") || query.contains("ソニー")) {
                        listOf(catalogBrands.getValue(59))
                    } else {
                        emptyList()
                    }
                },
                loadPopularBrands = { popular }
            ).also { store.put("home", it) }

            val collectors = listOf(
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.searchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.roomSearchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.brandSearchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.activeRoomRemotes.collect {} }
            )
            runCurrent()

            // Default empty query & empty filters: shows all remotes, no rooms, no brands.
            assertEquals(2, vm.searchResults.first { it.size == 2 }.size)
            assertTrue(vm.roomSearchResults.value.isEmpty())
            assertTrue(vm.brandSearchResults.value.isEmpty())

            // Toggle ROOMS chip with empty query: lists all rooms including empty ones, hides remotes.
            vm.toggleSearchFilter(HomeSearchFilter.ROOMS)
            runCurrent()
            val allRooms = vm.roomSearchResults.first { it.size == 2 }
            assertEquals(mapOf("Living Room" to 1, "Empty Study" to 0), allRooms.associate { it.name to it.remoteCount })
            assertTrue(vm.searchResults.first { it.isEmpty() }.isEmpty())

            // Toggle BRANDS chip alongside ROOMS (multi-select): shows rooms + popular brands.
            vm.toggleSearchFilter(HomeSearchFilter.BRANDS)
            runCurrent()
            assertEquals(popular, vm.brandSearchResults.first { it.size == 2 })

            // Toggle both off -> back to empty set (all).
            vm.clearSearchFilters()
            runCurrent()
            assertTrue(vm.brandSearchResults.first { it.isEmpty() }.isEmpty())

            // Searching with Japanese Hiragana matches both saved Sony remote and catalog Sony brand.
            vm.setSearchQuery("そにー")
            advanceTimeBy(200)
            runCurrent()
            assertEquals(listOf("r2"), vm.searchResults.first { it.size == 1 }.map { it.id })
            assertEquals(listOf(59), vm.brandSearchResults.first { it.size == 1 }.map { it.brandIdx })

            // Searching empty room name finds it.
            vm.setSearchQuery("Empty Study")
            advanceTimeBy(200)
            runCurrent()
            val matchedEmptyRoom = vm.roomSearchResults.first { it.size == 1 }
            assertEquals("Empty Study", matchedEmptyRoom.single().name)
            assertEquals(0, matchedEmptyRoom.single().remoteCount)

            // Opening a room populates activeRoomRemotes.
            vm.openSearchRoom("Living Room")
            runCurrent()
            assertEquals(listOf("r1"), vm.activeRoomRemotes.first { it.size == 1 }.map { it.id })
            vm.closeSearchRoom()
            runCurrent()
            assertNull(vm.activeSearchRoom.value)

            collectors.forEach { it.cancel() }
            runCurrent()
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun onRoomEditedSyncsActiveSearchRoomOnRenameAndDelete() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("home-search-room-edit-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        fun awaitDeferred(deferred: CompletableDeferred<Unit>, label: String) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!deferred.isCompleted) {
                dispatcher.scheduler.advanceUntilIdle()
                if (deferred.isCompleted) return
                check(System.nanoTime() < deadline) { "$label did not complete" }
                Thread.sleep(5)
            }
        }
        try {
            val context = createTestContext(dir)
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.editRoom(null, "Living Room")
            repo.editRoom(null, "Study")
            repo.saveRemote(
                RemoteProfile(
                    id = "r1",
                    name = "Living AC",
                    brand = "松下",
                    brandIdx = 48,
                    category = DeviceCategory.AC,
                    room = "Living Room"
                )
            )
            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = RemoteListViewModel(
                repository = repo,
                transmitterManager = manager
            ).also { store.put("home", it) }
            val roomVm = RoomViewModel(repo, vm::onRoomEdited).also { store.put("rooms", it) }

            val activeCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.activeRoomRemotes.collect {}
            }
            runCurrent()

            vm.selectRoom("Living Room")
            vm.openSearchRoom("Living Room")
            runCurrent()
            assertEquals("Living Room", vm.activeSearchRoom.value)
            assertEquals(listOf("r1"), vm.activeRoomRemotes.first { it.size == 1 }.map { it.id })

            // Creating a new room or editing an unrelated room keeps activeSearchRoom untouched.
            vm.onRoomEdited(null, "Kitchen")
            vm.onRoomEdited("Study", "Office")
            assertEquals("Living Room", vm.activeSearchRoom.value)
            assertEquals("Living Room", vm.selectedRoom.value)

            // Renaming the active search room switches activeSearchRoom and keeps its remotes visible.
            val renamed = CompletableDeferred<Unit>()
            roomVm.editRoom("Living Room", "Lounge") { renamed.complete(Unit) }
            awaitDeferred(renamed, "Room rename")
            assertEquals("Lounge", vm.selectedRoom.value)
            assertEquals("Lounge", vm.activeSearchRoom.value)
            assertEquals(listOf("r1"), vm.activeRoomRemotes.first { it.size == 1 && it.single().room == "Lounge" }.map { it.id })

            // Deleting the active search room clears activeSearchRoom back to the search results page.
            val deleted = CompletableDeferred<Unit>()
            roomVm.editRoom("Lounge", null) { deleted.complete(Unit) }
            awaitDeferred(deleted, "Room delete")
            assertNull(vm.selectedRoom.value)
            assertNull(vm.activeSearchRoom.value)
            assertTrue(vm.activeRoomRemotes.first { it.isEmpty() }.isEmpty())

            activeCollector.cancel()
            runCurrent()
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun startFromBrandSkipsCategoryWhenSingleCategoryAndFiltersWhenMultiple() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("brand-start-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val tv = IrCategory(1, "电视", "TV", "tv")
            val ac = IrCategory(2, "空调", "AC", "air")
            val singleCatBrand = IrBrand(18, "大金", "Daikin", "daijin", 10)
            val multiCatBrand = IrBrand(483, "小米", "Xiaomi", "xiaomi", 25)

            val fakeCatalog = object : IrCatalog {
                override suspend fun getCategories(): List<IrCategory> = listOf(tv, ac)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
                    listOf(singleCatBrand, multiCatBrand)

                override suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> = when (brandIdx) {
                    18 -> listOf(ac)
                    483 -> listOf(tv, ac)
                    else -> emptyList()
                }

                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> =
                    listOf(IrRemoteModel("R_${categoryId}_${brandIdx}", categoryId, "Cat", brandIdx, "B", "B", 1, "M1", 1))

                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> =
                    RemoteButton(id = "power", label = "Power", rawPattern = listOf(9000, 4500)) to null

                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
                    RemoteProfile(
                        id = model.remoteId,
                        name = customName ?: model.brandCn,
                        brand = model.brandCn,
                        brandIdx = model.brandIdx,
                        buttons = listOf(RemoteButton(id = "power", label = "Power", rawPattern = listOf(9000, 4500)))
                    )
            }

            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = AddRemoteViewModel(
                irDbRepository = fakeCatalog,
                remoteRepository = repo,
                transmitterManager = manager
            ).also { store.put("add", it) }
            runCurrent()

            // Single-category brand jumps directly to WIZARD and back exits straight to home.
            vm.startFromBrand(singleCatBrand)
            runCurrent()
            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
            assertEquals(ac, vm.uiState.value.selectedCategory)
            assertEquals(singleCatBrand, vm.uiState.value.lockedBrand)
            assertNull(vm.uiState.value.backPreview())
            assertFalse(vm.handleBack())

            // Multi-category brand lands on CATEGORY with only its supported categories.
            vm.startFromBrand(multiCatBrand)
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
            assertEquals(listOf(tv, ac), vm.uiState.value.categories)
            assertEquals(multiCatBrand, vm.uiState.value.lockedBrand)

            // Selecting a category skips BRAND and goes straight to WIZARD.
            vm.selectCategory(tv)
            runCurrent()
            assertEquals(AddRemoteStep.WIZARD, vm.uiState.value.step)
            assertEquals(tv, vm.uiState.value.selectedCategory)
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.backPreview()?.step)

            // Pressing back from WIZARD returns to CATEGORY (skipping BRAND).
            assertTrue(vm.handleBack())
            assertEquals(AddRemoteStep.CATEGORY, vm.uiState.value.step)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun resetAfterStartFromBrandRestoresAllCategories() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("brand-reset-categories-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val tv = IrCategory(1, "电视", "TV", "tv")
            val ac = IrCategory(2, "空调", "AC", "air")
            val fan = IrCategory(3, "风扇", "Fan", "fan")
            val projector = IrCategory(4, "投影仪", "Projector", "projector")
            val allCategories = listOf(tv, ac, fan, projector)
            val twoCatBrand = IrBrand(483, "小米", "Xiaomi", "xiaomi", 25)
            val oneCatBrand = IrBrand(18, "大金", "Daikin", "daijin", 10)

            val fakeCatalog = object : IrCatalog {
                override suspend fun getCategories(): List<IrCategory> = allCategories
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
                    listOf(twoCatBrand, oneCatBrand)

                override suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> = when (brandIdx) {
                    483 -> listOf(tv, ac)
                    18 -> listOf(ac)
                    else -> emptyList()
                }

                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> =
                    listOf(IrRemoteModel("R_${categoryId}_${brandIdx}", categoryId, "Cat", brandIdx, "B", "B", 1, "M1", 1))

                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> =
                    RemoteButton(id = "power", label = "Power", rawPattern = listOf(9000, 4500)) to null

                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
                    RemoteProfile(
                        id = model.remoteId,
                        name = customName ?: model.brandCn,
                        brand = model.brandCn,
                        brandIdx = model.brandIdx,
                        buttons = listOf(RemoteButton(id = "power", label = "Power", rawPattern = listOf(9000, 4500)))
                    )
            }

            // Case 1: ViewModel initialized directly via brand search before initial loadCategories() finishes.
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vmCold = AddRemoteViewModel(
                irDbRepository = fakeCatalog,
                remoteRepository = repo,
                transmitterManager = manager
            ).also { store.put("add_cold", it) }
            vmCold.startFromBrand(twoCatBrand)
            runCurrent()
            assertEquals(listOf(tv, ac), vmCold.uiState.value.categories)
            vmCold.selectCategory(tv)
            runCurrent()
            assertEquals(AddRemoteStep.WIZARD, vmCold.uiState.value.step)

            // Returning to home and opening Match Remote resets the ViewModel and must restore all categories.
            vmCold.reset()
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vmCold.uiState.value.step)
            assertNull(vmCold.uiState.value.lockedBrand)
            assertEquals(allCategories, vmCold.uiState.value.categories)
            assertFalse(vmCold.uiState.value.isLoading)

            // Case 2: ViewModel already loaded all categories, then entered a single-category brand, then reset.
            vmCold.startFromBrand(oneCatBrand)
            runCurrent()
            assertEquals(listOf(ac), vmCold.uiState.value.categories)
            assertEquals(AddRemoteStep.WIZARD, vmCold.uiState.value.step)

            vmCold.reset()
            runCurrent()
            assertEquals(AddRemoteStep.CATEGORY, vmCold.uiState.value.step)
            assertNull(vmCold.uiState.value.lockedBrand)
            assertEquals(allCategories, vmCold.uiState.value.categories)
            assertFalse(vmCold.uiState.value.isLoading)
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun effectiveApplianceTypeResolvesExplicitLegacyPrefixAndCategoryFallback() {
        val explicit = RemoteProfile(
            id = "explicit",
            name = "客厅盒子",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.SET_TOP_BOX,
            sourceRemoteId = "R_tv_59_1"
        )
        assertEquals(ApplianceType.SET_TOP_BOX, explicit.effectiveApplianceType())
        assertEquals(DeviceCategory.TV, explicit.effectiveCategory())

        val legacyPrefixes = mapOf(
            "R_stb_42_1" to ApplianceType.SET_TOP_BOX,
            "R_compat_stb_42_1" to ApplianceType.SET_TOP_BOX,
            "R_box_8_2" to ApplianceType.STREAMING_BOX,
            "R_spec_box_8_2" to ApplianceType.STREAMING_BOX,
            "R_ipt_3_1" to ApplianceType.IPTV,
            "R_dvd_1_1" to ApplianceType.DVD,
            "R_cam_5_1" to ApplianceType.CAMERA,
            "R_light_9_1" to ApplianceType.LIGHT,
            "R_tv_59_1" to ApplianceType.TV,
            "R_air_25_1" to ApplianceType.AC,
            "R_fan_1_1" to ApplianceType.FAN,
            "R_amp_2_1" to ApplianceType.AUDIO,
            "R_pjt_4_1" to ApplianceType.PROJECTOR
        )
        legacyPrefixes.forEach { (sourceId, expected) ->
            val legacy = RemoteProfile(
                id = "legacy_$sourceId",
                name = "Old Remote",
                category = DeviceCategory.CUSTOM,
                applianceType = null,
                sourceRemoteId = sourceId
            )
            assertEquals("Expected $sourceId -> $expected", expected, legacy.effectiveApplianceType())
            assertEquals(expected.category, legacy.effectiveCategory())
        }

        val buttonFallback = RemoteProfile(
            id = "button_fallback",
            name = "Legacy Camera",
            category = DeviceCategory.CUSTOM,
            applianceType = null,
            sourceRemoteId = null,
            buttons = listOf(RemoteButton(id = "R_cam_12_1_800_1234", label = "Shutter"))
        )
        assertEquals(ApplianceType.CAMERA, buttonFallback.effectiveApplianceType())

        val emptyTypeTv = RemoteProfile(
            id = "empty_tv",
            name = "Old TV",
            category = DeviceCategory.TV,
            applianceType = null,
            sourceRemoteId = null
        )
        assertEquals(ApplianceType.TV, emptyTypeTv.effectiveApplianceType())

        val unknownPrefix = RemoteProfile(
            id = "unknown_prefix",
            name = "Unknown",
            category = DeviceCategory.AUDIO,
            applianceType = null,
            sourceRemoteId = "R_unknown_9_1"
        )
        assertEquals(ApplianceType.AUDIO, unknownPrefix.effectiveApplianceType())

        val options = buildHomeApplianceFilterOptions(
            availableApplianceTypes = listOf(ApplianceType.TV, ApplianceType.SET_TOP_BOX, ApplianceType.CAMERA)
        )
        assertEquals(
            listOf(
                HomeApplianceFilterOption.All,
                HomeApplianceFilterOption.Type(ApplianceType.TV),
                HomeApplianceFilterOption.Type(ApplianceType.SET_TOP_BOX),
                HomeApplianceFilterOption.Type(ApplianceType.CAMERA)
            ),
            options
        )
        assertEquals(
            listOf(
                HomeApplianceFilterOption.All,
                HomeApplianceFilterOption.Type(ApplianceType.STREAMING_BOX)
            ),
            buildHomeApplianceFilterOptions(listOf(ApplianceType.STREAMING_BOX))
        )
        assertEquals(
            listOf(
                HomeApplianceFilterOption.All,
                HomeApplianceFilterOption.Type(ApplianceType.TV),
                HomeApplianceFilterOption.Type(ApplianceType.STREAMING_BOX)
            ),
            buildHomeApplianceFilterOptions(
                availableApplianceTypes = listOf(ApplianceType.TV),
                selectedApplianceType = ApplianceType.STREAMING_BOX
            )
        )
    }

    @Test
    fun renamedSetTopBoxSearchDeduplicatesAndIsolatesFromSameRoomTvAndCamera() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("home-appliance-search-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.editRoom(null, "客厅")
            repo.editRoom(null, "卧室")
            repo.editRoom(null, "书房")

            val stbLiving = RemoteProfile(
                id = "stb_living",
                name = "小米 机顶盒",
                brand = "小米",
                brandIdx = 483,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.SET_TOP_BOX,
                room = "客厅"
            )
            val tvLiving = RemoteProfile(
                id = "tv_living",
                name = "客厅电视",
                brand = "索尼",
                brandIdx = 59,
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                room = "客厅"
            )
            val legacyStbBedroom = RemoteProfile(
                id = "stb_bed",
                name = "卧室盒子",
                brand = "华为",
                category = DeviceCategory.TV,
                applianceType = null,
                sourceRemoteId = "R_stb_30_1",
                room = "卧室"
            )
            val cameraStudy = RemoteProfile(
                id = "cam_study",
                name = "书房微单",
                brand = "佳能",
                category = DeviceCategory.CUSTOM,
                applianceType = ApplianceType.CAMERA,
                room = "书房",
                isFavorite = true
            )
            val emptyTypeCustom = RemoteProfile(
                id = "custom_empty",
                name = "书房万能",
                brand = "",
                category = DeviceCategory.CUSTOM,
                applianceType = null,
                sourceRemoteId = null,
                room = "书房"
            )
            listOf(stbLiving, tvLiving, legacyStbBedroom, cameraStudy, emptyTypeCustom).forEach { repo.saveRemote(it) }
            // Rename the set-top box to "客厅盒子" while keeping its stable SET_TOP_BOX identity.
            repo.updateName("stb_living", "客厅盒子")

            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = RemoteListViewModel(
                repository = repo,
                transmitterManager = manager,
                brandSearchDebounceMs = 0L
            ).also { store.put("home", it) }

            val collectors = listOf(
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.filteredRemotes.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.searchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.availableApplianceTypes.collect {} }
            )
            runCurrent()

            vm.setSearchLabels(
                categories = mapOf(
                    DeviceCategory.TV to "电视",
                    DeviceCategory.AC to "空调",
                    DeviceCategory.FAN to "风扇",
                    DeviceCategory.PROJECTOR to "投影仪",
                    DeviceCategory.AUDIO to "音响",
                    DeviceCategory.CUSTOM to "自定义"
                ),
                applianceTypes = mapOf(
                    ApplianceType.TV to "电视",
                    ApplianceType.AC to "空调",
                    ApplianceType.FAN to "风扇",
                    ApplianceType.AUDIO to "音响",
                    ApplianceType.PROJECTOR to "投影仪",
                    ApplianceType.SET_TOP_BOX to "机顶盒",
                    ApplianceType.DVD to "DVD",
                    ApplianceType.CAMERA to "相机",
                    ApplianceType.LIGHT to "红外开关",
                    ApplianceType.STREAMING_BOX to "网络盒子",
                    ApplianceType.IPTV to "IPTV",
                    ApplianceType.CUSTOM to "自定义"
                ),
                favorite = "已收藏"
            )
            runCurrent()

            // Only actually added appliance types are exposed in the filter menu.
            assertEquals(
                listOf(
                    ApplianceType.TV,
                    ApplianceType.SET_TOP_BOX,
                    ApplianceType.CAMERA,
                    ApplianceType.CUSTOM
                ),
                vm.availableApplianceTypes.first { it.size == 4 }
            )

            // Searching "机顶盒" hits renamed "客厅盒子" and legacy sourceRemoteId STB once each, excluding same-room TV.
            vm.setSearchQuery("机顶盒")
            runCurrent()
            val stbQueryResults = vm.searchResults.first { it.size == 2 }
            assertEquals(listOf("stb_bed", "stb_living"), stbQueryResults.map(RemoteProfile::id))
            assertFalse(stbQueryResults.any { it.id == "tv_living" })

            // Searching "客厅盒子" hits the renamed set-top box once.
            vm.setSearchQuery("客厅盒子")
            runCurrent()
            val renamedResults = vm.searchResults.first { it.size == 1 }
            assertEquals(listOf("stb_living"), renamedResults.map(RemoteProfile::id))
            assertEquals("客厅盒子", renamedResults.single().name)

            // Searching "客厅" matches both name and room of "客厅盒子" without duplicating it.
            vm.setSearchQuery("客厅")
            runCurrent()
            assertEquals(
                listOf("tv_living", "stb_living"),
                vm.searchResults.first { it.size == 2 }.map(RemoteProfile::id)
            )

            // Broad category, camera, and favorite searches remain intact.
            vm.setSearchQuery("电视")
            runCurrent()
            assertEquals(
                listOf("stb_bed", "tv_living", "stb_living"),
                vm.searchResults.first { it.size == 3 }.map(RemoteProfile::id)
            )
            vm.setSearchQuery("相机")
            runCurrent()
            assertEquals(
                listOf("cam_study"),
                vm.searchResults.first { it.size == 1 }.map(RemoteProfile::id)
            )
            vm.setSearchQuery("收藏")
            runCurrent()
            assertEquals(
                listOf("cam_study"),
                vm.searchResults.first { it.size == 1 && it.single().id == "cam_study" }.map(RemoteProfile::id)
            )

            // Home filter menu: SET_TOP_BOX + room scope isolates from same-room TV and other-room STB.
            vm.selectRoom("客厅")
            vm.selectApplianceType(ApplianceType.SET_TOP_BOX)
            runCurrent()
            assertEquals(DeviceCategory.TV, vm.selectedCategory.value)
            assertEquals(ApplianceType.SET_TOP_BOX, vm.selectedApplianceType.value)
            assertEquals(
                listOf("stb_living"),
                vm.filteredRemotes.first { it.size == 1 }.map(RemoteProfile::id)
            )

            // Clearing room scope shows both STBs while still excluding same-room TV.
            vm.selectRoom(null)
            runCurrent()
            assertEquals(
                listOf("stb_bed", "stb_living"),
                vm.filteredRemotes.first { it.size == 2 }.map(RemoteProfile::id)
            )

            // Selecting TV appliance type isolates TV from set-top boxes.
            vm.selectApplianceType(ApplianceType.TV)
            runCurrent()
            assertEquals(ApplianceType.TV, vm.selectedApplianceType.value)
            assertEquals(DeviceCategory.TV, vm.selectedCategory.value)
            assertEquals(
                listOf("tv_living"),
                vm.filteredRemotes.first { it.map(RemoteProfile::id) == listOf("tv_living") }.map(RemoteProfile::id)
            )

            // Clearing appliance type restores all 5 remotes.
            vm.selectApplianceType(null)
            runCurrent()
            assertNull(vm.selectedApplianceType.value)
            assertNull(vm.selectedCategory.value)
            assertEquals(5, vm.filteredRemotes.first { it.size == 5 }.size)

            // Camera subtype isolates camera from empty-type custom remote in the same room.
            vm.selectRoom("书房")
            vm.selectApplianceType(ApplianceType.CAMERA)
            runCurrent()
            assertEquals(
                listOf("cam_study"),
                vm.filteredRemotes.first { it.size == 1 }.map(RemoteProfile::id)
            )

            // Resetting filters restores all 5 remotes and clears room/category/type/sort.
            vm.setRecentFirst(true)
            vm.resetFilters()
            runCurrent()
            assertNull(vm.selectedRoom.value)
            assertNull(vm.selectedCategory.value)
            assertNull(vm.selectedApplianceType.value)
            assertFalse(vm.recentFirst.value)
            assertEquals(5, vm.filteredRemotes.first { it.size == 5 }.size)

            // Saved user-entered name is never mutated.
            assertEquals("客厅盒子", repo.remotes.value.first { it.id == "stb_living" }.name)

            collectors.forEach { it.cancel() }
            runCurrent()
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun sameNameDevicesLocaleSwitchingAndClearingConditionsPreserveOrderAndNames() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("home-appliance-locale-test-").toFile()
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        try {
            val context = createTestContext(dir)
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            repo.editRoom(null, "客厅")
            repo.editRoom(null, "卧室")
            repo.editRoom(null, "书房")

            val dupStreaming = RemoteProfile(
                id = "dup_stream",
                name = "客厅盒子",
                room = "卧室",
                category = DeviceCategory.TV,
                applianceType = ApplianceType.STREAMING_BOX,
                isFavorite = false,
                lastUsedAt = 100L
            )
            val dupFavStb = RemoteProfile(
                id = "dup_fav_stb",
                name = "客厅盒子",
                room = "客厅",
                category = DeviceCategory.TV,
                applianceType = ApplianceType.SET_TOP_BOX,
                isFavorite = true,
                lastUsedAt = 50L
            )
            val dupRegularStb = RemoteProfile(
                id = "dup_reg_stb",
                name = "客厅盒子",
                room = "客厅",
                category = DeviceCategory.TV,
                applianceType = ApplianceType.SET_TOP_BOX,
                isFavorite = false,
                lastUsedAt = 200L
            )
            val camera = RemoteProfile(
                id = "cam_1",
                name = "桌面快门",
                room = "书房",
                category = DeviceCategory.CUSTOM,
                applianceType = ApplianceType.CAMERA,
                isFavorite = false,
                lastUsedAt = 0L
            )
            listOf(dupStreaming, dupFavStb, dupRegularStb, camera).forEach { repo.saveRemote(it) }

            val manager = IrTransmitterManager(context, repoScope).also { managerRef = it }
            val vm = RemoteListViewModel(
                repository = repo,
                transmitterManager = manager,
                brandSearchDebounceMs = 0L
            ).also { store.put("home", it) }

            val collectors = listOf(
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.filteredRemotes.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.searchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.roomSearchResults.collect {} },
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.brandSearchResults.collect {} }
            )
            runCurrent()

            // Same-name devices all appear and follow deterministic sort: favorite first, then room/type/id.
            vm.setSearchQuery("客厅盒子")
            runCurrent()
            assertEquals(
                listOf("dup_fav_stb", "dup_stream", "dup_reg_stb"),
                vm.searchResults.first { it.size == 3 }.map(RemoteProfile::id)
            )

            // Recent sort orders by lastUsedAt descending while keeping deterministic tie-breaks.
            vm.setRecentFirst(true)
            runCurrent()
            assertEquals(
                listOf("dup_reg_stb", "dup_stream", "dup_fav_stb", "cam_1"),
                vm.filteredRemotes.first { it.firstOrNull()?.id == "dup_reg_stb" }.map(RemoteProfile::id)
            )
            vm.setRecentFirst(false)
            runCurrent()

            // Search scope filter chips only cover Remotes, Rooms, and Brands, and clear cleanly.
            vm.setSearchQuery("")
            vm.toggleSearchFilter(HomeSearchFilter.REMOTES)
            runCurrent()
            assertEquals(setOf(HomeSearchFilter.REMOTES), vm.selectedSearchFilters.value)
            assertEquals(4, vm.searchResults.first { it.size == 4 }.size)
            vm.clearSearch()
            runCurrent()
            assertTrue(vm.selectedSearchFilters.value.isEmpty())
            assertEquals(4, vm.searchResults.first { it.size == 4 }.size)

            // Locale switching: zh-CN -> en -> ja -> zh-Hant dynamically updates matches without mutating names.
            vm.setSearchLabels(
                categories = mapOf(DeviceCategory.TV to "电视", DeviceCategory.CUSTOM to "自定义"),
                applianceTypes = mapOf(
                    ApplianceType.SET_TOP_BOX to "机顶盒",
                    ApplianceType.STREAMING_BOX to "网络盒子",
                    ApplianceType.CAMERA to "相机"
                ),
                favorite = "已收藏"
            )
            vm.setSearchQuery("机顶盒")
            runCurrent()
            assertEquals(
                listOf("dup_fav_stb", "dup_reg_stb"),
                vm.searchResults.first { it.map(RemoteProfile::id) == listOf("dup_fav_stb", "dup_reg_stb") }.map(RemoteProfile::id)
            )

            // Switch to English: Chinese type label stops matching, English label starts matching.
            vm.setSearchLabels(
                categories = mapOf(DeviceCategory.TV to "TV", DeviceCategory.CUSTOM to "Custom"),
                applianceTypes = mapOf(
                    ApplianceType.SET_TOP_BOX to "Set-top box",
                    ApplianceType.STREAMING_BOX to "Streaming box",
                    ApplianceType.CAMERA to "Camera"
                ),
                favorite = "Favorite"
            )
            runCurrent()
            assertTrue(vm.searchResults.first { it.isEmpty() }.isEmpty())

            vm.setSearchQuery("Set-top box")
            runCurrent()
            assertEquals(
                listOf("dup_fav_stb", "dup_reg_stb"),
                vm.searchResults.first { it.size == 2 }.map(RemoteProfile::id)
            )
            vm.setSearchQuery("Streaming box")
            runCurrent()
            assertEquals(
                listOf("dup_stream"),
                vm.searchResults.first { it.map(RemoteProfile::id) == listOf("dup_stream") }.map(RemoteProfile::id)
            )
            vm.setSearchQuery("Camera")
            runCurrent()
            assertEquals(
                listOf("cam_1"),
                vm.searchResults.first { it.map(RemoteProfile::id) == listOf("cam_1") }.map(RemoteProfile::id)
            )

            // Switch to Japanese: Hiragana query matches Katakana appliance type labels.
            vm.setSearchLabels(
                categories = mapOf(DeviceCategory.TV to "テレビ", DeviceCategory.CUSTOM to "カスタム"),
                applianceTypes = mapOf(
                    ApplianceType.SET_TOP_BOX to "セットトップボックス",
                    ApplianceType.STREAMING_BOX to "ストリーミング端末",
                    ApplianceType.CAMERA to "カメラ"
                ),
                favorite = "お気に入り"
            )
            vm.setSearchQuery("せっととっぷ")
            runCurrent()
            assertEquals(
                listOf("dup_fav_stb", "dup_reg_stb"),
                vm.searchResults.first { it.size == 2 }.map(RemoteProfile::id)
            )
            vm.setSearchQuery("かめら")
            runCurrent()
            assertEquals(
                listOf("cam_1"),
                vm.searchResults.first { it.map(RemoteProfile::id) == listOf("cam_1") }.map(RemoteProfile::id)
            )

            // Switch to Traditional Chinese.
            vm.setSearchLabels(
                categories = mapOf(DeviceCategory.TV to "電視", DeviceCategory.CUSTOM to "自訂"),
                applianceTypes = mapOf(
                    ApplianceType.SET_TOP_BOX to "機上盒",
                    ApplianceType.STREAMING_BOX to "網路盒子",
                    ApplianceType.CAMERA to "相機"
                ),
                favorite = "已收藏"
            )
            vm.setSearchQuery("機上盒")
            runCurrent()
            assertEquals(
                listOf("dup_fav_stb", "dup_reg_stb"),
                vm.searchResults.first { it.size == 2 }.map(RemoteProfile::id)
            )

            // ensureVisibleForCreatedRemote clears conflicting appliance type filter back to All.
            vm.selectApplianceType(ApplianceType.SET_TOP_BOX)
            vm.ensureVisibleForCreatedRemote(
                RemoteProfile(id = "new_tv", name = "New TV", category = DeviceCategory.TV, applianceType = ApplianceType.TV)
            )
            assertNull(vm.selectedApplianceType.value)
            assertNull(vm.selectedCategory.value)

            vm.selectApplianceType(ApplianceType.SET_TOP_BOX)
            vm.ensureVisibleForCreatedRemote(
                RemoteProfile(id = "new_stb", name = "New STB", category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX)
            )
            assertEquals(ApplianceType.SET_TOP_BOX, vm.selectedApplianceType.value)
            assertEquals(DeviceCategory.TV, vm.selectedCategory.value)

            vm.selectApplianceType(ApplianceType.SET_TOP_BOX)
            vm.ensureVisibleForCreatedRemote(
                RemoteProfile(id = "new_ac", name = "New AC", category = DeviceCategory.AC, applianceType = ApplianceType.AC)
            )
            assertNull(vm.selectedApplianceType.value)
            assertNull(vm.selectedCategory.value)

            // Stored user names remain unchanged across all locale switches and searches.
            assertEquals("客厅盒子", repo.remotes.value.first { it.id == "dup_fav_stb" }.name)
            assertEquals("桌面快门", repo.remotes.value.first { it.id == "cam_1" }.name)

            collectors.forEach { it.cancel() }
            runCurrent()
        } finally {
            withContext(NonCancellable) {
                clearViewModelsAndAwait(store, dispatcher)
                managerRef?.release()
                repoScope.coroutineContext[Job]!!.cancelAndJoin()
                repoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }
}
