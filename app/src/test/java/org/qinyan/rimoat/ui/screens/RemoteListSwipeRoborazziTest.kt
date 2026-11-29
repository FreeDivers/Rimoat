package org.qinyan.rimoat.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.SwipeRemoteCard
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RemoteListSwipeRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val store = ViewModelStore()
    private lateinit var manager: IrTransmitterManager
    private val tv = RemoteProfile("living_tv", "客厅电视", category = DeviceCategory.TV, room = "客厅")
    private val fan = RemoteProfile("bedroom_fan", "卧室风扇", category = DeviceCategory.FAN, room = "卧室")
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After fun cleanup() {
        compose.runOnUiThread { store.clear() }
        if (::manager.isInitialized) manager.release()
        runBlocking { job.cancelAndJoin() }
    }

    private fun showHome(
        profiles: List<RemoteProfile> = listOf(tv, fan),
        dark: Boolean = false,
        pureBlackBackground: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        onOpen: (String) -> Unit = {},
        onAdd: () -> Unit = {}
    ): PageViewModelFixture {
        AppStrings.initialize(app)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            profiles.forEach { repository.saveRemote(it) }
        }
        manager = IrTransmitterManager(app, scope)
        val vm = PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
        store.put("home", vm)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false, pureBlackBackground = pureBlackBackground) {
                    RemoteListScreen(vm.home, onOpen, onAdd, backupViewModel = vm.homeBackup)
                }
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == profiles.size }
        compose.waitForIdle()
        return vm
    }

    private fun swipeBlank(left: Boolean = true) {
        compose.onNodeWithTag("home_results").performTouchInput {
            val start = Offset(width * .8f, height * .75f)
            val end = Offset(width * .2f, start.y)
            swipe(if (left) start else end, if (left) end else start, durationMillis = 400)
        }
        compose.waitForIdle()
    }

    private fun assertCategory(vm: PageViewModelFixture, category: DeviceCategory?, label: Int) {
        compose.runOnIdle { assertEquals(category, vm.home.selectedCategory.value) }
        compose.onNodeWithText(app.getString(label)).assertIsSelected()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage(
        "src/test/screenshots/home_swipe_$name.webp", roborazziOptions = options
    )

    @Test fun blankSwipesFollowTabsInBothDirectionsIncludingEmptyCategoriesAndEdges() {
        val vm = showHome()
        capture("all_before")
        swipeBlank(left = false)
        assertCategory(vm, null, R.string.screen_category_all)
        swipeBlank()
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.onNodeWithText(fan.name).assertDoesNotExist()
        capture("tv_after")
        swipeBlank()
        assertCategory(vm, DeviceCategory.AC, R.string.screen_category_ac)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.isEmpty() }
        compose.onNodeWithText(app.getString(R.string.screen_filter_empty)).assertIsDisplayed()
        capture("empty_ac_after")
        val remaining = listOf(
            DeviceCategory.FAN to R.string.screen_category_fan,
            DeviceCategory.PROJECTOR to R.string.screen_category_projector,
            DeviceCategory.AUDIO to R.string.screen_category_audio,
            DeviceCategory.CUSTOM to R.string.screen_category_custom
        )
        remaining.forEach { (category, label) ->
            swipeBlank()
            assertCategory(vm, category, label)
        }
        swipeBlank()
        assertCategory(vm, DeviceCategory.CUSTOM, R.string.screen_category_custom)
        val reverse = remaining.dropLast(1).reversed() + listOf(
            DeviceCategory.AC to R.string.screen_category_ac,
            DeviceCategory.TV to R.string.screen_category_tv,
            null to R.string.screen_category_all
        )
        reverse.forEach { (category, label) ->
            swipeBlank(left = false)
            assertCategory(vm, category, label)
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.onNodeWithText(fan.name).assertIsDisplayed()
    }

    @Test fun swipingKeepsSearchRoomAndSortFilters() {
        val vm = showHome()
        compose.onNode(hasSetTextAction()).performTextInput("客厅")
        compose.runOnIdle {
            vm.home.selectRoom("客厅")
            vm.home.setRecentFirst(true)
        }
        swipeBlank()
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        swipeBlank()
        compose.onNodeWithText(app.getString(R.string.screen_search_empty)).assertIsDisplayed()
        swipeBlank(left = false)
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("客厅", vm.home.searchQuery.value)
            assertEquals("客厅", vm.home.selectedRoom.value)
            assertTrue(vm.home.recentFirst.value)
        }
    }

    @Test fun cardTapFavoriteAndDeleteKeepTheirOwnActions() {
        val opened = mutableListOf<String>()
        val vm = showHome(onOpen = { opened += it })
        compose.onNodeWithText(tv.name).performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(tv.id), opened) }
        compose.onNodeWithText(tv.name).performTouchInput { swipeRight() }
        compose.waitUntil(5_000) { vm.home.allRemotes.value.first { it.id == tv.id }.isFavorite }
        assertCategory(vm, null, R.string.screen_category_all)
        capture("card_favorite")
        compose.onNodeWithText(tv.name).performTouchInput { swipeLeft() }
        compose.waitUntil(5_000) { vm.home.allRemotes.value.none { it.id == tv.id } }
        compose.onNodeWithText(fan.name).assertIsDisplayed()
        assertCategory(vm, null, R.string.screen_category_all)
        val trashedOne = app.resources.getQuantityString(R.plurals.screen_trashed_remotes, 1, 1)
        val undoLabel = app.getString(R.string.screen_undo)
        compose.onNodeWithText(trashedOne).assertIsDisplayed()
        compose.onNodeWithText(undoLabel).assertIsDisplayed()
        capture("card_trashed")
        compose.onNodeWithText(undoLabel).performClick()
        compose.waitUntil(5_000) { vm.home.allRemotes.value.any { it.id == tv.id } }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        capture("card_undone")
        compose.runOnIdle { assertEquals(listOf(tv.id), opened) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun consecutiveLeftSwipesCombineUndoSnackbarAndRestoreAllInCompactAmoledLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val vm = showHome(dark = true, pureBlackBackground = true)
            compose.onNodeWithText(tv.name).performTouchInput { swipeLeft() }
            compose.waitUntil(5_000) { vm.home.allRemotes.value.none { it.id == tv.id } }
            compose.waitForIdle()
            compose.onNodeWithText(fan.name).performScrollTo()
            compose.onNodeWithText(fan.name).performTouchInput { swipeLeft() }
            compose.waitUntil(5_000) { vm.home.allRemotes.value.isEmpty() }
            compose.waitForIdle()

            val trashedTwo = app.resources.getQuantityString(R.plurals.screen_trashed_remotes, 2, 2)
            val undoLabel = app.getString(R.string.screen_undo)
            compose.onNodeWithText(trashedTwo).assertIsDisplayed()
            compose.onNodeWithText(undoLabel).assertIsDisplayed()
            capture("batch_trashed_dark_compact")

            compose.onNodeWithText(undoLabel).performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.home.trashBusy.value && vm.home.allRemotes.value.size == 2
            }
            compose.waitForIdle()
            assertNull(vm.home.errorMessage.value)
            compose.onNodeWithText(tv.name).assertIsDisplayed()
            compose.onNodeWithText(fan.name).assertIsDisplayed()
            capture("batch_undone_dark_compact")
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test fun swipeLeftWaitsForSlowRemovalAndOnlySnapsBackOnFailure() {
        AppStrings.initialize(app)
        val pendingRemoval = CompletableDeferred<Boolean>()
        var removeSuccess by mutableStateOf(false)
        var visible by mutableStateOf(true)
        var favorites = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                if (visible) {
                    SwipeRemoteCard(
                        favorite = false,
                        onFavorite = { favorites++ },
                        onRemove = {
                            if (removeSuccess) pendingRemoval.await() else false
                        },
                        modifier = Modifier.fillMaxWidth().height(72.dp)
                    ) {
                        Box(Modifier.fillMaxWidth().height(72.dp).testTag("swipe_card_body")) {
                            Text("测试卡片")
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("failed_delete_before")

        // Removal failure must spring back to 0f and keep the card usable.
        compose.onNodeWithTag("swipe_card_body").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val recoveredBounds = compose.onNodeWithTag("swipe_card_body").fetchSemanticsNode().boundsInRoot
        assertEquals(0f, recoveredBounds.left, 1f)
        capture("failed_delete_recovered")

        compose.onNodeWithTag("swipe_card_body").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(1, favorites)

        // Slow removal (> 700ms) must stay off-screen instead of bouncing back at 700ms.
        removeSuccess = true
        compose.onNodeWithTag("swipe_card_body").performTouchInput { swipeLeft() }
        compose.mainClock.advanceTimeBy(900)
        compose.waitForIdle()
        val hiddenBounds = compose.onNodeWithTag("swipe_card_body").fetchSemanticsNode().boundsInRoot
        assertTrue(hiddenBounds.right <= 1f)

        pendingRemoval.complete(true)
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
    }

    @Test fun shortOrCancelledDragsDoNotChangeTabsAndTabClicksStillWork() {
        val vm = showHome()
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        compose.onNodeWithTag("home_results").performTouchInput {
            val start = Offset(width * .7f, height * .75f)
            swipe(start, start - Offset(40f, 0f), durationMillis = 300)
        }
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        compose.onNodeWithTag("home_results").performTouchInput {
            down(Offset(width * .8f, height * .75f))
            moveTo(Offset(width * .2f, height * .75f), delayMillis = 300)
            cancel()
        }
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        swipeBlank(left = false)
        assertCategory(vm, null, R.string.screen_category_all)
    }

    @Test fun verticalListScrollDoesNotChangeCategory() {
        val profiles = (0..19).map { RemoteProfile("tv_$it", "电视 $it", category = DeviceCategory.TV) }
        val vm = showHome(profiles)
        val firstVisibleName = vm.home.filteredRemotes.value.first().name
        compose.onNodeWithText(firstVisibleName).assertIsDisplayed()
        compose.onNodeWithTag("home_results").performTouchInput { swipeUp() }
        compose.onNodeWithText(firstVisibleName).assertDoesNotExist()
        assertCategory(vm, null, R.string.screen_category_all)
        compose.runOnIdle { assertEquals(profiles.size, vm.home.allRemotes.value.size) }
    }

    @Test fun emptyLibrarySwipesKeepTheAddActionAvailable() {
        var adds = 0
        val vm = showHome(emptyList(), onAdd = { adds++ })
        swipeBlank()
        swipeBlank(left = false)
        compose.runOnIdle { assertNull(vm.home.selectedCategory.value) }
        compose.onNodeWithText(app.getString(R.string.screen_no_saved_remotes)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_add_remote)).performClick()
        compose.runOnIdle { assertEquals(1, adds) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeBlankSwipesUpdateCategoryChips() {
        val vm = showHome(dark = true)
        capture("landscape_before")
        swipeBlank()
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        capture("landscape_after")
        swipeBlank(left = false)
        assertCategory(vm, null, R.string.screen_category_all)
    }

    @Test fun rightToLeftLayoutFollowsTheVisibleTabOrder() {
        val vm = showHome(direction = LayoutDirection.Rtl)
        swipeBlank(left = false)
        assertCategory(vm, DeviceCategory.TV, R.string.screen_category_tv)
        swipeBlank()
        assertCategory(vm, null, R.string.screen_category_all)
    }

    @Test fun roomEditsKeepHomeFilterAndIndependentErrors() {
        val vm = showHome(listOf(tv))
        compose.runOnIdle { vm.home.selectRoom(tv.room) }
        compose.runOnIdle { vm.rooms.editRoom(tv.room, "Study") {} }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.selectedRoom.value == "Study" || vm.rooms.errorMessage.value != null
        }
        assertNull(vm.rooms.errorMessage.value)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.singleOrNull()?.room == "Study" }
        compose.runOnIdle { vm.rooms.editRoom("Study", " ") {} }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.rooms.errorMessage.value != null
        }
        assertNull(vm.home.errorMessage.value)
        assertNull(vm.backup.errorMessage.value)
        assertNull(vm.trashModel.errorMessage.value)
        compose.runOnIdle { vm.home.clearError() }
        assertNotNull(vm.rooms.errorMessage.value)
        compose.runOnIdle { vm.rooms.editRoom("Study", null) {} }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.selectedRoom.value == null && vm.home.allRemotes.value.single().room.isBlank()
        }
    }
}
