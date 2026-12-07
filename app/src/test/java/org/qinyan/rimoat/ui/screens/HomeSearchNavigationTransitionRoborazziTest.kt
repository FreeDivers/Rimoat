package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.MotionTransitionStyle
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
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
class HomeSearchNavigationTransitionRoborazziTest {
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

    private fun createHomeViewModel(
        profiles: List<RemoteProfile>,
        extraRooms: List<String> = emptyList()
    ): Pair<RemoteListViewModel, BackupViewModel> {
        AppStrings.initialize(app)
        val remotesDir = app.filesDir.resolve("remotes").apply {
            deleteRecursively()
            mkdirs()
        }
        profiles.forEachIndexed { index, profile ->
            remotesDir.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            extraRooms.forEach { repository.editRoom(null, it) }
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val homeVm = RemoteListViewModel(
            repository = repository,
            transmitterManager = manager,
            brandSearchDebounceMs = 0L
        )
        val backupVm = BackupViewModel(repository, BackupFileStore(app), ThemePreferences(app).isDynamicColorSupported)
        return homeVm to backupVm
    }

    @Test
    fun clickingSearchRemoteCardUsesSharedAxisHandoffWithoutClearingMidExit() {
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", brand = "格力", room = "卧室", category = DeviceCategory.AC)
        val (homeVm, backupVm) = createHomeViewModel(listOf(tv, ac))

        var currentPage by mutableStateOf("list")
        var handoffTarget by mutableStateOf<String?>(null)
        val armed = object { var value = false }

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(
                    targetState = currentPage,
                    contentKey = { it },
                    isBack = { _, to -> to == "list" },
                    retain = { it == "list" },
                    transitionStyle = { from, to ->
                        if (from == "list" && to == handoffTarget) {
                            MotionTransitionStyle.SHARED_AXIS_ENTER
                        } else {
                            MotionTransitionStyle.SLIDE
                        }
                    }
                ) { page ->
                    if (page == "list") {
                        RemoteListScreen(
                            viewModel = homeVm,
                            onRemoteClick = { id ->
                                val fromSearch = armed.value
                                armed.value = false
                                handoffTarget = if (fromSearch) "control:$id" else null
                                currentPage = "control:$id"
                            },
                            onAddRemoteClick = {},
                            onSearchNavigationStarting = { armed.value = true },
                            backupViewModel = backupVm
                        )
                    } else {
                        ProvideExpressiveCanvas {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(ExpressiveSurface.canvas)
                                    .testTag("dest_control_page"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "目标遥控页:$page",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        compose.waitUntil(5_000) { homeVm.filteredRemotes.value.size == 2 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.searchQuery.value == "卧室" && homeVm.searchResults.value.map { it.id } == listOf(ac.id)
        }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        try {
            compose.onNode(hasText(ac.name) and hasAnyAncestor(hasTestTag("home_search_results"))).performClick()

            val destLeftPositions = mutableListOf<Float>()
            var sawSearchAliveWithQueryMidExit = false
            var capturedMid = false

            repeat(35) { frame ->
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val searchOpen = compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes().isNotEmpty()
                val destNodes = compose.onAllNodesWithTag("dest_control_page", useUnmergedTree = true).fetchSemanticsNodes()
                if (destNodes.isNotEmpty()) {
                    destLeftPositions += destNodes.first().boundsInRoot.left
                }
                if (searchOpen && frame in 2..6) {
                    // During the search exit fade, the query must stay frozen (never prematurely cleared).
                    assertEquals("Search query was cleared prematurely at frame $frame", "卧室", homeVm.searchQuery.value)
                    sawSearchAliveWithQueryMidExit = true
                    if (!capturedMid && frame >= 3) {
                        capturedMid = true
                        screenshotDifferences.collectScreenshotDifference {
                            compose.onRoot().captureRoboImage(
                                "src/test/screenshots/home_search_nav_remote_mid.webp",
                                roborazziOptions = options
                            )
                        }
                    }
                }
            }

            assertTrue("Expected search overlay to animate out while keeping query frozen", sawSearchAliveWithQueryMidExit)
            assertTrue(
                "Expected destination page to animate smoothly from right offset to 0, got $destLeftPositions",
                destLeftPositions.size >= 4 && destLeftPositions.first() > 5f && destLeftPositions.last() < 0.5f
            )
            // Monotonic leftward arrival with zero overshoot.
            for (i in 1 until destLeftPositions.size) {
                assertTrue(
                    "Destination page reversed at frame $i: prev=${destLeftPositions[i - 1]}, curr=${destLeftPositions[i]}",
                    destLeftPositions[i] <= destLeftPositions[i - 1] + 0.5f
                )
            }

            // After handoff finishes: search dialog is closed, session is cleared, destination is settled.
            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
            assertEquals("", homeVm.searchQuery.value)
            assertTrue(homeVm.selectedSearchFilters.value.isEmpty())
            compose.onNodeWithTag("dest_control_page").assertIsDisplayed()
            screenshotDifferences.collectScreenshotDifference {
                compose.onRoot().captureRoboImage(
                    "src/test/screenshots/home_search_nav_remote_settled.webp",
                    roborazziOptions = options
                )
            }

            // Returning to Home and re-opening search must work cleanly.
            compose.mainClock.autoAdvance = true
            handoffTarget = null
            currentPage = "list"
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed()
            compose.onNodeWithTag("home_search_expanded_placeholder", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun clickingRoomCardInSearchAnimatesRoomSubViewInAndOutWithoutFlashingEmpty() {
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "客厅空调", brand = "格力", room = "客厅", category = DeviceCategory.AC)
        val (homeVm, backupVm) = createHomeViewModel(listOf(tv, ac), extraRooms = listOf("书房"))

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
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            homeVm.roomSearchResults.value.size == 2
        }
        compose.waitForIdle()
        val roomRow = compose.onNode(hasText("客厅") and hasAnyAncestor(hasTestTag("home_search_results")))
        roomRow.assertIsDisplayed()

        compose.mainClock.autoAdvance = false
        try {
            roomRow.performClick()
            val enterLeftPositions = mutableListOf<Float>()
            var capturedMid = false
            repeat(35) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val nodes = compose.onAllNodesWithTag("home_search_room_results", useUnmergedTree = true).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    val bounds = nodes.first().boundsInRoot
                    if (bounds.width > 0f) {
                        val left = bounds.left
                        enterLeftPositions += left
                        if (!capturedMid && left > 40f && left < 300f) {
                            capturedMid = true
                            screenshotDifferences.collectScreenshotDifference {
                                compose.onRoot().captureRoboImage(
                                    "src/test/screenshots/home_search_room_enter_mid.webp",
                                    roborazziOptions = options
                                )
                            }
                        }
                    }
                }
            }

            assertTrue(
                "Expected room sub-view to slide in over multiple frames, got $enterLeftPositions",
                enterLeftPositions.size >= 4 && enterLeftPositions.first() > 40f && enterLeftPositions.last() < 1f
            )
            for (i in 1 until enterLeftPositions.size) {
                assertTrue(
                    "Room sub-view enter trajectory reversed at frame $i: prev=${enterLeftPositions[i - 1]}, curr=${enterLeftPositions[i]}",
                    enterLeftPositions[i] <= enterLeftPositions[i - 1] + 0.5f
                )
            }

            // Now navigate back from room sub-view: verify smooth rightward exit without flashing empty room text.
            compose.onAllNodesWithTag("home_search_manage_rooms").assertCountEquals(1)
            // Click the room sub-view's own back arrow (first back button in top-to-bottom layout; bottom search bar back is second).
            compose.onAllNodes(
                androidx.compose.ui.test.hasContentDescription(app.getString(R.string.screen_back))
            )[0].performClick()

            val exitLeftPositions = mutableListOf<Float>()
            val emptyRoomText = app.getString(R.string.search_room_empty)
            repeat(35) { frame ->
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val roomNodes = compose.onAllNodesWithTag("home_search_room_results", useUnmergedTree = true).fetchSemanticsNodes()
                if (roomNodes.isNotEmpty()) {
                    val bounds = roomNodes.first().boundsInRoot
                    if (bounds.width > 0f) {
                        exitLeftPositions += bounds.left
                    }
                    // Must NEVER flash "empty room" during the slide-out animation.
                    assertEquals(
                        "Room sub-view flashed empty state at exit frame $frame",
                        0,
                        compose.onAllNodes(hasText(emptyRoomText), useUnmergedTree = true).fetchSemanticsNodes().size
                    )
                }
            }

            assertTrue(
                "Expected room sub-view to slide out rightward, got $exitLeftPositions",
                exitLeftPositions.size >= 3 && exitLeftPositions.last() > exitLeftPositions.first() + 30f
            )
            assertEquals(null, homeVm.activeSearchRoom.value)
            compose.onAllNodesWithTag("home_search_room_results").assertCountEquals(0)
            compose.onNodeWithTag("home_search_chip_rooms").assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun singleCategoryBrandEntryUpdatesDuringPageTransitionWithoutFreezingOnLoading() {
        AppStrings.initialize(app)
        val ac = IrCategory(2, "空调", "AC", "air")
        val daikin = IrBrand(18, "大金", "Daikin", "daijin", 10)
        val fakeCatalog = object : IrCatalog {
            override suspend fun getCategories(): List<IrCategory> = listOf(ac)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> = listOf(daikin)
            override suspend fun getCategoriesForBrand(brandIdx: Int): List<IrCategory> = listOf(ac)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> =
                listOf(IrRemoteModel("R_AC_18", 2, "空调", 18, "大金", "Daikin", 1, "M1", 1))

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
        val repo = RemoteRepository(app, scope)
        runBlocking { repo.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        val store = ViewModelStore()
        val addVm = AddRemoteViewModel(fakeCatalog, repo, manager).also { store.put("add", it) }

        // Synchronously startFromBrand BEFORE first composition of AddRemoteScreen (just like AppNavHost now does).
        addVm.startFromBrand(daikin)

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    // Simulate being mid-transition (LocalMotionActive = false): single-category brand must
                    // still settle straight into WIZARD instead of staying frozen on CATEGORY loading.
                    CompositionLocalProvider(LocalMotionActive provides false) {
                        AddRemoteScreen(
                            viewModel = addVm,
                            onBack = {},
                            onRemoteCreated = {}
                        )
                    }
                }
            }

            compose.waitUntil(5_000) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !addVm.uiState.value.isLoading
            }
            compose.waitForIdle()
            val expectedTitle = app.getString(R.string.screen_match_brand, "大金")
            compose.onNodeWithText(expectedTitle, useUnmergedTree = true).assertIsDisplayed()
            assertFalse(addVm.uiState.value.isLoading)
            screenshotDifferences.collectScreenshotDifference {
                compose.onRoot().captureRoboImage(
                    "src/test/screenshots/home_search_nav_brand_settled.webp",
                    roborazziOptions = options
                )
            }
        } finally {
            store.clear()
        }
    }
}
