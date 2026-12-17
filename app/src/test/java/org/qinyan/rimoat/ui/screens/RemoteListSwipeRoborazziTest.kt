package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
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
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.cardBrandLabel
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.junit.rules.ErrorCollector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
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
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val store = ViewModelStore()
    private val repositories = mutableListOf<RemoteRepository>()
    private lateinit var manager: IrTransmitterManager
    private val tv = RemoteProfile("living_tv", "客厅电视", category = DeviceCategory.TV, room = "客厅")
    private val fan = RemoteProfile("bedroom_fan", "卧室风扇", category = DeviceCategory.FAN, room = "卧室")
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After fun cleanup() {
        repositories.forEach { it.beforeWriteForTest = null }
        compose.runOnUiThread { store.clear() }
        if (::manager.isInitialized) manager.release()
        runBlocking { job.cancelAndJoin() }
        repositories.forEach { it.close() }
        repositories.clear()
    }

    private fun showHome(
        profiles: List<RemoteProfile> = listOf(tv, fan),
        dark: Boolean = false,
        pureBlackBackground: Boolean = false,
        dynamic: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        onOpen: (String) -> Unit = {},
        onAdd: () -> Unit = {}
    ): PageViewModelFixture {
        AppStrings.initialize(app)
        val repository = RemoteRepository(app, scope).also { repositories += it }
        runBlocking {
            repository.awaitLoaded()
            profiles.forEach { repository.saveRemote(it) }
        }
        manager = IrTransmitterManager(app, scope)
        val vm = PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app),
            org.qinyan.rimoat.data.db.IrDatabaseRepository(app)::getBrandsById)
        store.put("home", vm)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = pureBlackBackground) {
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

    private fun capture(name: String) = screenshotDifferences.collectScreenshotDifference {
        compose.onRoot().captureRoboImage("src/test/screenshots/home_swipe_$name.webp", roborazziOptions = options)
    }
    private fun captureDialog(name: String) = screenshotDifferences.collectScreenshotDifference {
        compose.waitForIdle()
        compose.onNode(isDialog()).captureRoboImage("src/test/screenshots/home_dialog_$name.webp", roborazziOptions = options)
    }

    @Test fun blankSwipesDoNotChangeCategoryAndCascadingFilterUpdatesGrid() {
        val vm = showHome()
        capture("all_before")
        swipeBlank(left = false)
        assertNull(vm.home.selectedCategory.value)
        swipeBlank()
        assertNull(vm.home.selectedCategory.value)
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(app.getString(R.string.screen_category_ac)).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.onNodeWithText(fan.name).assertDoesNotExist()
        capture("tv_after")
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_room").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("卧室").performClick()
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.isEmpty() }
        compose.onNodeWithText(app.getString(R.string.screen_filter_empty)).assertIsDisplayed()
        capture("empty_ac_after")
        compose.onNodeWithText(app.getString(R.string.screen_reset_filters)).performClick()
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.onNodeWithText(fan.name).assertIsDisplayed()
    }

    @Test fun swipingKeepsSearchRoomAndSortFilters() {
        val vm = showHome()
        compose.runOnIdle {
            vm.home.setSearchQuery("客厅")
            vm.home.selectRoom("客厅")
            vm.home.setRecentFirst(true)
        }
        swipeBlank()
        compose.runOnIdle {
            assertNull(vm.home.selectedCategory.value)
            assertEquals("客厅", vm.home.searchQuery.value)
            assertEquals("客厅", vm.home.selectedRoom.value)
            assertTrue(vm.home.recentFirst.value)
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
    }

    @Test fun cardTapFavoriteAndDeleteKeepTheirOwnActions() {
        val opened = mutableListOf<String>()
        val vm = showHome(onOpen = { opened += it })
        compose.onNodeWithText(tv.name).performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(tv.id), opened) }
        // Horizontal swipes on 2-column grid cards do not accidentally favorite or delete.
        compose.onNodeWithText(tv.name).performTouchInput { swipeRight() }
        compose.onNodeWithText(tv.name).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertFalse(vm.home.allRemotes.value.first { it.id == tv.id }.isFavorite)
        assertEquals(2, vm.home.allRemotes.value.size)
        // Long-press opens the action menu for favoriting.
        compose.onNodeWithText(tv.name).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_favorite)).performClick()
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.allRemotes.value.first { it.id == tv.id }.isFavorite
        }
        capture("card_favorite")
        // Delete via overflow menu and undo via Snackbar.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.allRemotes.value.none { it.id == tv.id }
        }
        compose.onNodeWithText(fan.name).assertIsDisplayed()
        val trashedOne = app.resources.getQuantityString(R.plurals.screen_trashed_remotes, 1, 1)
        val undoLabel = app.getString(R.string.screen_undo)
        compose.onNodeWithText(trashedOne).assertIsDisplayed()
        compose.onNodeWithText(undoLabel).assertIsDisplayed()
        capture("card_trashed")
        compose.onNodeWithText(undoLabel).performClick()
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.allRemotes.value.any { it.id == tv.id }
        }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        capture("card_undone")
        compose.runOnIdle { assertEquals(listOf(tv.id), opened) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun consecutiveDeletesCombineUndoSnackbarAndRestoreAllInCompactAmoledLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val vm = showHome(dark = true, pureBlackBackground = true)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.home.allRemotes.value.none { it.id == tv.id }
            }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, fan.name)).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_trash_remote)).performClick()
            compose.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.home.allRemotes.value.isEmpty()
            }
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

    @Test fun shortOrCancelledDragsDoNotChangeCategoryAndMenuClicksStillWork() {
        val vm = showHome()
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        assertEquals(DeviceCategory.TV, vm.home.selectedCategory.value)
        compose.onNodeWithTag("home_results").performTouchInput {
            val start = Offset(width * .7f, height * .75f)
            swipe(start, start - Offset(40f, 0f), durationMillis = 300)
        }
        assertEquals(DeviceCategory.TV, vm.home.selectedCategory.value)
        swipeBlank(left = false)
        assertEquals(DeviceCategory.TV, vm.home.selectedCategory.value)
    }

    @Test fun verticalListScrollDoesNotChangeCategory() {
        val profiles = (0..19).map { RemoteProfile("tv_$it", "电视 $it", category = DeviceCategory.TV) }
        val vm = showHome(profiles)
        val firstVisibleName = vm.home.filteredRemotes.value.first().name
        compose.onNodeWithText(firstVisibleName).assertIsDisplayed()
        compose.onNodeWithTag("home_results").performTouchInput { swipeUp() }
        compose.onNodeWithText(firstVisibleName).assertDoesNotExist()
        assertNull(vm.home.selectedCategory.value)
        compose.runOnIdle { assertEquals(profiles.size, vm.home.allRemotes.value.size) }
    }

    @Test fun emptyLibrarySwipesKeepTheAddActionAvailable() {
        var adds = 0
        val vm = showHome(emptyList(), onAdd = { adds++ })
        swipeBlank()
        swipeBlank(left = false)
        compose.runOnIdle { assertNull(vm.home.selectedCategory.value) }
        compose.onNodeWithText(app.getString(R.string.screen_no_saved_remotes)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.runOnIdle { assertEquals(1, adds) }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun largeTextLastCardRemainsAboveTheAddButton() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val profiles = (0..19).map { RemoteProfile("tv_$it", "Remote ${it.toString().padStart(2, '0')}", category = DeviceCategory.TV) }
            showHome(profiles, dark = true)
            capture("large_text_list_before")
            compose.onNodeWithTag("home_results").performScrollToIndex(profiles.lastIndex)
            compose.waitForIdle()
            val lastCard = compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, profiles.last().name))
            val addLabel = app.getString(R.string.screen_add_remote)
            val add = compose.onNodeWithContentDescription(addLabel)
            lastCard.assertIsDisplayed()
            add.assertIsDisplayed().assertHasClickAction()
            assertTrue(lastCard.fetchSemanticsNode().boundsInRoot.bottom <= add.fetchSemanticsNode().boundsInRoot.top)
            capture("large_text_list_after")
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeUsesCascadingCategoryMenuWithoutBlankSwipeSwitching() {
        val vm = showHome(dark = true)
        capture("landscape_before")
        swipeBlank()
        assertNull(vm.home.selectedCategory.value)
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        assertEquals(DeviceCategory.TV, vm.home.selectedCategory.value)
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        capture("landscape_after")
    }

    @Test fun rightToLeftLayoutKeepsBlankSwipesNeutral() {
        val vm = showHome(direction = LayoutDirection.Rtl)
        swipeBlank(left = false)
        assertNull(vm.home.selectedCategory.value)
        swipeBlank()
        assertNull(vm.home.selectedCategory.value)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun compactChineseHomeKeepsBrandAndEmptyAnnouncement() = compactHome("zh_light")

    @Test
    @Config(qualifiers = "b+zh+Hant-w320dp-h891dp-mdpi")
    fun compactTraditionalHomeKeepsBrandAndEmptyAnnouncement() = compactHome("hant_dark", dark = true)

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun compactEnglishHomeKeepsBrandAndEmptyAnnouncement() = compactHome("en_amoled", dark = true, black = true)

    @Test
    @Config(qualifiers = "ja-w320dp-h891dp-mdpi")
    fun compactJapaneseHomeKeepsBrandAndEmptyAnnouncement() = compactHome("ja_dynamic", dynamic = true)

    private fun compactHome(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val profile = RemoteProfile("brand_tv", "Study TV", brand = "松下", brandIdx = 48,
                room = "Study", category = DeviceCategory.TV)
            val catalogBrand = runBlocking { org.qinyan.rimoat.data.db.IrDatabaseRepository(app).getBrandsById(setOf(48)) }
            assertEquals("Panasonic", catalogBrand[48]?.nameEn)
            val vm = showHome(listOf(profile), dark = dark, pureBlackBackground = black, dynamic = dynamic)
            compose.waitUntil(5_000) { vm.home.catalogBrands.value[48] != null }
            compose.waitForIdle()
            val expectedBrand = if (app.resources.configuration.locales[0].language == "zh") "松下" else "Panasonic"
            compose.onNodeWithContentDescription(app.getString(R.string.screen_remote_room_brand, "Study", expectedBrand)).assertExists()
            compose.onNodeWithText(profile.name).assertIsDisplayed()
            capture("compact_${name}_before")
            compose.onNodeWithTag("home_filter_menu_button").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_filter_parent_sort").performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_recent)).performClick()
            compose.waitForIdle()
            val expectedSummary = app.getString(
                R.string.home_filter_state_summary_with_room,
                app.getString(R.string.screen_recent),
                app.getString(R.string.screen_all_rooms),
                app.getString(R.string.screen_category_all)
            )
            compose.onNodeWithTag("home_filter_menu_button")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedSummary))
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_expanded_input").performTextInput("no match")
            compose.waitForIdle()
            assertEquals("no match", vm.home.searchQuery.value)
            compose.waitUntil(5_000) { vm.home.searchResults.value.isEmpty() }
            compose.onNode(hasText(app.getString(R.string.screen_search_empty)), useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            capture("compact_${name}_after")
            assertEquals("松下", vm.home.allRemotes.value.single().brand)
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun categorySearchRecomputesWhenDisplayLanguageChanges() {
        val vm = showHome(listOf(RemoteProfile("stable_tv", "Remote", category = DeviceCategory.TV)))
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            vm.home.setCategoryLabels(mapOf(DeviceCategory.TV to "Television"))
            vm.home.setSearchQuery("Television")
        }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.searchResults.value.size == 1
        }
        compose.runOnIdle { vm.home.setCategoryLabels(mapOf(DeviceCategory.TV to "テレビ")) }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.searchResults.value.isEmpty()
        }
        compose.runOnIdle { vm.home.setSearchQuery("テレビ") }
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.searchResults.value.size == 1
        }
        assertEquals("Remote", vm.home.allRemotes.value.single().name)
    }

    @Test fun exportNamesKeepRemoteIdentityAndRemovePathCharacters() {
        assertEquals("Rimoat-Living room TV.json", remoteExportFileName("Living room TV"))
        assertEquals("Rimoat-remote.json", remoteExportFileName(" . "))
        assertEquals("Rimoat-TV__room__.json", remoteExportFileName("TV:/room?*"))
        val fileName = remoteExportFileName("long".repeat(100) + "\n")
        assertTrue(fileName.length <= 92)
        assertFalse(fileName.contains('\n'))
        assertNotEquals(remoteExportFileName("TV"), remoteExportFileName("AC"))
    }

    @Test fun brandSubtitlesUseStableCatalogIdsAndPreserveCustomNames() {
        val brand = org.qinyan.rimoat.data.db.IrBrand(48, "松下", "Panasonic", "songxia", 1)
        val profile = RemoteProfile("brand", "Study TV", brand = "松下", brandIdx = 48)
        listOf("zh-CN", "zh-Hant", "en", "ja").forEach { tag ->
            val configuration = android.content.res.Configuration(app.resources.configuration).apply {
                setLocale(java.util.Locale.forLanguageTag(tag))
            }
            val context = app.createConfigurationContext(configuration)
            val expectedBrand = if (tag.startsWith("zh")) "松下" else "Panasonic"
            assertEquals(expectedBrand, profile.cardBrandLabel(brand, context))
            assertEquals(expectedBrand, profile.copy(name = "松下电视").cardBrandLabel(brand, context))
            assertEquals(expectedBrand, profile.copy(name = "Panasonic TV").cardBrandLabel(brand, context))
            assertEquals("My brand", profile.copy(brand = "My brand").cardBrandLabel(brand, context))
            assertEquals("My brand", profile.copy(name = "My brand TV", brand = "My brand", brandIdx = null).cardBrandLabel(brand, context))
            assertEquals("松下", profile.copy(brandIdx = null).cardBrandLabel(brand, context))
            assertNull(profile.copy(brand = "", brandIdx = null).cardBrandLabel(brand, context))
        }
        assertEquals("Study TV", profile.name)
        assertEquals("松下", profile.brand)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp-mdpi")
    fun brandSubtitlesAlwaysShownInHomeCardsZh() = verifyBrandSubtitlesOnHomeCards("zh", "松下")

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun brandSubtitlesAlwaysShownInHomeCardsEn() = verifyBrandSubtitlesOnHomeCards("en", "Panasonic")

    private fun verifyBrandSubtitlesOnHomeCards(name: String, expectedBrand: String) {
        val withRoom = RemoteProfile("brand_with_room", "松下电视", brand = "松下", brandIdx = 48,
            room = "Study", category = DeviceCategory.TV)
        val withoutRoom = RemoteProfile("brand_without_room", "Panasonic TV", brand = "松下", brandIdx = 48,
            category = DeviceCategory.TV)
        val vm = showHome(listOf(withRoom, withoutRoom))
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.catalogBrands.value[48] != null
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_remote_room_brand, "Study", expectedBrand))
            .assertIsDisplayed()
        compose.onNodeWithContentDescription(expectedBrand).assertIsDisplayed()
        capture("brand_always_${name}")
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

    @Test @Config(qualifiers = "en-w320dp-h740dp-port-mdpi")
    fun editRoomPickerNarrowLargeLight() = exerciseEditRoomPicker("light")

    @Test @Config(qualifiers = "ja-w320dp-h740dp-port-mdpi")
    fun editRoomPickerNarrowLargeDark() = exerciseEditRoomPicker("dark", dark = true)

    @Test @Config(qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi")
    fun editRoomPickerNarrowLargeAmoled() = exerciseEditRoomPicker("amoled", dark = true, black = true)

    @Test @Config(qualifiers = "b+zh+Hant-w320dp-h740dp-port-mdpi")
    fun editRoomPickerNarrowLargeDynamic() = exerciseEditRoomPicker("dynamic", dynamic = true)

    private fun exerciseEditRoomPicker(name: String, dark: Boolean = false, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val vm = showHome(listOf(tv), dark = dark, dynamic = dynamic, pureBlackBackground = black)
            assertEquals(2f, app.resources.configuration.fontScale, 0f)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
            compose.onNodeWithTag("remote_menu_edit").performClick()
            compose.onNodeWithTag("remote_menu_edit_room").performClick()
            compose.onNodeWithTag("room_picker").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(tv.room).assertIsSelected()
            compose.onNodeWithText(app.getString(R.string.room_picker_none)).assertIsNotSelected()
            captureDialog("room_${name}_before")
            compose.onNodeWithText(app.getString(R.string.room_picker_none)).performScrollTo().performClick()
            compose.onNodeWithText(app.getString(R.string.room_picker_none)).assertIsSelected()
            compose.onNodeWithText(tv.room).assertIsNotSelected()
            captureDialog("room_${name}_after")
            compose.onNode(hasText(app.getString(R.string.screen_save)) and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { vm.home.allRemotes.value.single().room == "" }
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h740dp-port-mdpi")
    fun editRoomPickerCreateAutoSelectsBoundsScrollAndSilencesClicks() {
        AppStrings.initialize(app)
        val manyRooms = (1..12).map { "房间 $it" }
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        var savedRoom: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteEditRoomDialog(
                        profile = tv.copy(room = "房间 1"),
                        displayedError = null,
                        onDismiss = {},
                        onSave = { room -> savedRoom = room },
                        rooms = manyRooms
                    )
                }
            }
        }
        compose.waitForIdle()
        val pickerBounds = compose.onNodeWithTag("room_picker").getUnclippedBoundsInRoot()
        val pickerHeight = pickerBounds.bottom - pickerBounds.top
        assertTrue("Expected FlowRow max height <= 144.dp, got $pickerHeight", pickerHeight <= 145.dp)
        compose.onNodeWithText(app.getString(R.string.screen_cancel)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_save)).assertIsDisplayed()
        captureDialog("room_overflow_before")

        compose.onNodeWithText(app.getString(R.string.room_picker_create)).performScrollTo().performClick()
        val addRoomDialog = isDialog() and hasAnyDescendant(hasText(app.getString(R.string.screen_add_room)))
        compose.onNode(hasSetTextAction() and hasAnyAncestor(addRoomDialog)).performTextInput("书房")
        compose.onNode(hasText(app.getString(R.string.screen_save)) and hasAnyAncestor(addRoomDialog)).performClick()
        compose.waitForIdle()

        compose.onNodeWithText("书房").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithText("房间 1").assertIsNotSelected()
        captureDialog("room_created_selected")

        compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
        assertEquals("书房", savedRoom)
        assertEquals(0, clickSounds)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun editSaveIsDisabledWhileTheOperationIsPending() {
        RuntimeEnvironment.setFontScale(2f)
        try {
        var busy by mutableStateOf(false)
        var open by mutableStateOf(false)
        var saves = 0
        compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
            Box(Modifier.fillMaxSize()) {
                androidx.compose.material3.Button(onClick = { open = true }) { Text("Open") }
                if (open) RemoteEditNameDialog(tv, null, {}, { _ -> saves++; busy = true }, busy = busy)
            }
        } }
        compose.onNodeWithText("Open").performClick()
        compose.waitForIdle()
        val save = compose.onNodeWithText(app.getString(R.string.screen_save))
        save.performClick().assertIsNotEnabled()
        save.performClick()
        assertEquals(1, saves)
        compose.runOnIdle { busy = false }
        save.assertIsEnabled()
        compose.runOnIdle { open = false }
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun emptyRotationHasNoAnchorAndNewResultsUseTheirOwnPosition() {
        assertNull(homeAnchorIndex(emptyList(), "old"))
        assertEquals(0, homeAnchorIndex(listOf(tv, fan), "missing"))
        assertEquals(1, homeAnchorIndex(listOf(tv, fan), fan.id))
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun editFailureStaysInDialogWithoutConsumingPageOrBackupErrors() {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val vm = showHome(listOf(tv), dark = true, pureBlackBackground = true)
            val repository = repositories.last()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
            compose.onNodeWithTag("remote_menu_edit").performClick()
            compose.onNodeWithTag("remote_menu_edit_name").performClick()
            compose.waitForIdle()
            val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
            fields[0].performTextReplacement("Changed TV")
            captureDialog("edit_before")
            repository.beforeWriteForTest = { throw IOException("Simulated storage error") }
            try {
                compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
                val message = app.getString(R.string.msg_operation_failed, app.getString(R.string.msg_storage_unavailable))
                compose.waitUntil(5_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodesWithText(message).assertCountEquals(1)
                compose.runOnIdle {
                    vm.home.reportError(UiText.Resource(R.string.shortcut_unavailable))
                    vm.backup.reportTransferError(UiText.Resource(R.string.backup_export_write_failed))
                }
                compose.mainClock.advanceTimeBy(15_000)
                compose.onNodeWithText(message).assertIsDisplayed()
                compose.onNodeWithText(app.getString(R.string.shortcut_unavailable)).assertDoesNotExist()
                captureDialog("edit_error_after")
                assertEquals(tv.name, vm.home.allRemotes.value.single().name)
                assertNotNull(vm.home.errorMessage.value)
                assertNotNull(vm.backup.errorMessage.value)
                assertNull(vm.homeBackup.errorMessage.value)
                fields[0].performTextReplacement("Retry TV")
                compose.onNodeWithText(message).assertDoesNotExist()
            } finally {
                repository.beforeWriteForTest = null
            }
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            compose.waitUntil(5_000) { vm.home.allRemotes.value.single().name == "Retry TV" }
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-mdpi")
    fun roomDuplicateErrorStaysLocalUntilInputChanges() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val repository = RemoteRepository(app, scope).also { repositories += it }
        runBlocking { repository.awaitLoaded(); repository.editRoom(null, "Study") }
        manager = IrTransmitterManager(app, scope)
        val vm = PageViewModelFixture(repository, manager, ThemePreferences(app)).also { store.put("rooms", it) }
        var actualScale = 0f
        try {
            compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = true) {
                actualScale = LocalDensity.current.fontScale
                RoomManagementScreen(vm.rooms, {})
            } }
            compose.onNodeWithContentDescription(app.getString(R.string.screen_new_room)).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("Study")
            captureDialog("room_before")
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            val error = app.getString(R.string.msg_operation_failed, app.getString(R.string.msg_room_duplicate))
            compose.waitUntil(5_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
            compose.mainClock.advanceTimeBy(15_000)
            compose.onAllNodesWithText(error).assertCountEquals(1)
            compose.onNodeWithText(error).performScrollTo().assertIsDisplayed()
            assertEquals(2f, actualScale, 0f)
            assertNull(vm.rooms.errorMessage.value)
            captureDialog("room_error_after")
            compose.onNode(hasSetTextAction()).performTextReplacement("Bedroom")
            compose.onNodeWithText(error).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            compose.waitUntil(5_000) { "Bedroom" in vm.rooms.rooms.value }
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun rtlPhysicalSwipeRevealsTheCorrectActionOnEachSide() {
        var favorites = 0
        var removals = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SwipeRemoteCard(false, { favorites++ }, { removals++; false }, Modifier.height(100.dp)) {
                        Box(Modifier.fillMaxWidth().height(100.dp).background(Color.White).testTag("rtl_card")) { Text("Remote") }
                    }
                }
            }
        }
        val card = compose.onNodeWithTag("rtl_card")
        capture("rtl_before")
        card.performTouchInput { down(center); moveBy(Offset(-130f, 0f), 300) }
        capture("rtl_delete_revealed")
        card.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, removals)
        card.performTouchInput { down(center); moveBy(Offset(130f, 0f), 300) }
        capture("rtl_favorite_revealed")
        card.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(1, favorites)
    }

    @Test fun swipeRightTriggersFavoriteImmediatelyOnRelease() {
        var favorite by mutableStateOf(false)
        var favorites = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SwipeRemoteCard(
                    favorite = favorite,
                    onFavorite = {
                        favorites++
                        favorite = !favorite
                    },
                    onRemove = { false },
                    modifier = Modifier.fillMaxWidth().height(72.dp)
                ) {
                    Box(Modifier.fillMaxWidth().height(72.dp).testTag("swipe_fav_card")) {
                        Text(if (favorite) "已收藏" else "未收藏")
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        val card = compose.onNodeWithTag("swipe_fav_card")
        card.performTouchInput {
            down(center)
            moveBy(Offset(300f, 0f), 200)
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(0, favorites)

        card.performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, favorites)
        assertTrue(favorite)
        compose.onNodeWithText("已收藏").assertIsDisplayed()
        assertTrue(card.fetchSemanticsNode().boundsInRoot.left > 1f)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0f, card.fetchSemanticsNode().boundsInRoot.left, 1f)
    }

    @Test fun horizontalSwipeOnHomeGridCardDoesNotRemoveIt() {
        val vm = showHome()
        compose.onNodeWithText(tv.name).performTouchInput {
            down(center)
            moveBy(Offset(-300f, 0f), 200)
            up()
        }
        compose.waitForIdle()
        assertEquals(2, vm.home.allRemotes.value.size)
        compose.onNodeWithText(tv.name).assertIsDisplayed()
        compose.onNodeWithText(fan.name).assertIsDisplayed()
    }

    @Test fun shortListDoesNotScrollOrCollapseTopBar() {
        showHome()
        val results = compose.onNodeWithTag("home_results")
        val searchBar = compose.onNodeWithTag("home_search_bar")
        val fab = compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote))
        val initialResultsTop = results.fetchSemanticsNode().boundsInRoot.top
        val initialBarTop = searchBar.fetchSemanticsNode().boundsInRoot.top
        val initialFabWidth = fab.fetchSemanticsNode().boundsInRoot.width

        results.performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 300) }
        compose.waitForIdle()

        assertEquals(initialResultsTop, results.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(initialBarTop, searchBar.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(initialFabWidth, fab.fetchSemanticsNode().boundsInRoot.width, 1f)
        capture("short_list_after_swipe")
    }

    @Test fun longListKeepsFabMenuToggleStableOnScrollAndExpandsOnClick() {
        val profiles = (1..12).map { index ->
            RemoteProfile("remote_$index", "客厅设备 $index", category = DeviceCategory.TV, room = "客厅")
        }
        showHome(profiles = profiles)
        val results = compose.onNodeWithTag("home_results")
        val fab = compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote))
        val initialWidth = fab.fetchSemanticsNode().boundsInRoot.width

        results.performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 300) }
        compose.waitForIdle()
        assertEquals(initialWidth, fab.fetchSemanticsNode().boundsInRoot.width, 1f)
        capture("long_list_fab_collapsed")

        fab.performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).assertIsDisplayed()
        capture("long_list_fab_expanded")
    }

    @Test fun belowThresholdFlingReboundsSmoothlyWithoutTriggeringActions() {
        var favorites = 0
        var removals = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SwipeRemoteCard(
                    favorite = false,
                    onFavorite = { favorites++ },
                    onRemove = { removals++; true },
                    modifier = Modifier.fillMaxWidth().height(72.dp)
                ) {
                    Box(Modifier.fillMaxWidth().height(72.dp).testTag("rebound_card")) {
                        Text("回弹测试卡片")
                    }
                }
            }
        }
        compose.waitForIdle()

        val card = compose.onNodeWithTag("rebound_card")
        val initialRight = card.fetchSemanticsNode().boundsInRoot.right
        card.performTouchInput {
            down(center)
            moveBy(Offset(-60f, 0f), delayMillis = 40)
        }
        compose.waitForIdle()
        val displacedRight = card.fetchSemanticsNode().boundsInRoot.right
        assertTrue(
            "Expected card to displace left before release (initialRight=$initialRight, displacedRight=$displacedRight)",
            displacedRight < initialRight - 10f
        )

        compose.mainClock.autoAdvance = false
        card.performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        assertEquals(0, favorites)
        assertEquals(0, removals)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(0, favorites)
        assertEquals(0, removals)
        assertEquals(initialRight, card.fetchSemanticsNode().boundsInRoot.right, 1f)
    }
}
