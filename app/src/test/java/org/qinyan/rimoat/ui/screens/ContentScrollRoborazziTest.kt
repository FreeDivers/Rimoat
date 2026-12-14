package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalMaterial3Api::class, ExperimentalRoborazziApi::class)
class ContentScrollRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun aboutStaysStillWhenItsLinksFit() {
        show { AboutScreen(onBack = {}, onLicensesClick = {}) }
        val versionName = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
        compose.onNodeWithContentDescription(app.getString(R.string.app_name)).assertIsDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.app_name)).assertCountEquals(0)
        compose.onNodeWithText(app.getString(R.string.about_version, versionName)).assertIsDisplayed()
        val body = compose.onNode(hasScrollAction())
        val title = compose.onNodeWithText(app.getString(R.string.about_title))
        val bodyBounds = body.fetchSemanticsNode().boundsInRoot
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        capture("about_before")
        body.performTouchInput { swipeUp() }
        title.performTouchInput { swipe(center, center.copy(y = center.y - 48f), durationMillis = 350) }
        assertEquals(bodyBounds, body.fetchSemanticsNode().boundsInRoot)
        assertEquals(titleBounds, title.fetchSemanticsNode().boundsInRoot)
        capture("about_after")
    }

    @Test
    fun topBarCanReopenWhenCollapsingItMakesTheWholeListFit() {
        var itemHeight by mutableStateOf(80.dp)
        lateinit var listState: LazyListState
        show {
            val list = rememberLazyListState()
            listState = list
            val behavior = rememberContentTopAppBarScrollBehavior(list, enabled = true)
            Scaffold(
                modifier = if (behavior == null) Modifier else Modifier.nestedScroll(behavior.nestedScrollConnection),
                containerColor = ExpressiveSurface.canvas,
                topBar = { ExpressivePageTopBar("Rooms", wide = false, scrollBehavior = behavior) }
            ) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding), state = list) {
                    item {
                        Surface(Modifier.fillMaxWidth().height(itemHeight), color = ExpressiveSurface.card) {
                            Text("Living room", Modifier.padding(16.dp))
                        }
                    }
                }
            }
        }
        val list = compose.onNode(hasScrollAction())
        val expanded = list.fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { itemHeight = (expanded.height + 12f).dp }
        assertTrue(compose.runOnIdle { listState.canScrollForward })
        list.performTouchInput { swipeUp() }
        assertTrue(list.fetchSemanticsNode().boundsInRoot.top < expanded.top)
        assertFalse(compose.runOnIdle { listState.canScrollForward || listState.canScrollBackward })
        capture("threshold_collapsed")
        list.performTouchInput { swipeDown() }
        assertEquals(expanded, list.fetchSemanticsNode().boundsInRoot)
        capture("threshold_expanded")
    }

    @Test
    fun lazyListRestoresCollapsedTopBarAndResetsWhenContentFits() {
        exerciseRestoredScroll(grid = false)
    }

    @Test
    fun lazyGridRestoresCollapsedTopBarAndResetsWhenContentFits() {
        exerciseRestoredScroll(grid = true)
    }

    private fun exerciseRestoredScroll(grid: Boolean) {
        var showPage by mutableStateOf(true)
        var measureContent by mutableStateOf(true)
        var itemCount by mutableIntStateOf(48)
        lateinit var contentState: ScrollableState
        lateinit var appBarState: TopAppBarState
        var canCollapse = false
        show {
            val savedState = rememberSaveableStateHolder()
            if (showPage) savedState.SaveableStateProvider("browse") {
                val content = if (grid) rememberLazyGridState() else rememberLazyListState()
                val appBar = rememberTopAppBarState()
                val behavior = rememberContentTopAppBarScrollBehavior(content, enabled = true, appBarState = appBar)
                SideEffect {
                    contentState = content
                    appBarState = appBar
                    canCollapse = behavior != null
                }
                Scaffold(
                    modifier = if (behavior != null) Modifier.nestedScroll(behavior.nestedScrollConnection) else Modifier,
                    containerColor = ExpressiveSurface.canvas,
                    topBar = { ExpressivePageTopBar("Rooms", wide = false, scrollBehavior = behavior) }
                ) { padding ->
                    val viewport = Modifier.fillMaxSize().padding(padding).testTag("browse")
                    if (measureContent) {
                        when (content) {
                            is LazyGridState -> LazyVerticalGrid(GridCells.Fixed(2), viewport, state = content) {
                                items(itemCount) { ScrollTestItem(it) }
                            }
                            is LazyListState -> LazyColumn(viewport, state = content) {
                                items(itemCount) { ScrollTestItem(it) }
                            }
                        }
                    }
                }
            } else {
                Text("Room details")
            }
        }

        fun scrollPosition() = when (val state = contentState) {
            is LazyGridState -> state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
            is LazyListState -> state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
            else -> error("Expected a lazy scroll state")
        }
        val viewport = compose.onNodeWithTag("browse")
        val expandedTop = viewport.fetchSemanticsNode().boundsInRoot.top
        viewport.performTouchInput { swipeUp() }
        val collapsedTop = viewport.fetchSemanticsNode().boundsInRoot.top
        val previousContent = compose.runOnIdle { contentState }
        val previousAppBar = compose.runOnIdle { appBarState }
        val position = compose.runOnIdle { scrollPosition() }
        val offsets = compose.runOnIdle { appBarState.heightOffset to appBarState.contentOffset }
        assertTrue(position.first > 0)
        assertTrue(collapsedTop < expandedTop)
        assertEquals(previousAppBar.heightOffsetLimit, offsets.first, 0f)
        val name = if (grid) "restored_grid" else "restored_list"
        capture("${name}_before")

        compose.runOnIdle {
            showPage = false
            measureContent = false
        }
        compose.onNodeWithText("Room details").assertIsDisplayed()
        compose.runOnIdle { showPage = true }
        // Hold back layout so the restored state must keep the bar collapsed before measurement.
        compose.waitForIdle()
        compose.runOnIdle {
            assertNotSame(previousContent, contentState)
            assertNotSame(previousAppBar, appBarState)
            assertFalse(contentState.canScrollForward || contentState.canScrollBackward)
            assertEquals(position, scrollPosition())
            assertTrue(canCollapse)
            assertEquals(offsets.first, appBarState.heightOffset, 0f)
            assertEquals(offsets.second, appBarState.contentOffset, 0f)
        }
        compose.runOnIdle { measureContent = true }
        assertEquals(collapsedTop, viewport.fetchSemanticsNode().boundsInRoot.top, 0f)
        assertEquals(position, compose.runOnIdle { scrollPosition() })
        capture("${name}_after")

        compose.runOnIdle { itemCount = 2 }
        assertEquals(expandedTop, viewport.fetchSemanticsNode().boundsInRoot.top, 0f)
        compose.runOnIdle {
            assertFalse(canCollapse)
            assertEquals(0f, appBarState.heightOffset, 0f)
            assertEquals(0f, appBarState.contentOffset, 0f)
        }
        capture("${name}_fit")
    }

    @Composable
    private fun ScrollTestItem(index: Int) {
        Surface(Modifier.fillMaxWidth().height(80.dp), color = ExpressiveSurface.card) {
            Text("Room ${index + 1}", Modifier.padding(16.dp))
        }
    }

    @Test
    fun categoryGridCollapsesOnlyWhenItOverflowsAtDoubleFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        val types = List(48) { index ->
            IrCategory(index + 1, "Appliance ${index + 1}", "Appliance ${index + 1}", "test_${index + 1}")
        }
        var categories by mutableStateOf(types.take(2))
        var canScrollForward: () -> Boolean = { false }
        show {
            val grid = rememberLazyGridState()
            canScrollForward = { grid.canScrollForward }
            val behavior = rememberContentTopAppBarScrollBehavior(grid, enabled = true)
            Scaffold(
                modifier = if (behavior == null) Modifier else Modifier.nestedScroll(behavior.nestedScrollConnection),
                containerColor = ExpressiveSurface.canvas,
                topBar = { ExpressivePageTopBar(app.getString(R.string.screen_choose_category), wide = false, scrollBehavior = behavior) }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).testTag("categories")) {
                    CategorySelectionView(categories, false, {}, categoryGridState = grid)
                }
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        val content = compose.onNodeWithTag("categories")
        val grid = compose.onNode(hasScrollAction())
        val expandedTop = content.fetchSemanticsNode().boundsInRoot.top
        capture("categories_before")
        grid.performTouchInput { swipeUp() }
        assertEquals(expandedTop, content.fetchSemanticsNode().boundsInRoot.top, 0f)
        assertFalse(compose.runOnIdle { canScrollForward() })
        capture("categories_after_swipe")

        compose.runOnIdle { categories = types }
        grid.performTouchInput { swipeUp() }
        assertTrue(content.fetchSemanticsNode().boundsInRoot.top < expandedTop)
        capture("categories_overflow")
        compose.runOnIdle { categories = types.take(2) }
        assertEquals(expandedTop, content.fetchSemanticsNode().boundsInRoot.top, 0f)
        capture("categories_fit_again")
    }

    @Test
    fun brandIndexReachesLastSectionWithoutCreatingSpaceToScroll() {
        val shortList = listOf(
            IrBrand(100, "Alpha", "Alpha", "alpha", 1),
            IrBrand(101, "Middle", "Middle", "middle", 1),
            IrBrand(102, "Zulu", "Zulu", "zulu", 1)
        )
        var brands by mutableStateOf(shortList)
        var canScroll: () -> Boolean = { false }
        show {
            val list = rememberLazyListState()
            canScroll = { list.canScrollForward || list.canScrollBackward }
            val behavior = rememberContentTopAppBarScrollBehavior(list, enabled = brands.isNotEmpty())
            Scaffold(
                modifier = if (behavior == null) Modifier else Modifier.nestedScroll(behavior.nestedScrollConnection),
                containerColor = ExpressiveSurface.canvas,
                topBar = { ExpressivePageTopBar(app.getString(R.string.screen_choose_brand), wide = false, scrollBehavior = behavior) }
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    BrandSelectionView(brands, list, "a", null, false, {}, {})
                }
            }
        }
        val alpha = compose.onNodeWithText("Alpha")
        val originalBounds = alpha.fetchSemanticsNode().boundsInRoot
        val list = compose.onNode(hasScrollAction())
        val rail = compose.onNodeWithContentDescription(app.getString(R.string.screen_brand_index))
        capture("brands_before")
        list.performTouchInput { swipeUp() }
        list.performTouchInput { swipeDown() }
        assertEquals(originalBounds, alpha.fetchSemanticsNode().boundsInRoot)
        assertFalse(compose.runOnIdle { canScroll() })
        rail.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rail.performKeyInput { pressKey(Key.MoveEnd) }
        rail.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Z"))
        assertEquals(originalBounds, alpha.fetchSemanticsNode().boundsInRoot)
        capture("brands_after")

        compose.runOnIdle {
            brands = shortList + List(24) { index -> IrBrand(index + 200, "Beta ${index + 1}", "Beta ${index + 1}", "beta", 1) }
        }
        assertTrue(compose.runOnIdle { canScroll() })
        rail.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        rail.performKeyInput { pressKey(Key.MoveEnd) }
        compose.onNodeWithText("Zulu").assertIsDisplayed()
        capture("brands_last_section")
    }

    private fun show(content: @Composable () -> Unit) {
        AppStrings.initialize(app)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas { content() }
            }
        }
    }

    private fun capture(name: String) {
        compose.onRoot().captureRoboImage("src/test/screenshots/content_scroll_$name.webp", roborazziOptions = options)
    }
}
