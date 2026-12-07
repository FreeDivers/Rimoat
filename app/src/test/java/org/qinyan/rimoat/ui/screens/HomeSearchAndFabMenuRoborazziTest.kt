package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets as CoreInsets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.launch
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ActivityScenario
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
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.R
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeSearchAndFabMenuRoborazziTest {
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

    private fun fixture(profiles: List<RemoteProfile>): PageViewModelFixture {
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
        runBlocking { repository.awaitLoaded() }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        return PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                "src/test/screenshots/home_refactor_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun portraitSearchIgnoresHomeFiltersAndFabMenuSupportsScrimAndBack() {
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", brand = "格力", room = "卧室", category = DeviceCategory.AC)
        val vm = fixture(listOf(tv, ac))
        var openedId: String? = null
        var matchClicks = 0
        var learnClicks = 0
        var settingsClicks = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = { openedId = it },
                    onAddRemoteClick = { matchClicks++ },
                    onLearnRemoteClick = { learnClicks++ },
                    onSettingsClick = { settingsClicks++ },
                    backupViewModel = vm.homeBackup
                )
            }
        }

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.onNodeWithTag("home_floating_toolbar").assertIsDisplayed()
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        capture("portrait_light_home")

        // Filter home list to TV only via cascading menu; AC disappears from home list.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(ac.name).assertDoesNotExist()

        // Expand full-screen search from bottom capsule: searches allRemotes regardless of home category filter.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.searchResults.value.map { it.id } == listOf(ac.id)
        }
        val resultCard = compose.onNode(hasText(ac.name) and hasAnyAncestor(hasTestTag("home_search_results")))
        resultCard.assertIsDisplayed()
        capture("portrait_light_search_expanded")

        // Swipe left past the card edge must NOT delete it (no SwipeRemoteCard attached).
        resultCard.performTouchInput { swipeLeft(startX = width * 0.8f, endX = -100f, durationMillis = 250) }
        compose.waitForIdle()
        assertEquals(2, vm.home.allRemotes.value.size)
        assertEquals(null, openedId)

        // Clicking search result navigates directly to RemoteControl.
        resultCard.performClick()
        compose.waitForIdle()
        assertEquals(ac.id, openedId)

        // Expand FAB Menu -> floating toolbar collapses horizontally into FAB -> verify two peer items -> dismiss via scrim.
        val toolbarBoundsBeforeFab = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        val collapsedToolbar = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode()
        val fabBoundsWhenExpanded = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        assertEquals(
            "Expected floating toolbar to collapse to zero width when FAB menu expands (size=${collapsedToolbar.size})",
            0,
            collapsedToolbar.size.width
        )
        assertTrue(
            "Expected collapsed floating toolbar to tuck inside FAB (pos=${collapsedToolbar.positionInRoot}, fab=$fabBoundsWhenExpanded)",
            collapsedToolbar.positionInRoot.x >= fabBoundsWhenExpanded.left &&
                collapsedToolbar.positionInRoot.x <= fabBoundsWhenExpanded.right
        )
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed()
        capture("portrait_light_fab_menu_expanded")

        compose.onNodeWithTag("home_fab_menu_scrim").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)
        val restoredToolbarAfterScrim = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        assertEquals(
            "Expected floating toolbar width to restore after dismissing FAB menu via scrim",
            toolbarBoundsBeforeFab.width,
            restoredToolbarAfterScrim.width,
            2f
        )

        // Expand FAB Menu again -> toolbar collapses -> dismiss via system BackHandler -> toolbar restores.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_menu_scrim").assertIsDisplayed()
        assertEquals(0, compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().size.width)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)
        val restoredToolbarAfterBack = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        assertEquals(
            "Expected floating toolbar width to restore after dismissing FAB menu via Back",
            toolbarBoundsBeforeFab.width,
            restoredToolbarAfterBack.width,
            2f
        )

        // Expand and trigger Match & Learn callbacks.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").performClick()
        assertEquals(1, matchClicks)

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_learn_remote").performClick()
        assertEquals(1, learnClicks)

        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
        assertEquals(1, settingsClicks)
    }

    @Test
    fun emptyPortraitLightShowsTopBarAndDualButtonsWithoutFabMenu() {
        val vm = fixture(emptyList())
        var matchClicks = 0
        var learnClicks = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = { matchClicks++ },
                    onLearnRemoteClick = { learnClicks++ },
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_floating_toolbar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_bar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_fab_toggle").assertCountEquals(0)

        val matchNode = compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed()
        val learnNode = compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed()
        val matchBounds = matchNode.fetchSemanticsNode().boundsInRoot
        val learnBounds = learnNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected side-by-side buttons on 411dp width", matchBounds.right <= learnBounds.left)
        capture("empty_portrait_light")

        matchNode.performClick()
        learnNode.performClick()
        assertEquals(1, matchClicks)
        assertEquals(1, learnClicks)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h568dp-port-mdpi")
    fun emptyNarrowLargeTextDarkStacksDualButtonsVertically() {
        RuntimeEnvironment.setFontScale(2f)
        val vm = fixture(emptyList())
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_floating_toolbar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_fab_toggle").assertCountEquals(0)
        val matchBounds = compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val learnBounds = compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Expected stacked buttons on 320dp + 200% fontScale", matchBounds.bottom <= learnBounds.top)
        assertTrue(matchBounds.height >= 48f)
        assertTrue(learnBounds.height >= 48f)
        capture("empty_narrow_320_dark_200")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeDarkUsesUnifiedFabMenuAndReservesBottomGridPadding() {
        val profiles = (1..12).map { i ->
            RemoteProfile("land_$i", "客厅设备 ${i.toString().padStart(2, '0')}", room = "客厅", category = DeviceCategory.TV)
        }
        val vm = fixture(profiles)
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 12 }
        compose.onNodeWithTag("home_floating_toolbar").assertIsDisplayed()
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onAllNodesWithTag("two_pane_primary").assertCountEquals(0)
        compose.onNodeWithTag("home_fab_toggle").assertIsDisplayed()
        capture("landscape_dark_home")

        compose.onNodeWithTag("home_results").performScrollToIndex(profiles.lastIndex)
        compose.waitForIdle()
        val lastCardBounds = compose.onNodeWithText(profiles.last().name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val fabBounds = compose.onNodeWithTag("home_fab_toggle").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Last landscape grid card must clear FAB Menu: cardBottom=${lastCardBounds.bottom}, fabTop=${fabBounds.top}",
            lastCardBounds.bottom <= fabBounds.top
        )

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        val landscapeCollapsedToolbar = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode()
        assertEquals(
            "Expected landscape floating toolbar to collapse to zero width when FAB menu expands",
            0,
            landscapeCollapsedToolbar.size.width
        )
        assertTrue(
            "Expected collapsed landscape toolbar to tuck inside FAB (pos=${landscapeCollapsedToolbar.positionInRoot}, fab=$fabBounds)",
            landscapeCollapsedToolbar.positionInRoot.x >= fabBounds.left &&
                landscapeCollapsedToolbar.positionInRoot.x <= fabBounds.right
        )
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed()
        capture("landscape_dark_fab_menu_expanded")
    }

    @Test
    fun closingSearchClearsQueryAndUnfocusesCollapsedInput() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", room = "卧室", category = DeviceCategory.AC)
        val vm = fixture(listOf(tv, ac))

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

        // 1. Expand, type query + select chips, then close via the expanded back button.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.onNodeWithTag("home_search_chip_rooms").performClick()
        compose.waitUntil(5_000) {
            vm.home.searchQuery.value == "卧室" && vm.home.selectedSearchFilters.value.size == 2
        }
        compose.onNodeWithTag("home_search_chip_remotes").assertIsSelected()
        compose.onNodeWithTag("home_search_chip_rooms").assertIsSelected()

        compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
        compose.waitUntil(5_000) {
            vm.home.searchQuery.value.isEmpty() && vm.home.selectedSearchFilters.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()

        // Re-opening search must show empty query and unselected chips.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_placeholder", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("home_search_chip_remotes").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_rooms").assertIsNotSelected()
        compose.onNodeWithTag("home_search_chip_brands").assertIsNotSelected()

        // 2. Type query + select chip, then close via the expanded search dialog's system back.
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("客厅")
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.waitUntil(5_000) {
            vm.home.searchQuery.value == "客厅" && vm.home.selectedSearchFilters.value.size == 1
        }
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitUntil(5_000) {
            vm.home.searchQuery.value.isEmpty() && vm.home.selectedSearchFilters.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()

        // 3. Expand again, type query + select chip, then close via clicking a search result.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("客厅")
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.waitUntil(5_000) {
            vm.home.searchResults.value.map { it.id } == listOf(tv.id) &&
                vm.home.selectedSearchFilters.value.size == 1
        }
        compose.onNode(hasText(tv.name) and hasAnyAncestor(hasTestTag("home_search_results"))).performClick()
        compose.waitUntil(5_000) {
            vm.home.searchQuery.value.isEmpty() && vm.home.selectedSearchFilters.value.isEmpty()
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
    }

    @Test
    fun expandingAndCollapsingSearchMovesPlaceholderSmoothlyWithoutJumping() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", room = "卧室", category = DeviceCategory.AC)
        val vm = fixture(listOf(tv, ac))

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
        val collapsedBounds = compose.onNodeWithTag(
            "home_search_collapsed_placeholder",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot

        // Step frame-by-frame during expansion from the bottom floating capsule up to full-screen search.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            val expandCentersY = mutableListOf<Float>()
            var capturedExpandMid = false
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val nodes = compose.onAllNodesWithTag(
                    "home_search_expanded_placeholder",
                    useUnmergedTree = true
                ).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    val b = nodes.first().boundsInRoot
                    expandCentersY += b.center.y
                    if (!capturedExpandMid && collapsedBounds.center.y - b.center.y > 120f) {
                        capturedExpandMid = true
                        screenshotDifferences.collectScreenshotDifference {
                            compose.onRoot().captureRoboImage(
                                "src/test/screenshots/home_refactor_search_expanding_mid.webp",
                                roborazziOptions = options
                            )
                        }
                    }
                }
            }

            assertTrue("Expected multiple frames during search expansion, got ${expandCentersY.size}", expandCentersY.size >= 5)
            val expandedFinalY = expandCentersY.last()
            val totalTravel = collapsedBounds.center.y - expandedFinalY
            assertTrue(
                "Expected placeholder to lift upward from bottom toolbar: collapsedY=${collapsedBounds.center.y}, expandedY=$expandedFinalY",
                totalTravel > 400f
            )
            assertTrue(
                "First expanded frame jumped too far from bottom pill: collapsedY=${collapsedBounds.center.y}, firstY=${expandCentersY.first()}, totalTravel=$totalTravel",
                collapsedBounds.center.y - expandCentersY.first() < totalTravel * 0.45f
            )
            for (i in 1 until expandCentersY.size) {
                assertTrue(
                    "Expand Y trajectory reversed at frame $i: prev=${expandCentersY[i - 1]}, curr=${expandCentersY[i]}",
                    expandCentersY[i] <= expandCentersY[i - 1] + 1f
                )
            }

            // Now collapse via back button and verify smooth glide back down into bottom pill.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            val collapseCentersY = mutableListOf<Float>()
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val nodes = compose.onAllNodesWithTag(
                    "home_search_expanded_placeholder",
                    useUnmergedTree = true
                ).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    collapseCentersY += nodes.first().boundsInRoot.center.y
                }
            }

            assertTrue("Expected multiple frames during search collapse, got ${collapseCentersY.size}", collapseCentersY.size >= 5)
            assertTrue(
                "Final collapse frame jumped before handoff: collapsedY=${collapsedBounds.center.y}, lastY=${collapseCentersY.last()}, totalTravel=$totalTravel",
                abs(collapsedBounds.center.y - collapseCentersY.last()) < totalTravel * 0.2f
            )
            for (i in 1 until collapseCentersY.size) {
                assertTrue(
                    "Collapse Y trajectory reversed at frame $i: prev=${collapseCentersY[i - 1]}, curr=${collapseCentersY[i]}",
                    collapseCentersY[i] >= collapseCentersY[i - 1] - 1f
                )
            }

            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
            val finalCollapsedBounds = compose.onNodeWithTag(
                "home_search_collapsed_placeholder",
                useUnmergedTree = true
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Collapsed placeholder drifted after round-trip: before=$collapsedBounds, after=$finalCollapsedBounds",
                abs(finalCollapsedBounds.center.x - collapsedBounds.center.x) <= 1f &&
                    abs(finalCollapsedBounds.center.y - collapsedBounds.center.y) <= 1f
            )

            // Expand again, type a query, then collapse and verify the collapsed bar shows placeholder immediately.
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
            compose.waitUntil(5_000) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.home.searchQuery.value == "卧室"
            }

            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            var capturedCollapseQueryMid = false
            var sawDismissed = false
            repeat(40) { frame ->
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val expandedOpen = compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes().isNotEmpty()
                if (expandedOpen && !capturedCollapseQueryMid && frame >= 3) {
                    capturedCollapseQueryMid = true
                    screenshotDifferences.collectScreenshotDifference {
                        compose.onRoot().captureRoboImage(
                            "src/test/screenshots/home_refactor_search_collapsing_with_query_mid.webp",
                            roborazziOptions = options
                        )
                    }
                }
                if (!expandedOpen && !sawDismissed) {
                    sawDismissed = true
                    val handoffBounds = compose.onNodeWithTag(
                        "home_search_collapsed_placeholder",
                        useUnmergedTree = true
                    ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue(
                        "Collapsed placeholder drifted after query collapse: before=$collapsedBounds, after=$handoffBounds",
                        abs(handoffBounds.center.x - collapsedBounds.center.x) <= 1f &&
                            abs(handoffBounds.center.y - collapsedBounds.center.y) <= 1f
                    )
                }
            }
            assertTrue("Expected expanded search dialog to dismiss during collapse", sawDismissed)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun collapsingSearchViaBackHidesImeWithoutClearingDialogFocusMidAnimation() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val vm = fixture(listOf(tv))
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() {}
            override fun hide() { hideCount++ }
        }

        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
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

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        val hidesBeforeBack = hideCount
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertTrue("Expected keyboard hide to be requested on back click", hideCount > hidesBeforeBack)

            var sawExpandedFrame = false
            var sawDismissed = false
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val expandedNodes = compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes()
                if (expandedNodes.isNotEmpty()) {
                    sawExpandedFrame = true
                    compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()
                } else {
                    sawDismissed = true
                }
            }
            assertTrue("Expected expanded search input to animate out across frames", sawExpandedFrame)
            assertTrue("Expected expanded search dialog to dismiss after collapse", sawDismissed)
            compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
            screenshotDifferences.collectScreenshotDifference {
                compose.onRoot().captureRoboImage(
                    "src/test/screenshots/home_search_collapsed_after_back.webp",
                    roborazziOptions = options
                )
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun gestureBackDismissalKeepsToolbarSearchBarVisible() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", room = "卧室", category = DeviceCategory.AC)
        val vm = fixture(listOf(tv, ac))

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
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed()

        // Simulate system / gesture back dismissing the search dialog via BasicEdgeToEdgeDialog's
        // internal coroutineScope (which cancels as soon as progress <= 0.02f).
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread {
                (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            }
            var sawDismissed = false
            repeat(50) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                if (compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes().isEmpty()) {
                    sawDismissed = true
                }
            }
            assertTrue("Expected expanded search dialog to dismiss via gesture/system back", sawDismissed)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithTag("home_search_collapsed_placeholder", useUnmergedTree = true).assertIsDisplayed()
        capture("after_gesture_back")

        // Re-opening after gesture back must still work smoothly.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed()
    }

    @Test
    fun backCollapseWithVisibleImeHoldsDialogUntilImeFinishesHiding() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val vm = fixture(listOf(tv))
        var hideCount = 0
        val keyboard = object : SoftwareKeyboardController {
            override fun show() {}
            override fun hide() { hideCount++ }
        }

        compose.setContent {
            CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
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

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val imeShownInsets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, 320))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        val imeHiddenInsets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.NONE)
            .setVisible(WindowInsetsCompat.Type.ime(), false)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, imeShownInsets)
        }
        compose.waitForIdle()

        val hidesBeforeBack = hideCount
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertTrue("Expected IME hide to be requested immediately on back click", hideCount > hidesBeforeBack)

            // Advance ~224ms (past the ~183ms visual collapse, still before the 350ms safety timeout):
            // the dialog must remain mounted and focused while IME is still visible so InputConnection
            // is not torn down mid-hide.
            repeat(14) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

            // Once IME finishes sliding down (bottom == 0), the dialog must dismiss promptly.
            compose.runOnUiThread {
                ViewCompat.dispatchApplyWindowInsets(decorView, imeHiddenInsets)
            }
            repeat(10) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
            compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
            compose.onNodeWithTag("home_search_collapsed_placeholder", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun searchBarProgressUpdatesDoNotRecomposeFloatingToolbar() {
        var toolbarRecompositions = 0
        var driveProgress: (suspend (Float) -> Unit)? = null

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                val searchBarState = rememberContainedSearchBarState(initialValue = SearchBarValue.Collapsed)
                val scope = rememberCoroutineScope()
                driveProgress = { fraction ->
                    scope.launch { searchBarState.snapTo(fraction) }
                }
                Box {
                    SideEffect { toolbarRecompositions++ }
                    HomeBottomFloatingToolbar(
                        searchBarState = searchBarState,
                        searchPlaceholder = app.getString(R.string.screen_search_short),
                        searchCapsuleColor = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainer,
                        onSearchClick = {},
                        rooms = emptyList(),
                        selectedRoom = null,
                        selectedCategory = null,
                        recentFirst = false,
                        onSelectRoom = {},
                        onSelectCategory = {},
                        onSetRecentFirst = {},
                        onResetFilters = {},
                        maxAvailableWidth = 320.dp,
                        wide = false,
                        dismissMenusSignal = false,
                        onMenuOpenChange = {}
                    )
                }
            }
        }

        compose.waitForIdle()
        val baseline = toolbarRecompositions
        for (step in listOf(0.15f, 0.35f, 0.55f, 0.75f, 0.95f, 0.65f, 0.35f, 0.015f, 0f)) {
            compose.runOnIdle {
                runBlocking { driveProgress?.invoke(step) }
            }
            compose.waitForIdle()
        }
        assertEquals(
            "Expected searchBarState.progress updates not to recompose floating toolbar",
            baseline,
            toolbarRecompositions
        )
    }
}
