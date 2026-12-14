package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeOneHandedLayoutRoborazziTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val screenshotDifferences = ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val repositories = mutableListOf<RemoteRepository>()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun cleanup() {
        RuntimeEnvironment.setFontScale(1f)
        managers.forEach { it.release() }
        managers.clear()
        runBlocking { job.cancelAndJoin() }
        repositories.forEach { it.close() }
        repositories.clear()
        deleteDatabaseFiles()
    }

    private fun deleteDatabaseFiles() {
        val dbFile = app.getDatabasePath("rimoat.db")
        dbFile.delete()
        File("${dbFile.path}-wal").delete()
        File("${dbFile.path}-shm").delete()
    }

    private fun sampleRemotes(): List<RemoteProfile> = listOf(
        RemoteProfile("ac_living", "客厅空调", brand = "格力", room = "客厅", category = DeviceCategory.AC, isFavorite = true),
        RemoteProfile("tv_living", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV),
        RemoteProfile("ac_bed", "主卧空调", brand = "美的", room = "卧室", category = DeviceCategory.AC),
        RemoteProfile("fan_bed", "卧室风扇", brand = "米家", room = "卧室", category = DeviceCategory.FAN),
        RemoteProfile("proj_study", "书房投影仪", brand = "极米", room = "书房", category = DeviceCategory.PROJECTOR),
        RemoteProfile("audio_living", "客厅音响", brand = "雅马哈", room = "客厅", category = DeviceCategory.AUDIO)
    )

    private fun fixture(profiles: List<RemoteProfile>): PageViewModelFixture {
        AppStrings.initialize(app)
        repositories.forEach { it.close() }
        repositories.clear()
        deleteDatabaseFiles()
        app.filesDir.resolve("rooms.json").delete()
        app.filesDir.resolve("remotes").deleteRecursively()
        val repository = RemoteRepository(app, scope).also { repositories += it }
        runBlocking {
            repository.awaitLoaded()
            profiles.forEachIndexed { index, profile ->
                repository.saveRemote(profile)
                repository.setUpdatedAtForTest(profile.id, index.toLong())
            }
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        return PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/home_one_handed_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun portraitTwoColumnGridAlignsFloatingToolbarWithFabAndLinksSubtitle() {
        val profiles = sampleRemotes()
        val vm = fixture(profiles)
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = vm.home,
                        onRemoteClick = {},
                        onAddRemoteClick = {},
                        onLearnRemoteClick = {},
                        backupViewModel = vm.homeBackup
                    )
                }
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == profiles.size
        }
        compose.waitForIdle()

        // Verify v2.0.1 top bar title, count subtitle, transmitter and settings icons.
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_remote_count, profiles.size)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()

        // Verify 2-column grid layout on portrait 411dp following the ViewModel's active sort order.
        val ordered = vm.home.filteredRemotes.value
        val firstCard = compose.onNodeWithTag("home_remote_card_${ordered[0].id}").fetchSemanticsNode().boundsInRoot
        val secondCard = compose.onNodeWithTag("home_remote_card_${ordered[1].id}").fetchSemanticsNode().boundsInRoot
        val thirdCard = compose.onNodeWithTag("home_remote_card_${ordered[2].id}").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected first two cards in the same row side-by-side (first=$firstCard, second=$secondCard)",
            abs(firstCard.top - secondCard.top) <= 1f && secondCard.left > firstCard.right
        )
        assertTrue(
            "Expected uniform resting height for 1-line large cards",
            abs(firstCard.height - secondCard.height) <= 1f && firstCard.height >= 150f
        )
        assertTrue("Expected third card on a subsequent row", thirdCard.top > firstCard.bottom)

        // Verify bottom Floating Toolbar and FAB Menu share exact vertical center alignment.
        val toolbarBounds = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        val fabBounds = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected Floating Toolbar left of FAB (toolbar=$toolbarBounds, fab=$fabBounds)",
            toolbarBounds.right < fabBounds.left
        )
        assertTrue(
            "Expected vertical center alignment between 64dp toolbar and 56dp FAB (toolbarCenterY=${toolbarBounds.center.y}, fabCenterY=${fabBounds.center.y})",
            abs(toolbarBounds.center.y - fabBounds.center.y) <= 2f
        )
        capture("portrait_light_grid")

        // Swiping a grid card horizontally must NOT favorite or delete it.
        compose.onNodeWithTag("home_remote_card_tv_living").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("home_remote_card_tv_living").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(profiles.size, vm.home.allRemotes.value.size)
        assertFalse(vm.home.allRemotes.value.first { it.id == "tv_living" }.isFavorite)

        // Long-pressing a grid card opens the management menu and can toggle favorite.
        compose.onNodeWithTag("home_remote_card_tv_living").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_favorite)).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.allRemotes.value.first { it.id == "tv_living" }.isFavorite
        }

        // Toolbar does not show a separate room button; Room filter lives inside the cascading filter menu.
        compose.onAllNodesWithTag("home_room_filter_button").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_menu_button").assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_room").assertIsDisplayed().performClick()
        compose.waitForIdle()
        capture("portrait_light_room_menu")
        compose.onNodeWithText("客厅").performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == 3
        }
        compose.onNodeWithTag("home_filter_menu_button").assertIsOn()
        val roomSubtitle = app.getString(
            R.string.home_subtitle_filtered,
            "客厅",
            app.getString(R.string.screen_remote_count, 3)
        )
        assertFalse(roomSubtitle.contains('\u00B7'))
        compose.onNodeWithText(roomSubtitle).assertIsDisplayed()

        // Open Cascading Filter Menu -> Appliance type -> AC.
        compose.onNodeWithTag("home_filter_menu_button").assertIsOn().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        capture("portrait_light_cascading_menu")
        compose.onNodeWithText(app.getString(R.string.screen_category_ac)).performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.map { it.id } == listOf("ac_living")
        }
        compose.onNodeWithTag("home_filter_menu_button").assertIsOn()
        val filteredSubtitle = app.getString(
            R.string.home_subtitle_filtered,
            app.getString(R.string.home_subtitle_filtered, "客厅", app.getString(R.string.screen_category_ac)),
            app.getString(R.string.screen_remote_count, 1)
        )
        compose.onNodeWithText(filteredSubtitle).assertIsDisplayed()
        capture("portrait_light_filtered")

        // Reset via cascading menu second segmented group resets room, category, and sort.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_reset_item").assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            vm.home.selectedRoom.value == null &&
                vm.home.selectedCategory.value == null &&
                !vm.home.recentFirst.value
        }
        compose.onNodeWithTag("home_filter_menu_button").assertIsOff()
        assertEquals(0, clickSounds)
    }

    @Test
    fun portraitDarkAmoledScrollDownHidesFloatingToolbarWhileFabStaysAnchored() {
        val profiles = (1..16).map { i ->
            RemoteProfile(
                id = "r_$i",
                name = "设备 ${i.toString().padStart(2, '0')}",
                brand = if (i % 2 == 0) "格力" else "索尼",
                room = if (i % 2 == 0) "客厅" else "卧室",
                category = if (i % 2 == 0) DeviceCategory.AC else DeviceCategory.TV,
                isFavorite = i <= 2
            )
        }
        val vm = fixture(profiles)

        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == profiles.size }
        compose.waitForIdle()
        capture("portrait_amoled_top")

        val initialToolbarBounds = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        val initialFabBounds = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        val initialTopBarHeight = compose.onNodeWithTag("home_top_bar").fetchSemanticsNode().boundsInRoot.height

        // Scroll downward -> top bar collapses, floating toolbar tucks horizontally rightward into the compact 56dp FAB.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_results").performTouchInput {
                swipeUp(startY = height * 0.75f, endY = height * 0.15f, durationMillis = 48)
            }
            // Capture a mid-collapse frame to verify horizontal tuck into the FAB without downward exit.
            var capturedMidCollapse = false
            repeat(30) { step ->
                if (step > 0) {
                    compose.mainClock.advanceTimeByFrame()
                }
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                val midToolbar = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
                if (!capturedMidCollapse &&
                    midToolbar.width < initialToolbarBounds.width * 0.82f &&
                    midToolbar.width > initialToolbarBounds.width * 0.25f
                ) {
                    assertTrue(
                        "Expected mid-collapse toolbar to retract rightward toward FAB (beforeLeft=${initialToolbarBounds.left}, midLeft=${midToolbar.left})",
                        midToolbar.left > initialToolbarBounds.left + 30f
                    )
                    assertTrue(
                        "Expected mid-collapse toolbar to stay vertically centered with FAB (midCenterY=${midToolbar.center.y}, fabCenterY=${initialFabBounds.center.y})",
                        abs(midToolbar.center.y - initialFabBounds.center.y) <= 2f
                    )
                    capture("portrait_amoled_collapsing_mid")
                    capturedMidCollapse = true
                }
            }
            assertTrue("Expected to observe intermediate horizontal collapse frame", capturedMidCollapse)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()

        val scrolledToolbarNode = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode()
        val scrolledFabBounds = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        val scrolledTopBarHeight = compose.onNodeWithTag("home_top_bar").fetchSemanticsNode().boundsInRoot.height

        assertTrue(
            "Expected portrait top bar to collapse on scroll down (before=$initialTopBarHeight, after=$scrolledTopBarHeight)",
            scrolledTopBarHeight < initialTopBarHeight - 10f
        )
        assertEquals(
            "Expected bottom Floating Toolbar to collapse to zero width inside FAB (size=${scrolledToolbarNode.size})",
            0,
            scrolledToolbarNode.size.width
        )
        assertTrue(
            "Expected collapsed Floating Toolbar to tuck horizontally inside FAB (pos=${scrolledToolbarNode.positionInRoot}, fab=$scrolledFabBounds)",
            scrolledToolbarNode.positionInRoot.x >= scrolledFabBounds.left &&
                scrolledToolbarNode.positionInRoot.x <= scrolledFabBounds.right
        )
        val collapsedToolbarCenterY = scrolledToolbarNode.positionInRoot.y + scrolledToolbarNode.size.height / 2f
        assertTrue(
            "Expected collapsed Floating Toolbar not to exit downward (toolbarCenterY=$collapsedToolbarCenterY, fabCenterY=${scrolledFabBounds.center.y})",
            abs(collapsedToolbarCenterY - scrolledFabBounds.center.y) <= 2f
        )
        assertEquals("FAB Menu must stay vertically anchored on scroll", initialFabBounds.top, scrolledFabBounds.top, 1f)
        assertEquals("FAB width must stay compact (56dp) when toolbar collapses", initialFabBounds.width, scrolledFabBounds.width, 1f)
        assertEquals("FAB height must stay compact (56dp) when toolbar collapses", initialFabBounds.height, scrolledFabBounds.height, 1f)
        capture("portrait_amoled_scrolled_hidden")

        // Opening and closing FAB menu while scrolled down keeps the toolbar collapsed.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed()
        assertEquals(0, compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().size.width)
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        assertEquals(
            "Expected scroll-collapsed floating toolbar to stay collapsed after closing FAB menu",
            0,
            compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().size.width
        )

        // Scroll upward -> floating toolbar expands cleanly back out to the left from the FAB.
        compose.onNodeWithTag("home_results").performTouchInput {
            swipeDown(startY = height * 0.25f, endY = height * 0.85f, durationMillis = 300)
        }
        compose.waitForIdle()
        val restoredToolbarBounds = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        assertEquals("Expected Floating Toolbar left edge to return on scroll up", initialToolbarBounds.left, restoredToolbarBounds.left, 2f)
        assertEquals("Expected Floating Toolbar width to return on scroll up", initialToolbarBounds.width, restoredToolbarBounds.width, 2f)
        assertEquals("Expected Floating Toolbar top to remain aligned on scroll up", initialToolbarBounds.top, restoredToolbarBounds.top, 2f)
    }

    @Test
    fun noRoomsHidesRoomButtonAndExpandsSearchCapsule() {
        val profiles = listOf(
            RemoteProfile("tv_1", "电视", brand = "索尼", room = "", category = DeviceCategory.TV),
            RemoteProfile("ac_1", "空调", brand = "格力", room = "", category = DeviceCategory.AC)
        )
        val vm = fixture(profiles)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_room_filter_button").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_menu_button").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_sort").assertIsDisplayed()
        compose.onAllNodesWithTag("home_filter_parent_room").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_parent_category").assertIsDisplayed()
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        capture("portrait_light_no_rooms")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h740dp-port-mdpi")
    fun narrow320LargeFontDropsToSingleColumnAndKeepsSearchAccessible() {
        RuntimeEnvironment.setFontScale(2f)
        val profiles = listOf(
            RemoteProfile("tv_1", "Living Room Television", brand = "Sony", room = "Living Room", category = DeviceCategory.TV),
            RemoteProfile("ac_1", "Bedroom Air Conditioner", brand = "Gree", room = "Bedroom", category = DeviceCategory.AC)
        )
        val vm = fixture(profiles)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.waitForIdle()
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        val first = compose.onNodeWithTag("home_remote_card_ac_1").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithTag("home_remote_card_tv_1").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected single-column stack on 320dp + 200% fontScale (first=$first, second=$second)",
            second.top >= first.bottom
        )
        val searchBounds = compose.onNodeWithTag("home_search_collapsed_input").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Search trigger must remain >= 48dp touch target", searchBounds.width >= 48f && searchBounds.height >= 48f)
        capture("narrow_320_en_200")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeUsesFullWidthAdaptiveGridAndClustersToolbarWithFabAtBottomRight() {
        val profiles = sampleRemotes() + listOf(
            RemoteProfile("tv_bed", "卧室电视", brand = "小米", room = "卧室", category = DeviceCategory.TV),
            RemoteProfile("fan_living", "客厅风扇", brand = "戴森", room = "客厅", category = DeviceCategory.FAN)
        )
        val vm = fixture(profiles)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == profiles.size }
        compose.waitForIdle()

        // No legacy left sidebar.
        compose.onAllNodesWithTag("two_pane_primary").assertCountEquals(0)
        val rootWidth = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        val toolbarBounds = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        val fabBounds = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected landscape floating toolbar clustered in bottom-right corner (toolbarLeft=${toolbarBounds.left}, rootWidth=$rootWidth)",
            toolbarBounds.left > rootWidth * 0.45f
        )
        assertTrue(
            "Expected landscape floating toolbar right beside FAB (gap=${fabBounds.left - toolbarBounds.right})",
            fabBounds.left - toolbarBounds.right in 8f..20f
        )
        assertTrue(
            "Expected vertical center alignment in landscape (toolbarY=${toolbarBounds.center.y}, fabY=${fabBounds.center.y})",
            abs(toolbarBounds.center.y - fabBounds.center.y) <= 2f
        )
        // Compact top bar displays subtitle in landscape too.
        compose.onNodeWithText(app.getString(R.string.screen_remote_count, profiles.size)).assertIsDisplayed()
        capture("landscape_light_grid")
    }
}
