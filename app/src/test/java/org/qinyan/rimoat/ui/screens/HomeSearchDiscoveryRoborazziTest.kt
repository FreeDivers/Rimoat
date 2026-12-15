package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.learning.KeyLearnStatus
import org.qinyan.rimoat.ui.learning.WizardStep
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeSearchDiscoveryRoborazziTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun cleanup() {
        RuntimeEnvironment.setFontScale(1f)
        managers.forEach { it.release() }
        runBlocking { job.cancelAndJoin() }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/home_search_discovery_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun captureFilterChipsGroupedResultsRoomSubViewAndPopularBrands() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val popularBrands = listOf(
            IrBrand(483, "小米", "Xiaomi", "xiaomi", 25),
            IrBrand(25, "格力", "Gree", "geli", 13),
            IrBrand(40, "美的", "Midea", "meidi", 24),
            IrBrand(59, "索尼", "Sony", "suoni", 158),
            IrBrand(48, "松下", "Panasonic", "songxia", 76)
        )
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            loadBrands = { ids -> popularBrands.filter { it.brandIdx in ids }.associateBy { it.brandIdx } },
            searchCatalogBrands = { query, _ ->
                popularBrands.filter {
                    it.nameCn.contains(query, ignoreCase = true) ||
                        it.nameEn.contains(query, ignoreCase = true) ||
                        it.pinyin.contains(query, ignoreCase = true)
                }
            },
            loadPopularBrands = { popularBrands },
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)
        var clickedBrand: IrBrand? = null
        var learnClickedBrand: IrBrand? = null
        var manageRoomsClicks = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onBrandClick = { clickedBrand = it },
                    onLearnBrandClick = { learnClickedBrand = it },
                    onManageRoomsClick = { manageRoomsClicks++ },
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }

        // 1. Expand search bar (empty query -> FilterChips + all remotes).
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed()
        capture("chips_empty_query")

        // 2. Search "格力" -> shows Remotes section + Brands section.
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("格力")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value == "格力" &&
                homeVm.searchResults.value.size == 1 &&
                homeVm.brandSearchResults.value.size == 1
        }
        compose.onAllNodesWithContentDescription(app.getString(R.string.control_more_options)).assertCountEquals(1)
        capture("grouped_results")

        // 3. Clear query & tap Rooms chip -> shows all rooms including empty room ("书房").
        compose.onNodeWithTag("home_search_expanded_input").performTextClearance()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithText("书房").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.search_room_empty_short)).assertIsDisplayed()
        capture("rooms_chip")

        // 4. Tap "客厅" -> enters room sub-view with "管理房间" button.
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == "客厅" && homeVm.activeRoomRemotes.value.size == 2
        }
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview")

        // Return from room sub-view, switch to Brands chip -> shows popular brands.
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == null
        }
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        capture("brands_chip")

        // Open MoreVert overflow menu on the first brand row (Xiaomi, 483) -> shows Match remote & Learn remote.
        val moreDesc = app.getString(R.string.control_more_options)
        compose.onAllNodesWithContentDescription(moreDesc)[0].assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).assertIsDisplayed()
        capture("brand_overflow_menu")

        // Tap "Learn remote" in menu -> invokes onLearnBrandClick and clears search filters on collapse.
        compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(483, learnClickedBrand?.brandIdx)
        assertEquals(null, clickedBrand)

        // Re-open search, re-select Brands chip, open menu for Gree (second brand row, 25), tap "Match remote".
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        compose.onAllNodesWithContentDescription(moreDesc)[1].assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(25, clickedBrand?.brandIdx)

        // Re-open search, re-select Brands chip, tap brand row directly -> invokes onBrandClick.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_brands").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.brandSearchResults.value.size == popularBrands.size
        }
        compose.onNodeWithText("小米").performClick()
        compose.waitUntil(5_000) { homeVm.selectedSearchFilters.value.isEmpty() }
        compose.waitForIdle()
        assertEquals(483, clickedBrand?.brandIdx)
        assertEquals(0, manageRoomsClicks)
    }

    @Test
    fun roomSubViewSyncsWhenRoomRenamedOrDeleted() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val roomVm = RoomViewModel(repository, homeVm::onRoomEdited)
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }

        // Expand search, switch to Rooms chip, and open "客厅" room sub-view.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.activeSearchRoom.value == "客厅" && homeVm.activeRoomRemotes.value.size == 2
        }
        compose.onNode(hasText("客厅") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("客厅电视") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview_before_edit")

        // Rename "客厅" -> "起居室" via RoomViewModel callback; sub-view updates to new room name and keeps remotes.
        var renamed = false
        roomVm.editRoom("客厅", "起居室") { renamed = true }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            renamed && homeVm.activeSearchRoom.value == "起居室" &&
                homeVm.activeRoomRemotes.value.size == 2 &&
                homeVm.activeRoomRemotes.value.all { it.room == "起居室" }
        }
        compose.waitForIdle()
        compose.onNode(hasText("起居室") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText("客厅电视") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithTag("home_search_manage_rooms").assertIsDisplayed()
        capture("room_subview_after_rename")

        // Delete "起居室" via RoomViewModel callback; activeSearchRoom resets to null and exits to search results.
        var deleted = false
        roomVm.editRoom("起居室", null) { deleted = true }
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            deleted && homeVm.activeSearchRoom.value == null &&
                homeVm.roomSearchResults.value.map { it.name } == listOf("书房")
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed()
        compose.onNode(hasText("书房") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onAllNodes(hasText("起居室") and hasAnyAncestor(isDialog())).assertCountEquals(0)
        capture("room_subview_after_delete")
    }

    @Test
    fun prefilledBrandWizardShowsNormalAndOtherTitlesAndSavesBrandIdx() {
        AppStrings.initialize(app)
        ThemePreferences(app).setSuppressRotationPrompt(true)
        val sony = IrBrand(59, "索尼", "Sony", "suoni", 158)
        val otherBrand = IrBrand(0, "其他", "Other", "qita", 10)
        val learnerManager = IrLearnerManager(context = null).apply {
            mockLearner.setSimulatedDelayMs(0L)
        }
        val store = ViewModelStore()
        val normalVm = CustomRemoteWizardViewModel(
            learnerManager = learnerManager,
            initialBrand = sony
        ).also { store.put("normal", it) }
        val otherVm = CustomRemoteWizardViewModel(
            learnerManager = learnerManager,
            initialBrand = otherBrand
        ).also { store.put("other", it) }

        var activeVm by mutableStateOf(normalVm)
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CustomRemoteWizardScreen(
                        viewModel = activeVm,
                        onBack = {},
                        onRemoteCreated = {}
                    )
                }
            }
            compose.waitForIdle()

            // Normal brand: Step 1 title uses screen_choose_brand_category_for, no default selection, silent exit ready.
            compose.onNodeWithText(app.getString(R.string.screen_choose_brand_category_for, "索尼")).assertIsDisplayed()
            compose.onAllNodes(isSelected()).assertCountEquals(0)
            assertFalse(normalVm.uiState.value.hasDraftProgress)
            capture("wizard_prefilled_brand_setup")

            // Learn one key and verify Step 3 review prefills brand and writes brandIdx on save.
            normalVm.selectApplianceTypeAndStart(ApplianceType.TV)
            val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560))
            learnerManager.attachTestReceiver(signal)
            normalVm.startLearningCurrentKey()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                normalVm.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED
            }
            normalVm.confirmCurrentKey()
            normalVm.finishEarly()
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                normalVm.uiState.value.step == WizardStep.REVIEW
            }
            compose.onNodeWithText("索尼 电视").assertIsDisplayed()
            compose.onNodeWithContentDescription("索尼").assertIsDisplayed()
            normalVm.setRemoteName("客厅索尼电视")
            var saved: RemoteProfile? = null
            normalVm.saveRemote { saved = it }
            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                saved != null
            }
            assertEquals("索尼", saved?.brand)
            assertEquals(59, saved?.brandIdx)

            // "Other" brand: Step 1 title uses screen_choose_other_brand_category, silent exit ready.
            activeVm = otherVm
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_choose_other_brand_category)).assertIsDisplayed()
            compose.onAllNodes(isSelected()).assertCountEquals(0)
            assertFalse(otherVm.uiState.value.hasDraftProgress)
            capture("wizard_prefilled_other_brand_setup")
        } finally {
            learnerManager.cancel()
            store.clear()
        }
    }

    @Test
    fun darkSearchFilterChipsToggleAndKeepContrast() {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", brandIdx = 59, room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅格力空调", brand = "格力", brandIdx = 25, room = "客厅", category = DeviceCategory.AC)
        listOf(tv, ac).forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.editRoom(null, "书房")
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_rooms").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_brands").assertIsNotSelected()

        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.onNodeWithTag("home_search_chip_rooms").assertIsSelected()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_brands").assertIsNotSelected()
        capture("dark_chips")
    }
}
