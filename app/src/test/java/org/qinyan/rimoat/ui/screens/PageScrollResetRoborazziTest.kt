package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import org.qinyan.rimoat.AppBackStackOperations
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class PageScrollResetRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String) {
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/scroll_reset_$name.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun settingsKeepsScrollFromAboutResetsAfterExitAndResetsAfterCrossBranchJump() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app)
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val fixture = PageViewModelFixture(repository, transmitterManager, themePreferences)
        lateinit var backStack: androidx.navigation3.runtime.NavBackStack<NavKey>
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    val stack = rememberNavBackStack(AppScreen.RemoteList)
                    backStack = stack
                    NavDisplay(
                        backStack = stack,
                        onBack = { AppBackStackOperations.pop(stack) },
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator()
                        ),
                        entryProvider = entryProvider {
                            entry<AppScreen.RemoteList> {
                                Box(Modifier.fillMaxSize()) {
                                    Button(onClick = { AppBackStackOperations.push(stack, AppScreen.Settings) }) { Text("打开设置") }
                                }
                            }
                            entry<AppScreen.Settings> {
                                SettingsScreen(
                                    viewModel = fixture.settings,
                                    onBack = { AppBackStackOperations.pop(stack) },
                                    onAboutClick = { AppBackStackOperations.push(stack, AppScreen.About) },
                                    backupViewModel = fixture.backup
                                )
                            }
                            entry<AppScreen.About> {
                                AboutScreen(
                                    onBack = { AppBackStackOperations.pop(stack) },
                                    onLicensesClick = { AppBackStackOperations.push(stack, AppScreen.OpenSourceLicenses) }
                                )
                            }
                            entry<AppScreen.OpenSourceLicenses> {
                                OpenSourceLicensesScreen(
                                    onBack = { AppBackStackOperations.pop(stack) }
                                )
                            }
                        }
                    )
                }
            }

            compose.onNodeWithText("打开设置").performClick()
            compose.waitForIdle()
            val settingsList = compose.onNode(hasScrollAction())
            val initialTop = settingsList.fetchSemanticsNode().boundsInRoot.top
            val initialScroll = settingsList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertEquals(0f, initialScroll, 0.01f)

            settingsList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            settingsList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            compose.waitForIdle()
            val scrolledTop = settingsList.fetchSemanticsNode().boundsInRoot.top
            val scrolledPosition = settingsList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue("Expected Settings to scroll down, got $scrolledPosition", scrolledPosition > 1f)
            assertTrue("Expected Settings TopAppBar to collapse", scrolledTop < initialTop)
            capture("settings_scrolled")

            // Forward to About -> Back to Settings keeps position.
            compose.onNodeWithText(app.getString(R.string.settings_about)).performClick()
            compose.onNodeWithText(app.getString(R.string.about_title)).assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
            compose.waitForIdle()
            val returnedNode = settingsList.fetchSemanticsNode()
            assertEquals(scrolledPosition, returnedNode.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            assertEquals(scrolledTop, returnedNode.boundsInRoot.top, 0.5f)

            // Exit Settings to Home -> Re-enter Settings resets to top and expands TopAppBar.
            compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
            compose.onNodeWithText("打开设置").assertIsDisplayed()
            compose.onNodeWithText("打开设置").performClick()
            compose.waitForIdle()
            val reenteredNode = settingsList.fetchSemanticsNode()
            assertEquals(0f, reenteredNode.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            assertEquals(initialTop, reenteredNode.boundsInRoot.top, 0.5f)
            capture("settings_reentered")

            // Cross-branch jump from deep Settings -> About -> Licenses straight to Home clears Settings too.
            settingsList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            settingsList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            compose.waitForIdle()
            assertTrue(settingsList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 1f)
            compose.onNodeWithText(app.getString(R.string.settings_about)).performClick()
            compose.onNodeWithText(app.getString(R.string.about_license)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }

            compose.runOnIdle { AppBackStackOperations.returnToRoot(backStack) }
            compose.onNodeWithText("打开设置").assertIsDisplayed()
            compose.onNodeWithText("打开设置").performClick()
            compose.waitForIdle()
            val afterJumpNode = settingsList.fetchSemanticsNode()
            assertEquals(0f, afterJumpNode.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            assertEquals(initialTop, afterJumpNode.boundsInRoot.top, 0.5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun brandListKeepsPositionFromWizardAndResetsAfterReturningToCategory() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app)
        val transmitterManager = IrTransmitterManager(app, scope)
        val tvCategory = IrCategory(1, "电视", "TV", "tv")
        val brands = (1..36).map { index ->
            val letter = ('A' + (index - 1) % 26)
            IrBrand(
                brandIdx = index,
                nameCn = "品牌$letter$index",
                nameEn = "Brand$letter$index",
                pinyin = "${letter.lowercase()}brand$index",
                remoteCount = 1
            )
        }
        val fakeCatalog = object : IrCatalog {
            override suspend fun getCategories(): List<IrCategory> = listOf(tvCategory)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> =
                if (searchQuery.isBlank()) brands else brands.filter {
                    it.nameCn.contains(searchQuery, true) || it.nameEn.contains(searchQuery, true)
                }
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> {
                val brand = brands.first { it.brandIdx == brandIdx }
                return listOf(IrRemoteModel("r_$brandIdx", 1, "电视", brandIdx, brand.nameCn, brand.nameEn, 1, "", 1))
            }
            override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                val power = RemoteButton(id = "power", label = "电源", signalType = SignalType.NEC, necAddress = 0, necCommand = 1)
                return power to null
            }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile =
                RemoteProfile(
                    id = model.remoteId,
                    name = customName ?: model.brandCn,
                    category = DeviceCategory.TV,
                    brand = model.brandCn,
                    brandIdx = model.brandIdx,
                    buttons = listOf(RemoteButton(id = "power", label = "电源", signalType = SignalType.NEC, necAddress = 0, necCommand = 1))
                )
        }
        val viewModel = AddRemoteViewModel(fakeCatalog, repository, transmitterManager)
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    AddRemoteScreen(
                        viewModel = viewModel,
                        onBack = {},
                        onRemoteCreated = {}
                    )
                }
            }

            compose.waitUntil(10_000) { compose.onAllNodesWithText("电视").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("电视").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
            val brandList = compose.onNode(hasScrollAction())
            val initialTop = brandList.fetchSemanticsNode().boundsInRoot.top
            assertEquals(0f, brandList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)

            brandList.performTouchInput { swipeUp(startY = bottom - 80f, endY = top + 60f, durationMillis = 350) }
            brandList.performTouchInput { swipeUp(startY = bottom - 80f, endY = top + 60f, durationMillis = 350) }
            compose.waitForIdle()
            val scrolledTop = brandList.fetchSemanticsNode().boundsInRoot.top
            val scrolledPosition = brandList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue("Expected brand list to scroll down, got $scrolledPosition", scrolledPosition > 2f)
            assertTrue("Expected brand TopAppBar to collapse", scrolledTop < initialTop)
            capture("brand_scrolled")

            // Enter a visible brand -> Back to brand list keeps position.
            val visibleBrands = brands.filter { brand ->
                compose.onAllNodesWithText(brand.nameCn).fetchSemanticsNodes().isNotEmpty()
            }
            val visibleBrand = visibleBrands[visibleBrands.size / 2]
            compose.onNodeWithText(visibleBrand.nameCn).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_match_brand, visibleBrand.nameCn))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitForIdle()
            val returnedNode = brandList.fetchSemanticsNode()
            assertEquals(scrolledPosition, returnedNode.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            assertEquals(scrolledTop, returnedNode.boundsInRoot.top, 0.5f)

            // Back to category -> Re-select the same category resets brand list to top & expands TopAppBar.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("电视").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("电视").performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val reenteredNode = brandList.fetchSemanticsNode()
            assertEquals(0f, reenteredNode.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            assertEquals(initialTop, reenteredNode.boundsInRoot.top, 0.5f)
            capture("brand_reentered")
        } finally {
            scope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-port-mdpi")
    fun openSourceLicensesResetsListAfterExitAndResetsDetailOnReentry() {
        AppStrings.initialize(app)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                val stack = rememberNavBackStack(AppScreen.About)
                NavDisplay(
                    backStack = stack,
                    onBack = { AppBackStackOperations.pop(stack) },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator()
                    ),
                    entryProvider = entryProvider {
                        entry<AppScreen.About> {
                            AboutScreen(
                                onBack = {},
                                onLicensesClick = { AppBackStackOperations.push(stack, AppScreen.OpenSourceLicenses) }
                            )
                        }
                        entry<AppScreen.OpenSourceLicenses> {
                            OpenSourceLicensesScreen(
                                onBack = { AppBackStackOperations.pop(stack) }
                            )
                        }
                    }
                )
            }
        }

        compose.onNodeWithText(app.getString(R.string.about_license)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        val list = compose.onNode(hasScrollAction())
        val expandedTop = list.fetchSemanticsNode().boundsInRoot.top
        list.performTouchInput { swipeUp(startY = bottom - 80f, endY = bottom - 490f, durationMillis = 400) }
        compose.waitForIdle()
        val listScrollBeforeDetail = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue(listScrollBeforeDetail > 1f)

        // Open a library detail, scroll it down, return to list (keeps list scroll), then reopen same library (detail resets to top).
        val targetLibrary = "Android Graphics Path"
        compose.onNodeWithText(targetLibrary).performTouchInput { click() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("androidx.graphics:graphics-path:1.0.1").fetchSemanticsNodes().isNotEmpty() }
        val detail = compose.onNode(hasScrollAction())
        detail.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
        detail.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
        compose.waitForIdle()
        val detailScrolled = detail.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Expected license detail to scroll down, got $detailScrolled", detailScrolled > 0f)
        capture("license_detail_scrolled")

        compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        compose.waitForIdle()
        assertEquals(listScrollBeforeDetail, list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)

        compose.onNodeWithText(targetLibrary).performTouchInput { click() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("androidx.graphics:graphics-path:1.0.1").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        assertEquals(0f, detail.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
        capture("license_detail_reentered")

        // Back to list -> enter search text -> back to About -> re-enter Licenses resets scroll, TopAppBar, and search query.
        compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(app.getString(R.string.common_back)).performClick()
        compose.onNodeWithText(app.getString(R.string.about_title)).assertIsDisplayed()

        compose.onNodeWithText(app.getString(R.string.about_license)).performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val resetList = list.fetchSemanticsNode()
        assertEquals(0f, resetList.config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
        assertEquals(expandedTop, resetList.boundsInRoot.top, 0.5f)
        capture("license_list_reentered")
    }

    @Test
    @Config(qualifiers = "en-w900dp-h560dp-land-mdpi")
    fun openSourceLicensesWideDetailResetsWhenSwitchingLibraries() {
        AppStrings.initialize(app)
        var libraryId by mutableStateOf<String?>(null)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                OpenSourceLicensesScreen(
                    libraryId = libraryId,
                    onBack = {},
                    onLibraryClick = { libraryId = it }
                )
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Activity") and hasClickAction()).performClick()
        compose.waitForIdle()
        val scrollables = compose.onAllNodes(hasScrollAction())
        val detailPane = scrollables[1]
        detailPane.performTouchInput { swipeUp(startY = bottom - 40f, endY = top + 40f, durationMillis = 350) }
        detailPane.performTouchInput { swipeUp(startY = bottom - 40f, endY = top + 40f, durationMillis = 350) }
        compose.waitForIdle()
        assertTrue(detailPane.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)

        // Switch to another library then switch back to Activity: detail pane must start at top.
        compose.onNode(hasText("Activity Compose") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Activity") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(0f, detailPane.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
        capture("license_wide_reselected")
    }

    @Test
    fun predictiveBackCancelPreservesScrollPosition() {
        var page by mutableStateOf("detail")
        lateinit var dispatcher: OnBackPressedDispatcher
        lateinit var detailListState: LazyListState
        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                MotionContent(
                    targetState = page,
                    contentKey = { it },
                    isBack = { from, to -> from == "detail" && to == "home" },
                    backTarget = if (page == "detail") "home" else null,
                    onBack = { page = "home" }
                ) { current ->
                    if (current == "home") {
                        Text("Home")
                    } else {
                        val state = rememberLazyListState()
                        detailListState = state
                        LazyColumn(Modifier.fillMaxSize().testTag("detail_list"), state = state) {
                            items(40) { idx ->
                                Surface(Modifier.fillMaxWidth().height(72.dp).padding(4.dp)) {
                                    Text("Item $idx")
                                }
                            }
                        }
                    }
                }
            }
        }

        val list = compose.onNodeWithTag("detail_list")
        list.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 60f, durationMillis = 350) }
        compose.waitForIdle()
        val indexBefore = compose.runOnIdle { detailListState.firstVisibleItemIndex }
        val offsetBefore = compose.runOnIdle { detailListState.firstVisibleItemScrollOffset }
        assertTrue(indexBefore > 0 || offsetBefore > 0)

        compose.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 0f, 0.45f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            dispatcher.dispatchOnBackCancelled()
        }
        compose.waitForIdle()

        assertEquals("detail", page)
        assertEquals(indexBefore, compose.runOnIdle { detailListState.firstVisibleItemIndex })
        assertEquals(offsetBefore, compose.runOnIdle { detailListState.firstVisibleItemScrollOffset })
    }

    @Test
    fun roomManagementResetsMemberListScrollAfterReturningToRoomList() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app)
        runBlocking {
            repository.awaitLoaded()
            repeat(24) { idx ->
                repository.saveRemote(
                    RemoteProfile(
                        id = "room_remote_$idx",
                        name = "客厅设备 ${idx + 1}",
                        category = DeviceCategory.TV,
                        room = "客厅"
                    )
                )
            }
        }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val fixture = PageViewModelFixture(repository, transmitterManager, themePreferences)
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RoomManagementScreen(viewModel = fixture.rooms, onBack = {})
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText("客厅").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("客厅").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("客厅设备", substring = true).fetchSemanticsNodes().isNotEmpty()
            }

            val memberList = compose.onNode(hasScrollAction())
            memberList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            memberList.performTouchInput { swipeUp(startY = bottom - 60f, endY = top + 40f, durationMillis = 350) }
            compose.waitForIdle()
            assertTrue(memberList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 1f)

            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("客厅").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("客厅").performClick()
            compose.waitForIdle()
            assertEquals(0f, memberList.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 0.01f)
            capture("room_detail_reentered")
        } finally {
            scope.cancel()
        }
    }
}
