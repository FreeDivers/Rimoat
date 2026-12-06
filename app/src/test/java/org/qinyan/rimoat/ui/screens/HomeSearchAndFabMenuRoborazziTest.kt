package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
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
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        capture("portrait_light_home")

        // Filter home list to TV only; AC disappears from home list.
        compose.onNodeWithText(app.getString(R.string.screen_category_tv)).performClick()
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.map { it.id } == listOf(tv.id) }
        compose.onNodeWithText(ac.name).assertDoesNotExist()

        // Expand full-screen search: searches allRemotes regardless of home category filter.
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("卧室")
        compose.waitUntil(5_000) { vm.home.searchResults.value.map { it.id } == listOf(ac.id) }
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

        // Expand FAB Menu -> verify two peer items -> dismiss via scrim.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed()
        capture("portrait_light_fab_menu_expanded")

        compose.onNodeWithTag("home_fab_menu_scrim").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)

        // Expand FAB Menu again -> dismiss via system BackHandler.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_menu_scrim").assertIsDisplayed()
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)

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
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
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
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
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
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithTag("two_pane_primary").assertIsDisplayed()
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

        // Step frame-by-frame during expansion to ensure the placeholder glides from center to start.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            val expandCentersX = mutableListOf<Float>()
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
                    expandCentersX += b.center.x
                    expandCentersY += b.center.y
                    if (!capturedExpandMid && collapsedBounds.center.x - b.center.x > 25f) {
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

            assertTrue("Expected multiple frames during search expansion, got ${expandCentersX.size}", expandCentersX.size >= 5)
            val expandedFinalX = expandCentersX.last()
            val totalTravel = collapsedBounds.center.x - expandedFinalX
            assertTrue(
                "Expected placeholder to move left on expand: collapsed=${collapsedBounds.center.x}, expanded=$expandedFinalX",
                totalTravel > 40f
            )
            // First expanded frame must start near the collapsed center instead of jumping straight to the left.
            assertTrue(
                "First expanded frame jumped too far from collapsed center: collapsed=${collapsedBounds.center.x}, first=${expandCentersX.first()}, totalTravel=$totalTravel",
                collapsedBounds.center.x - expandCentersX.first() < totalTravel * 0.45f
            )
            // Vertical alignment stays steady across expansion.
            expandCentersY.forEach { y ->
                assertTrue(
                    "Placeholder Y jumped during expand: collapsed=${collapsedBounds.center.y}, frameY=$y",
                    abs(y - collapsedBounds.center.y) <= 2f
                )
            }
            // Monotonic leftward travel without reversing or snapping back.
            for (i in 1 until expandCentersX.size) {
                assertTrue(
                    "Expand trajectory reversed at frame $i: prev=${expandCentersX[i - 1]}, curr=${expandCentersX[i]}",
                    expandCentersX[i] <= expandCentersX[i - 1] + 1f
                )
            }

            // Now collapse via back button and verify smooth glide back to center.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            val collapseCentersX = mutableListOf<Float>()
            val collapseCentersY = mutableListOf<Float>()
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val nodes = compose.onAllNodesWithTag(
                    "home_search_expanded_placeholder",
                    useUnmergedTree = true
                ).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    val b = nodes.first().boundsInRoot
                    collapseCentersX += b.center.x
                    collapseCentersY += b.center.y
                }
            }

            assertTrue("Expected multiple frames during search collapse, got ${collapseCentersX.size}", collapseCentersX.size >= 5)
            // Final expanded frame before dialog dismissal must settle right near the collapsed center.
            assertTrue(
                "Final collapse frame jumped before handoff: collapsed=${collapsedBounds.center.x}, last=${collapseCentersX.last()}, totalTravel=$totalTravel",
                abs(collapsedBounds.center.x - collapseCentersX.last()) < totalTravel * 0.2f
            )
            collapseCentersY.forEach { y ->
                assertTrue(
                    "Placeholder Y jumped during collapse: collapsed=${collapsedBounds.center.y}, frameY=$y",
                    abs(y - collapsedBounds.center.y) <= 2f
                )
            }
            for (i in 1 until collapseCentersX.size) {
                assertTrue(
                    "Collapse trajectory reversed at frame $i: prev=${collapseCentersX[i - 1]}, curr=${collapseCentersX[i]}",
                    collapseCentersX[i] >= collapseCentersX[i - 1] - 1f
                )
            }

            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
            val finalCollapsedBounds = compose.onNodeWithTag(
                "home_search_collapsed_placeholder",
                useUnmergedTree = true
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Collapsed placeholder drifted after round-trip: before=${collapsedBounds.center.x}, after=${finalCollapsedBounds.center.x}",
                abs(finalCollapsedBounds.center.x - collapsedBounds.center.x) <= 1f
            )

            // Expand again, type a query, then collapse and verify the collapsed bar shows placeholder immediately.
            compose.mainClock.autoAdvance = true
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
            compose.waitUntil(5_000) { vm.home.searchQuery.value == "卧室" }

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
                    // The very first frame after dialog dismissal must already show the centered placeholder, not "卧室".
                    val handoffBounds = compose.onNodeWithTag(
                        "home_search_collapsed_placeholder",
                        useUnmergedTree = true
                    ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    assertTrue(
                        "Collapsed placeholder drifted after query collapse: before=${collapsedBounds.center.x}, after=${handoffBounds.center.x}",
                        abs(handoffBounds.center.x - collapsedBounds.center.x) <= 1f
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
}
