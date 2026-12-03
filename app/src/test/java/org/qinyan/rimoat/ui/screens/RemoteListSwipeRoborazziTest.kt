package org.qinyan.rimoat.ui.screens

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
        dynamic: Boolean = false,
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
            compose.onNodeWithContentDescription(app.getString(R.string.screen_sort)).performClick()
            compose.onNodeWithText(app.getString(R.string.screen_recent)).performClick()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_sort))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.screen_recent)))
            compose.onNode(hasSetTextAction()).performTextInput("no match")
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.isEmpty() }
            compose.onNode(hasText(app.getString(R.string.screen_search_empty)), useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            capture("compact_${name}_after")
            assertEquals("松下", vm.home.allRemotes.value.single().brand)
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun categorySearchRecomputesWhenDisplayLanguageChanges() {
        val vm = showHome(listOf(RemoteProfile("stable_tv", "Remote", category = DeviceCategory.TV)))
        compose.runOnIdle {
            vm.home.setCategoryLabels(mapOf(DeviceCategory.TV to "Television"))
            vm.home.setSearchQuery("Television")
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.runOnIdle { vm.home.setCategoryLabels(mapOf(DeviceCategory.TV to "テレビ")) }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.isEmpty() }
        compose.runOnIdle { vm.home.setSearchQuery("テレビ") }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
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
            compose.onNodeWithText(app.getString(R.string.screen_edit_details)).performClick()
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
                    RemoteEditDialog(
                        profile = tv.copy(room = "房间 1"),
                        displayedError = null,
                        onDismiss = {},
                        onSave = { _, room -> savedRoom = room },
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
                if (open) RemoteEditDialog(tv, null, {}, { _, _ -> saves++; busy = true }, busy = busy)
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
            compose.onNodeWithContentDescription(app.getString(R.string.screen_manage_name, tv.name)).performClick()
            compose.onNodeWithText(app.getString(R.string.screen_edit_details)).performClick()
            compose.waitForIdle()
            val fields = compose.onAllNodes(hasSetTextAction() and hasAnyAncestor(isDialog()))
            fields[0].performTextReplacement("Changed TV")
            captureDialog("edit_before")
            val roomsFile = java.io.File(app.filesDir, "rooms.json")
            val savedRooms = roomsFile.readText()
            assertTrue(roomsFile.delete())
            assertTrue(roomsFile.mkdir())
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
            } finally { assertTrue(roomsFile.delete()); roomsFile.writeText(savedRooms) }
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
        val repository = RemoteRepository(app, scope)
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

    @Test fun swipeLeftCardOnHomeSlidesOutWithoutBounceOrSliverAndRemovesCleanly() {
        val vm = showHome()
        capture("card_swipe_left_before")

        compose.mainClock.autoAdvance = false
        val tvNode = compose.onNodeWithText(tv.name)
        tvNode.performTouchInput {
            down(center)
            moveBy(Offset(-300f, 0f), 200)
        }
        compose.mainClock.advanceTimeByFrame()
        tvNode.performTouchInput { up() }

        var previousLeft = tvNode.fetchSemanticsNode().boundsInRoot.left
        repeat(15) {
            compose.mainClock.advanceTimeByFrame()
            val matches = compose.onAllNodesWithText(tv.name).fetchSemanticsNodes()
            if (matches.isNotEmpty()) {
                val currentLeft = matches.first().boundsInRoot.left
                assertTrue("Expected monotonic leftward exit, prev=$previousLeft, cur=$currentLeft", currentLeft <= previousLeft + 0.5f)
                previousLeft = currentLeft
            }
        }

        compose.mainClock.autoAdvance = true
        compose.waitUntil(5_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.map { it.id } == listOf(fan.id)
        }
        compose.waitForIdle()
        compose.onNodeWithText(tv.name).assertDoesNotExist()
        compose.onNodeWithText(fan.name).assertIsDisplayed()
        capture("card_swipe_left_after")
    }

    @Test fun shortListDoesNotScrollOrCollapseTopBar() {
        showHome()
        val results = compose.onNodeWithTag("home_results")
        val title = compose.onNodeWithText(app.getString(R.string.app_name))
        val fab = compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote))
        val initialResultsTop = results.fetchSemanticsNode().boundsInRoot.top
        val initialTitleTop = title.fetchSemanticsNode().boundsInRoot.top
        val initialFabWidth = fab.fetchSemanticsNode().boundsInRoot.width

        results.performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 300) }
        compose.waitForIdle()

        assertEquals(initialResultsTop, results.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(initialTitleTop, title.fetchSemanticsNode().boundsInRoot.top, 0.5f)
        assertEquals(initialFabWidth, fab.fetchSemanticsNode().boundsInRoot.width, 1f)
        capture("short_list_after_swipe")
    }

    @Test fun longListCollapsesFabOnScrollUpAndExpandsOnScrollDownWithoutJitter() {
        val profiles = (1..12).map { index ->
            RemoteProfile("remote_$index", "客厅设备 $index", category = DeviceCategory.TV, room = "客厅")
        }
        showHome(profiles = profiles)
        val results = compose.onNodeWithTag("home_results")
        val fab = compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote))
        val expandedWidth = fab.fetchSemanticsNode().boundsInRoot.width

        // Swipe up (scroll down the list) -> FAB collapses and stays collapsed after scrolling stops
        results.performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 300) }
        compose.waitForIdle()
        val collapsedWidth = fab.fetchSemanticsNode().boundsInRoot.width
        assertTrue("Expected FAB to collapse on upward swipe (expanded=$expandedWidth, collapsed=$collapsedWidth)",
            collapsedWidth < expandedWidth - 20f)
        capture("long_list_fab_collapsed")

        // Swipe down (scroll back toward top) -> FAB expands and stays expanded
        results.performTouchInput { swipeDown(startY = height * 0.2f, endY = height * 0.8f, durationMillis = 300) }
        compose.waitForIdle()
        val reExpandedWidth = fab.fetchSemanticsNode().boundsInRoot.width
        assertEquals(expandedWidth, reExpandedWidth, 1f)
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
