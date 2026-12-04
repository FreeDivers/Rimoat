package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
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

        // 1. Expand, type query, then close via the expanded back button.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("卧室")
        compose.waitUntil(5_000) { vm.home.searchQuery.value == "卧室" }

        compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
        compose.waitUntil(5_000) { vm.home.searchQuery.value.isEmpty() }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()

        // 2. Expand again, type query, then close via clicking a search result.
        compose.onNodeWithTag("home_search_collapsed_input").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_search_expanded_input").performTextInput("客厅")
        compose.waitUntil(5_000) { vm.home.searchResults.value.map { it.id } == listOf(tv.id) }
        compose.onNode(hasText(tv.name) and hasAnyAncestor(hasTestTag("home_search_results"))).performClick()
        compose.waitUntil(5_000) { vm.home.searchQuery.value.isEmpty() }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_search_expanded_input").assertCountEquals(0)
        compose.onNodeWithTag("home_search_collapsed_input").assertIsNotFocused()
    }
}
