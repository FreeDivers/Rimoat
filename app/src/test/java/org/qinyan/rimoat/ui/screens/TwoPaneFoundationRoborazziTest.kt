package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w480dp-h320dp-land-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class TwoPaneFoundationRoborazziTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val screenshotChecks = org.junit.rules.ErrorCollector()
    private val app get() = RuntimeEnvironment.getApplication()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)
    private val managers = mutableListOf<IrTransmitterManager>()
    private val options = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat()))

    @After fun cleanup() {
        managers.forEach { it.release() }
        runBlocking { job.cancelAndJoin() }
    }

    private fun model(profiles: List<RemoteProfile> = emptyList()): PageViewModelFixture {
        AppStrings.initialize(app)
        val remotes = app.filesDir.resolve("remotes").apply { mkdirs() }
        profiles.forEachIndexed { index, profile ->
            remotes.resolve("${profile.id}.json").writeText(
                Json.encodeToString(RemoteProfile.serializer(), profile.copy(updatedAt = index.toLong()))
            )
        }
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
        }
        val manager = IrTransmitterManager(app, scope).also { managers += it }
        return PageViewModelFixture(repository, manager, ThemePreferences(app), BackupFileStore(app))
    }

    private fun scrollPane(tag: String) = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag(tag)))
    private fun capture(name: String) = screenshotChecks.checkSucceeds {
        compose.onRoot().captureRoboImage("src/test/screenshots/landscape_foundation_$name.webp", roborazziOptions = options)
    }

    @Test fun narrowHomeKeepsAddAndSearchBesideResults() {
        val tv = RemoteProfile(id = "living_tv", name = "客厅电视", category = DeviceCategory.TV)
        val fan = RemoteProfile(id = "bedroom_fan", name = "卧室风扇", category = DeviceCategory.FAN)
        val vm = model(listOf(tv, fan))
        var addClicks = 0
        var opens = 0
        var opened: String? = null
        compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
            RemoteListScreen(vm.home, { opened = it; opens++ }, { addClicks++ }, backupViewModel = vm.homeBackup)
        } }
        val left = compose.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
        val right = compose.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
        assertTrue(left.right < right.left)
        assertTrue(right.width > 240)
        capture("home_480_before")
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextInput("客厅")
        compose.waitUntil(5_000) { vm.home.searchResults.value.size == 1 }
        compose.onNode(hasText(tv.name) and hasAnyAncestor(hasTestTag("home_search_results")))
            .assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(tv.id, opened)
        assertEquals(1, opens)
        assertTrue(left.width >= 200f)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).assertIsDisplayed().performClick()
        assertEquals(1, addClicks)
        compose.onNodeWithText(app.getString(R.string.screen_all_rooms)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_sort)).performScrollTo().assertIsDisplayed()
        capture("home_480_after")
    }

    @Test fun emptyHomeKeepsDualActionsAndRealEmptyState() {
        val vm = model()
        var matchClicks = 0
        var learnClicks = 0
        compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
            RemoteListScreen(
                viewModel = vm.home,
                onRemoteClick = {},
                onAddRemoteClick = { matchClicks++ },
                onLearnRemoteClick = { learnClicks++ },
                backupViewModel = vm.homeBackup
            )
        } }
        compose.onNodeWithTag("home_search_bar").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_no_saved_remotes)).assertIsDisplayed()
        compose.onAllNodesWithTag("home_fab_toggle").assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
        compose.onNodeWithText(app.getString(R.string.home_action_learn_remote)).performClick()
        assertEquals(1, matchClicks)
        assertEquals(1, learnClicks)
        capture("home_empty_480")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun homeRestoresStableAnchorAcrossLayoutRecreation() {
        val vm = model((0..24).map { RemoteProfile("remote_$it", "遥控器 $it", category = DeviceCategory.TV) })
        var portrait = true
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = if (portrait) 411 else 891
                screenHeightDp = if (portrait) 891 else 411
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalInspectionMode provides true) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    Box(Modifier.width(configuration.screenWidthDp.dp)) { RemoteListScreen(vm.home, {}, {}, backupViewModel = vm.homeBackup) }
                }
            }
        }
        compose.onNodeWithTag("home_results").performScrollToIndex(8)
        compose.waitForIdle()
        val anchor = vm.home.filteredRemotes.value[8].name
        compose.onNodeWithText(anchor).assertIsDisplayed()
        portrait = false
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("two_pane_secondary").assertExists()
        compose.onNodeWithText(anchor).assertIsDisplayed()
        capture("home_restored_anchor")
    }

    @Test fun narrowSettingsScrollEachTaskIndependently() {
        val vm = model()
        var aboutClicks = 0
        compose.setContent { IrRemoteTheme(darkTheme = false, dynamicColor = false) {
            SettingsScreen(vm.settings, {}, onAboutClick = { aboutClicks++ }, backupViewModel = vm.backup)
        } }
        val rotation = app.getString(R.string.settings_group_rotation)
        val backupHeader = app.getString(R.string.settings_group_data)
        val initialRight = compose.onNodeWithText(rotation).fetchSemanticsNode().boundsInRoot
        capture("settings_480_before")
        scrollPane("two_pane_primary").performScrollToNode(hasText(backupHeader))
        compose.onNodeWithText(backupHeader).performClick()
        compose.waitForIdle()
        scrollPane("two_pane_primary").performScrollToNode(hasText(app.getString(R.string.settings_backup_all)))
        assertEquals(initialRight, compose.onNodeWithText(rotation).fetchSemanticsNode().boundsInRoot)
        scrollPane("two_pane_secondary").performScrollToNode(hasText(app.getString(R.string.settings_about)))
        compose.onNodeWithText(app.getString(R.string.settings_about)).assertIsDisplayed().performClick()
        assertEquals(1, aboutClicks)
        compose.onNodeWithText(app.getString(R.string.settings_backup_all)).assertIsDisplayed()
        capture("settings_480_after")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun emptyRotationTracksTheNewResultPosition() {
        val vm = model((0..24).map { RemoteProfile("remote_$it", "Remote $it", category = DeviceCategory.TV) })
        var portrait = true
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = if (portrait) 411 else 891
                screenHeightDp = if (portrait) 891 else 411
            }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalInspectionMode provides true) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    Box(Modifier.width(configuration.screenWidthDp.dp)) { RemoteListScreen(vm.home, {}, {}, backupViewModel = vm.homeBackup) }
                }
            }
        }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 25 }
        compose.onNodeWithTag("home_results").performScrollToIndex(16)
        compose.runOnIdle { vm.home.selectCategory(DeviceCategory.AC) }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.isEmpty() }
        portrait = false
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { vm.home.selectCategory(null) }
        compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 25 }
        compose.onNodeWithText(vm.home.filteredRemotes.value.first().name).assertIsDisplayed()
        compose.onNodeWithTag("home_results").performScrollToIndex(4)
        val anchor = vm.home.filteredRemotes.value[4].name
        compose.onNodeWithText(anchor).assertIsDisplayed()
        portrait = true
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText(anchor).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-w1024dp-h600dp-land-mdpi")
    fun largeTextDarkSettingsKeepValuesAndActionsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        val vm = model()
        compose.setContent { IrRemoteTheme(darkTheme = true, dynamicColor = false) { SettingsScreen(vm.settings, {}, backupViewModel = vm.backup) } }
        scrollPane("two_pane_primary").performScrollToNode(hasText(app.getString(R.string.settings_color_mode)))
        compose.onNodeWithText(app.getString(R.string.settings_color_mode)).assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.color_mode_dark)).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(AppColorMode.DARK, vm.settings.colorMode.value)
        val backupHeader = app.getString(R.string.settings_group_data)
        scrollPane("two_pane_primary").performScrollToNode(hasText(backupHeader))
        compose.onNodeWithText(backupHeader).performClick()
        compose.waitForIdle()
        scrollPane("two_pane_primary").performScrollToNode(hasText(app.getString(R.string.settings_backup_all)))
        scrollPane("two_pane_secondary").performScrollToNode(hasText(app.getString(R.string.settings_about)))
        compose.onNodeWithText(app.getString(R.string.settings_about)).assertIsDisplayed()
        capture("settings_1024_dark_200")
    }

    @Test
    @Config(qualifiers = "en-w480dp-h320dp-land-mdpi")
    fun narrowEnglishHomeKeepsSearchRoomAndAddReachable() = narrowLargeHome("en", dark = false)

    @Test
    @Config(qualifiers = "ja-w480dp-h320dp-land-mdpi")
    fun narrowJapaneseHomeKeepsSearchRoomAndAddReachable() = narrowLargeHome("ja", dark = true)

    @Test
    @Config(qualifiers = "b+zh+Hant-w480dp-h320dp-land-mdpi")
    fun narrowTraditionalHomeKeepsSearchRoomAndAddReachable() = narrowLargeHome("hant", dark = true, black = true)

    @Test
    fun narrowChineseHomeKeepsSearchRoomAndAddReachable() = narrowLargeHome("zh", dark = false, dynamic = true)

    private fun narrowLargeHome(locale: String, dark: Boolean, black: Boolean = false, dynamic: Boolean = false) {
        RuntimeEnvironment.setFontScale(2f)
        try {
            val vm = model(listOf(RemoteProfile("landscape_tv", "Study TV", room = "Study", category = DeviceCategory.TV)))
            var additions = 0
            compose.setContent { IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                RemoteListScreen(vm.home, {}, { additions++ }, backupViewModel = vm.homeBackup)
            } }
            compose.waitUntil(5_000) { vm.home.filteredRemotes.value.size == 1 }
            compose.onNodeWithText(app.getString(R.string.screen_search_short)).assertIsDisplayed()
            val searchLayout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(app.getString(R.string.screen_search_short), useUnmergedTree = true)
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(searchLayout) }
            assertEquals(1, searchLayout.single().lineCount)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).assertIsDisplayed()
            capture("home_480_${locale}_200_before")
            compose.onNodeWithText(app.getString(R.string.screen_all_rooms)).performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText("Study").performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_room)).assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_sort)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_add_remote)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.home_action_match_remote)).performClick()
            assertEquals(1, additions)
            capture("home_480_${locale}_200_after")
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }
}
