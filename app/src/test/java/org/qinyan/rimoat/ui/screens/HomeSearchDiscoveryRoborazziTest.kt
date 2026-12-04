package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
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
        var manageRoomsClicks = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = homeVm,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onBrandClick = { clickedBrand = it },
                    onManageRoomsClick = { manageRoomsClicks++ },
                    backupViewModel = backupVm
                )
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }

        // 1. Expand search bar (empty query -> FilterChips + all remotes).
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed()
        capture("chips_empty_query")

        // 2. Search "格力" -> shows Remotes section + Brands section.
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("格力")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value == "格力" && homeVm.brandSearchResults.value.isNotEmpty()
        }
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

        // Tap brand invokes callback.
        compose.onNodeWithText("小米").performClick()
        compose.waitForIdle()
        assertEquals(483, clickedBrand?.brandIdx)
        assertEquals(0, manageRoomsClicks)
    }
}
