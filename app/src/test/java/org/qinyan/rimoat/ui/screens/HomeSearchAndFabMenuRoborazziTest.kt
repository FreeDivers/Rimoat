package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets as CoreInsets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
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
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.home_action_learn_remote)).assertCountEquals(0)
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
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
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
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
        val restoredToolbarAfterBack = compose.onNodeWithTag("home_floating_toolbar").fetchSemanticsNode().boundsInRoot
        assertEquals(
            "Expected floating toolbar width to restore after dismissing FAB menu via Back",
            toolbarBoundsBeforeFab.width,
            restoredToolbarAfterBack.width,
            2f
        )

        // Expand and trigger Match callback; Learn stays disabled with hint when no IR receiver hardware is present.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_match_remote").assertIsEnabled().performClick()
        assertEquals(1, matchClicks)

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithTag("home_fab_learn_hardware_hint", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("home_fab_learn_remote").performClick()
        compose.waitForIdle()
        assertEquals(0, learnClicks)
        compose.onNodeWithTag("home_fab_learn_remote").assertIsDisplayed()
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.home_action_learn_remote)).assertCountEquals(0)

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
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.isRepositoryLoaded.value &&
                vm.home.homeHardwareState.value.transmit !is HomeTransmitCapability.Checking
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_floating_toolbar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_search_bar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_fab_toggle").assertCountEquals(0)
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)

        val matchNode = compose.onNodeWithTag("home_empty_match_button").assertIsDisplayed().assertIsEnabled()
        val learnNode = compose.onNodeWithTag("home_empty_learn_button").assertIsDisplayed().assertIsNotEnabled()
        compose.onAllNodesWithTag("home_empty_learn_hardware_hint").assertCountEquals(0)
        val restoreNode = compose.onNodeWithTag("home_empty_restore_backup_button").assertIsDisplayed()
        val matchBounds = matchNode.fetchSemanticsNode().boundsInRoot
        val learnBounds = learnNode.fetchSemanticsNode().boundsInRoot
        val restoreBounds = restoreNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected primary match button to the left of muted learn button on standard width", matchBounds.right <= learnBounds.left)
        assertEquals("Expected dual actions aligned on the same row", matchBounds.top, learnBounds.top, 2f)
        assertTrue("Expected secondary restore backup action below dual actions", restoreBounds.top >= learnBounds.bottom)
        capture("empty_portrait_light")

        matchNode.performClick()
        assertEquals(1, matchClicks)
        assertEquals(0, learnClicks)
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
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.isRepositoryLoaded.value &&
                vm.home.homeHardwareState.value.transmit !is HomeTransmitCapability.Checking
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_floating_toolbar").assertCountEquals(0)
        compose.onAllNodesWithTag("home_fab_toggle").assertCountEquals(0)
        compose.onAllNodesWithTag("home_hardware_card").assertCountEquals(0)
        val matchNode = compose.onNodeWithTag("home_empty_match_button").performScrollTo().assertIsDisplayed()
        val learnNode = compose.onNodeWithTag("home_empty_learn_button").performScrollTo().assertIsDisplayed()
        val restoreNode = compose.onNodeWithTag("home_empty_restore_backup_button").performScrollTo().assertIsDisplayed()
        val matchBounds = matchNode.fetchSemanticsNode().boundsInRoot
        val learnBounds = learnNode.fetchSemanticsNode().boundsInRoot
        val restoreBounds = restoreNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected stacked buttons on 320dp + 200% fontScale", matchBounds.bottom <= learnBounds.top)
        assertTrue("Expected restore backup below stacked buttons", learnBounds.bottom <= restoreBounds.top)
        assertTrue(matchBounds.height >= 48f)
        assertTrue(learnBounds.height >= 48f)
        assertTrue(restoreBounds.height >= 48f)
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
        compose.onNodeWithTag("home_fab_match_remote").assertIsNotDisplayed()
        compose.onNodeWithTag("home_fab_learn_remote").assertIsNotDisplayed()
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
        val rootHeight = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val collapsedBounds = compose.onNodeWithTag(
            "home_search_collapsed_placeholder",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot

        // Step frame-by-frame during expansion from the bottom floating capsule up to full-screen search.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("home_search_collapsed_input").performClick()
            val expandWidths = mutableListOf<Float>()
            val expandCentersY = mutableListOf<Float>()
            var capturedExpandMid = false
            val collapsedBarBounds = compose.onNodeWithTag("home_search_bar").fetchSemanticsNode().boundsInRoot
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val inputNodes = compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes()
                val placeholderNodes = compose.onAllNodesWithTag(
                    "home_search_expanded_placeholder",
                    useUnmergedTree = true
                ).fetchSemanticsNodes()
                if (inputNodes.isNotEmpty() && placeholderNodes.isNotEmpty()) {
                    val inputBounds = inputNodes.first().boundsInRoot
                    val placeholderBounds = placeholderNodes.first().boundsInRoot
                    expandWidths += inputBounds.width
                    expandCentersY += placeholderBounds.center.y
                    if (!capturedExpandMid && inputBounds.width > collapsedBarBounds.width + 24f) {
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

            assertTrue("Expected multiple frames during search expansion, got ${expandWidths.size}", expandWidths.size >= 5)
            val expandedFinalY = expandCentersY.last()
            assertTrue(
                "Expected bottom-anchored search bar to stay in bottom one-handed zone: expandedY=$expandedFinalY, rootHeight=$rootHeight",
                expandedFinalY > rootHeight * 0.75f
            )
            assertTrue(
                "Expected bottom search bar to stay near collapsed bottom position: collapsedY=${collapsedBounds.center.y}, expandedY=$expandedFinalY",
                abs(collapsedBounds.center.y - expandedFinalY) < 80f
            )
            assertTrue(
                "Expected search bar to widen into full-width bottom pill: collapsedW=${collapsedBarBounds.width}, expandedW=${expandWidths.last()}",
                expandWidths.last() > collapsedBarBounds.width + 40f
            )
            for (i in 1 until expandWidths.size) {
                assertTrue(
                    "Expand width trajectory reversed at frame $i: prev=${expandWidths[i - 1]}, curr=${expandWidths[i]}",
                    expandWidths[i] >= expandWidths[i - 1] - 1f
                )
            }

            val chipsBounds = compose.onNodeWithTag("home_search_filter_chips").fetchSemanticsNode().boundsInRoot
            val finalInputBounds = compose.onNodeWithTag("home_search_expanded_input").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Expected filter chips directly above bottom search bar: chipsBottom=${chipsBounds.bottom}, inputTop=${finalInputBounds.top}",
                chipsBounds.bottom <= finalInputBounds.top + 4f &&
                    finalInputBounds.top - chipsBounds.bottom < 32f
            )

            // Now collapse via back button and verify smooth shrink back into bottom pill.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            val collapseWidths = mutableListOf<Float>()
            repeat(40) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val nodes = compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    collapseWidths += nodes.first().boundsInRoot.width
                }
            }

            assertTrue("Expected multiple frames during search collapse, got ${collapseWidths.size}", collapseWidths.size >= 5)
            assertTrue(
                "Final collapse frame width jumped before handoff: collapsedW=${collapsedBarBounds.width}, lastW=${collapseWidths.last()}",
                abs(collapsedBarBounds.width - collapseWidths.last()) < (expandWidths.last() - collapsedBarBounds.width) * 0.25f
            )
            for (i in 1 until collapseWidths.size) {
                assertTrue(
                    "Collapse width trajectory reversed at frame $i: prev=${collapseWidths[i - 1]}, curr=${collapseWidths[i]}",
                    collapseWidths[i] <= collapseWidths[i - 1] + 1f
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

    @Test
    fun bottomSearchBarAndFilterChipsDockDirectlyAboveIme() {
        val profiles = listOf(
            RemoteProfile("ac_midea", "美的 空调", brand = "美的", room = "", category = DeviceCategory.AC, isFavorite = true),
            RemoteProfile("dvd_1", "Acesonic DVD", brand = "Acesonic", room = "", category = DeviceCategory.CUSTOM),
            RemoteProfile("audio_1", "Acoustic Research 音响", brand = "Acoustic Research", room = "", category = DeviceCategory.AUDIO),
            RemoteProfile("stb_1", "ADB 网络盒子", brand = "ADB", room = "", category = DeviceCategory.CUSTOM),
            RemoteProfile("tv_tcl", "TCL 电视", brand = "TCL", room = "", category = DeviceCategory.TV),
            RemoteProfile("cam_1", "奥林巴斯 相机", brand = "奥林巴斯", room = "", category = DeviceCategory.CUSTOM),
            RemoteProfile("fan_1", "米家 风扇", brand = "米家", room = "卧室", category = DeviceCategory.FAN)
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
        val rootHeight = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.waitForIdle()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val imeHeightPx = 300
        val statusBarHeightPx = 28
        val insetsWithIme = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), CoreInsets.of(0, statusBarHeightPx, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, imeHeightPx))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, insetsWithIme)
        }
        compose.waitForIdle()

        val imeTopY = rootHeight - imeHeightPx
        val inputBounds = compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val chipsBounds = compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val resultsBounds = compose.onNodeWithTag("home_search_results").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Search input must sit directly above IME (inputBottom=${inputBounds.bottom}, imeTop=$imeTopY)",
            inputBounds.bottom <= imeTopY && imeTopY - inputBounds.bottom <= 20f
        )
        assertTrue(
            "Filter chips must sit directly above search input (chipsBottom=${chipsBounds.bottom}, inputTop=${inputBounds.top})",
            chipsBounds.bottom <= inputBounds.top + 4f && inputBounds.top - chipsBounds.bottom <= 24f
        )
        assertTrue(
            "Search results must sit above filter chips (resultsBottom=${resultsBounds.bottom}, chipsTop=${chipsBounds.top})",
            resultsBounds.bottom <= chipsBounds.top + 4f
        )
        capture("portrait_light_search_above_ime")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h568dp-port-mdpi")
    fun bottomSearchAdaptsToNarrowScreenAnd200FontScaleWithIme() {
        RuntimeEnvironment.setFontScale(2f)
        val profiles = listOf(
            RemoteProfile("tv_1", "Living Room TV", brand = "Sony", room = "Living Room", category = DeviceCategory.TV),
            RemoteProfile("ac_1", "Bedroom Air Conditioner", brand = "Gree", room = "Bedroom", category = DeviceCategory.AC)
        )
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

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 2 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("TV")
        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.searchResults.value.map { it.id } == listOf("tv_1")
        }

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val imeHeightPx = 180
        val insetsWithIme = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, imeHeightPx))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, insetsWithIme)
        }
        compose.waitForIdle()

        val inputBounds = compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val chipsBounds = compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Expanded search input must grow cleanly for 200% fontScale (height=${inputBounds.height})", inputBounds.height >= 60f)
        assertTrue("Chips must remain above search bar on 320dp + 200% fontScale", chipsBounds.bottom <= inputBounds.top + 4f)
        capture("narrow_320_dark_200_search_ime")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun landscapeWithImeUsesInlineChipsDockAndKeepsResultsReadable() {
        val profiles = listOf(
            RemoteProfile("ac_1", "美的 空调", brand = "美的", room = "客厅", category = DeviceCategory.AC, isFavorite = true),
            RemoteProfile("tv_1", "TCL 电视", brand = "TCL", room = "客厅", category = DeviceCategory.TV),
            RemoteProfile("fan_1", "米家 风扇", brand = "米家", room = "卧室", category = DeviceCategory.FAN)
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
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_chip_remotes").performClick()
        compose.waitForIdle()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), CoreInsets.of(0, 24, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), CoreInsets.of(0, 0, 48, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, 210))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, insets)
        }
        compose.waitForIdle()

        val inputBounds = compose.onNodeWithTag("home_search_expanded_input").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val chipsBounds = compose.onNodeWithTag("home_search_filter_chips").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val resultsBounds = compose.onNodeWithTag("home_search_results").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected inline chips to sit to the right of landscape search bar (inputRight=${inputBounds.right}, chipsLeft=${chipsBounds.left})",
            chipsBounds.left >= inputBounds.right - 2f
        )
        assertTrue(
            "Expected inline chips vertically aligned with search bar (inputY=${inputBounds.center.y}, chipsY=${chipsBounds.center.y})",
            abs(chipsBounds.center.y - inputBounds.center.y) <= 8f
        )
        assertTrue(
            "Expected inline chips to respect side nav bar inset (chipsRight=${chipsBounds.right}, maxRight=${rootBounds.width - 48f})",
            chipsBounds.right <= rootBounds.width - 48f + 1f
        )
        assertTrue(
            "Expected readable results height above compact inline dock (resultsHeight=${resultsBounds.height})",
            resultsBounds.height >= 90f
        )
        capture("landscape_light_search_ime_inline")
    }

    @Test
    fun ultraTallImeRespectsStatusBarAndScrollingResultsDismissesKeyboard() {
        val profiles = (1..10).map { i ->
            RemoteProfile("r_$i", "设备 ${i.toString().padStart(2, '0')}", brand = "格力", room = "客厅", category = DeviceCategory.AC)
        }
        val vm = fixture(profiles)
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

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == profiles.size }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val statusBarPx = 36
        // Extreme oversized IME inset: search bar must stay below statusBarPx without intruding.
        val oversizedIme = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), CoreInsets.of(0, statusBarPx, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, 820))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, oversizedIme)
        }
        compose.waitForIdle()
        val clampedInput = compose.onNodeWithTag("home_search_expanded_input").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Search input must never intrude into status bar under oversized IME (top=${clampedInput.top}, statusBar=$statusBarPx)",
            clampedInput.top >= statusBarPx - 1f
        )

        // Restore normal IME height and scroll results -> keyboard must auto-dismiss and clear focus.
        val normalIme = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), CoreInsets.of(0, statusBarPx, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, 300))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, normalIme)
        }
        compose.waitForIdle()
        val hidesBeforeScroll = hideCount
        compose.onNodeWithTag("home_search_results").performTouchInput {
            swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertTrue("Scrolling results must dismiss soft keyboard", hideCount > hidesBeforeScroll)
        compose.onNodeWithTag("home_search_expanded_input").assertIsNotFocused()
    }

    @Test
    fun floatingImeDocksSearchAboveNavBarAndHoldsDialogUntilFloatingImeHides() {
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
        val rootHeight = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val navBarPx = 24
        // Floating IME reports zero bottom inset while ime visibility is true.
        val floatingImeShown = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), CoreInsets.of(0, 0, 0, navBarPx))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.NONE)
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        val floatingImeHidden = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), CoreInsets.of(0, 0, 0, navBarPx))
            .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.NONE)
            .setVisible(WindowInsetsCompat.Type.ime(), false)
            .build()
        compose.runOnUiThread {
            ViewCompat.dispatchApplyWindowInsets(decorView, floatingImeShown)
        }
        compose.waitForIdle()

        val inputBounds = compose.onNodeWithTag("home_search_expanded_input").fetchSemanticsNode().boundsInRoot
        val expectedMaxBottom = rootHeight - navBarPx
        assertTrue(
            "Floating IME should leave search bar anchored cleanly above navBar (bottom=${inputBounds.bottom}, navTop=$expectedMaxBottom)",
            inputBounds.bottom <= expectedMaxBottom && expectedMaxBottom - inputBounds.bottom <= 20f
        )

        val hidesBeforeBack = hideCount
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            assertTrue("Expected floating IME hide request on back click", hideCount > hidesBeforeBack)

            repeat(14) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

            compose.runOnUiThread {
                ViewCompat.dispatchApplyWindowInsets(decorView, floatingImeHidden)
            }
            repeat(10) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
            compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun searchDialogConfiguresEdgeToEdgeSystemBarsAndAppearanceInLightAndDarkModes() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val vm = fixture(listOf(tv))
        var darkTheme by mutableStateOf(false)

        compose.setContent {
            IrRemoteTheme(darkTheme = darkTheme, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = {},
                    backupViewModel = vm.homeBackup
                )
            }
        }

        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        fun assertDialogWindowBars(expectedLightAppearance: Boolean) {
            val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
            val window = dialog.window!!
            val attrs = window.attributes
            assertTrue(
                "Expected FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS on search dialog window",
                (attrs.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0
            )
            assertEquals(
                "Expected FLAG_DIM_BEHIND cleared on search dialog window",
                0,
                attrs.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND
            )
            assertEquals(0f, window.decorView.elevation, 0.01f)
            @Suppress("DEPRECATION")
            assertEquals(Color.TRANSPARENT, window.statusBarColor)
            @Suppress("DEPRECATION")
            assertEquals(Color.TRANSPARENT, window.navigationBarColor)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                assertFalse(window.isStatusBarContrastEnforced)
                assertFalse(window.isNavigationBarContrastEnforced)
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals(expectedLightAppearance, controller.isAppearanceLightStatusBars)
            assertEquals(expectedLightAppearance, controller.isAppearanceLightNavigationBars)
        }

        assertDialogWindowBars(expectedLightAppearance = true)

        compose.runOnUiThread { darkTheme = true }
        compose.waitForIdle()
        assertDialogWindowBars(expectedLightAppearance = false)

        compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()
        assertDialogWindowBars(expectedLightAppearance = false)
    }

    @Test
    fun collapsingSearchWithAnimatingImeKeepsFilterChipsStationaryAndEndsOnCollapsedSlot() {
        val tv = RemoteProfile("tv_1", "客厅电视", room = "客厅", category = DeviceCategory.TV)
        val vm = fixture(listOf(tv))
        val keyboard = object : SoftwareKeyboardController {
            override fun show() {}
            override fun hide() {}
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
        val collapsedPlaceholderBounds = compose.onNodeWithTag(
            "home_search_collapsed_placeholder",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot

        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").assertIsFocused()

        val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
        val decorView = dialog.window!!.decorView
        val navBarPx = 24
        fun dispatchIme(imePx: Int, visible: Boolean) {
            compose.runOnUiThread {
                ViewCompat.dispatchApplyWindowInsets(
                    decorView,
                    WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.navigationBars(), CoreInsets.of(0, 0, 0, navBarPx))
                        .setInsets(WindowInsetsCompat.Type.ime(), CoreInsets.of(0, 0, 0, imePx))
                        .setVisible(WindowInsetsCompat.Type.ime(), visible)
                        .build()
                )
            }
        }

        // First verify empty-query collapse with closing IME keeps filter chips stationary.
        dispatchIme(imePx = 320, visible = true)
        compose.waitForIdle()
        val initialChipsTop = compose.onNodeWithTag(
            "home_search_filter_chips",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot.top

        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            val imeSteps = listOf(320 to true, 220 to true, 120 to true, navBarPx to true, 0 to false)
            imeSteps.forEach { (imePx, visible) ->
                dispatchIme(imePx = imePx, visible = visible)
                repeat(2) {
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                    compose.onAllNodesWithTag("home_search_filter_chips", useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .firstOrNull()
                        ?.let { chipsNode ->
                            assertEquals(
                                "Filter chips must not chase closing IME (imePx=$imePx)",
                                initialChipsTop,
                                chipsNode.boundsInRoot.top,
                                1.5f
                            )
                        }
                }
            }
            repeat(60) {
                if (compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes().isEmpty()) {
                    return@repeat
                }
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
            }
            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        } finally {
            compose.mainClock.autoAdvance = true
        }

        // Next verify empty-query collapse without IME tracks smoothly onto collapsed placeholder.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        dispatchIme(imePx = 0, visible = false)
        compose.waitForIdle()

        val startExpandedBounds = compose.onNodeWithTag(
            "home_search_expanded_placeholder",
            useUnmergedTree = true
        ).fetchSemanticsNode().boundsInRoot
        val leftTrajectory = mutableListOf<Float>()
        val heightTrajectory = mutableListOf<Float>()

        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            repeat(60) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val placeholderNode = compose.onAllNodesWithTag(
                    "home_search_expanded_placeholder",
                    useUnmergedTree = true
                ).fetchSemanticsNodes().firstOrNull() ?: return@repeat
                leftTrajectory += placeholderNode.boundsInRoot.left
                heightTrajectory += placeholderNode.boundsInRoot.height
                if (compose.onAllNodesWithTag("home_search_expanded_input").fetchSemanticsNodes().isEmpty()) {
                    return@repeat
                }
            }
            compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        } finally {
            compose.mainClock.autoAdvance = true
        }

        assertTrue("Expected multiple mid-collapse frames for placeholder trajectory", leftTrajectory.size >= 5)
        val movesRightTowardCollapsed = collapsedPlaceholderBounds.left >= startExpandedBounds.left
        for (i in 1 until leftTrajectory.size) {
            if (movesRightTowardCollapsed) {
                assertTrue(
                    "Placeholder left reversed during collapse: prev=${leftTrajectory[i - 1]}, curr=${leftTrajectory[i]}, start=${startExpandedBounds.left}, target=${collapsedPlaceholderBounds.left}",
                    leftTrajectory[i] >= leftTrajectory[i - 1] - 0.5f
                )
            } else {
                assertTrue(
                    "Placeholder left reversed during collapse: prev=${leftTrajectory[i - 1]}, curr=${leftTrajectory[i]}, start=${startExpandedBounds.left}, target=${collapsedPlaceholderBounds.left}",
                    leftTrajectory[i] <= leftTrajectory[i - 1] + 0.5f
                )
            }
        }
        assertTrue(
            "Placeholder left did not converge near collapsed slot: last=${leftTrajectory.last()}, collapsed=${collapsedPlaceholderBounds.left}",
            abs(leftTrajectory.last() - collapsedPlaceholderBounds.left) <= 4f
        )
        assertTrue(
            "Expanded placeholder text was vertically crushed during collapse: min=${heightTrajectory.min()}, start=${startExpandedBounds.height}",
            heightTrajectory.min() >= startExpandedBounds.height - 1f
        )

        // Finally verify non-empty query collapse completes cleanly with uncrushed input field.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("客厅")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
    }

    @Test
    fun disabledFabLearnItemShowsReasonSnackbarOnRepeatedTapAndCustomAction() {
        val tv = RemoteProfile("tv_1", "客厅电视", brand = "索尼", room = "客厅", category = DeviceCategory.TV)
        val ac = RemoteProfile("ac_1", "卧室空调", brand = "格力", room = "卧室", category = DeviceCategory.AC)
        val vm = fixture(listOf(tv, ac))
        var learnClicks = 0

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteListScreen(
                    viewModel = vm.home,
                    onRemoteClick = {},
                    onAddRemoteClick = {},
                    onLearnRemoteClick = { learnClicks++ },
                    backupViewModel = vm.homeBackup
                )
            }
        }

        compose.waitUntil(5_000) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            vm.home.filteredRemotes.value.size == 2 &&
                vm.home.homeHardwareState.value.receive == HomeReceiveCapability.DemoNoHardware
        }
        compose.waitForIdle()

        val reasonActionLabel = app.getString(R.string.control_show_reason)
        val hasReasonAction = SemanticsMatcher("has unavailable reason action") { node ->
            node.config.getOrElseNullable(SemanticsActions.CustomActions) { null }
                ?.any { it.label == reasonActionLabel } == true
        }
        val noReceiverMsg = app.getString(R.string.home_learn_unavailable_no_receiver)

        // Expand FAB menu -> 1st & 2nd taps keep menu open without snackbar; 3rd tap closes menu & shows snackbar.
        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        val fabLearn = compose.onNodeWithTag("home_fab_learn_remote")
        fabLearn.assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction)

        fabLearn.performClick()
        compose.waitForIdle()
        fabLearn.assertIsDisplayed()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)

        fabLearn.performClick()
        compose.waitForIdle()
        fabLearn.assertIsDisplayed()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)

        fabLearn.performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(0, learnClicks)
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)
        compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
        capture("fab_learn_disabled_hint")

        // Dismiss snackbar, re-open FAB menu, and invoke TalkBack custom action to inspect reason in one action.
        compose.onNodeWithContentDescription(app.getString(R.string.control_dismiss_message)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(noReceiverMsg).assertCountEquals(0)

        compose.onNodeWithTag("home_fab_toggle").performClick()
        compose.waitForIdle()
        val fabLearnNode = fabLearn.assertIsDisplayed().assertIsNotEnabled().assert(hasReasonAction).fetchSemanticsNode()
        val reasonAction = fabLearnNode.config[SemanticsActions.CustomActions].first { it.label == reasonActionLabel }
        compose.runOnIdle { assertTrue(reasonAction.action()) }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(noReceiverMsg).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        assertEquals(0, learnClicks)
        compose.onAllNodesWithTag("home_fab_menu_scrim").assertCountEquals(0)
        compose.onNodeWithText(noReceiverMsg).assertIsDisplayed()
    }
}
