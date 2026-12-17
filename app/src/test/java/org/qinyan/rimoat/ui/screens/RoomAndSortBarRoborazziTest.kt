@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class, ExperimentalMaterial3Api::class)
class RoomAndSortBarRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String) {
        compose.onRoot().captureRoboImage(
            "src/test/snapshots/images/HomeFloatingToolbar_${name}.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun cascadingFilterMenuSupportsSubmenuSwitchingResetAndSilencesClicksZh() = exerciseCascadingToolbar("zh")

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun cascadingFilterMenuSupportsSubmenuSwitchingResetAndSilencesClicksEn() = exerciseCascadingToolbar("en")

    private fun exerciseCascadingToolbar(localeTag: String) {
        AppStrings.initialize(app)
        var rooms by mutableStateOf<List<String>>(emptyList())
        var selectedRoom by mutableStateOf<String?>(null)
        var selectedCategory by mutableStateOf<DeviceCategory?>(null)
        var recentFirst by mutableStateOf(false)
        var activeContainerArgb = 0
        var toolbarContainerArgb = 0
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        val firstRoom = if (localeTag == "zh") "客厅" else "Living room"
        val secondRoom = if (localeTag == "zh") "卧室" else "Bedroom"

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ProvideExpressiveCanvas {
                        activeContainerArgb = MaterialTheme.colorScheme.primaryContainer.toArgb()
                        toolbarContainerArgb = ExpressiveSurface.card.toArgb()
                        val searchBarState = rememberContainedSearchBarState()
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.BottomStart
                        ) {
                            HomeBottomFloatingToolbar(
                                searchBarState = searchBarState,
                                searchPlaceholder = app.getString(R.string.screen_search_short),
                                searchCapsuleColor = MaterialTheme.colorScheme.surfaceContainer,
                                onSearchClick = {},
                                rooms = rooms,
                                selectedRoom = selectedRoom,
                                selectedCategory = selectedCategory,
                                recentFirst = recentFirst,
                                onSelectRoom = { selectedRoom = it },
                                onSelectCategory = { selectedCategory = it },
                                onSetRecentFirst = { recentFirst = it },
                                onResetFilters = {
                                    selectedRoom = null
                                    selectedCategory = null
                                    recentFirst = false
                                },
                                maxAvailableWidth = 311.dp,
                                wide = false,
                                dismissMenusSignal = false,
                                onMenuOpenChange = {},
                                availableApplianceTypes = listOf(ApplianceType.TV, ApplianceType.AC, ApplianceType.FAN)
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()

        // Toolbar never hosts a standalone room icon button; search pill keeps full width.
        compose.onAllNodesWithTag("home_room_filter_button").assertCountEquals(0)
        val searchWidthWithoutRooms = compose.onNodeWithTag("home_search_bar").fetchSemanticsNode().boundsInRoot.width

        // No rooms -> filter menu omits the Room entry while keeping Sort and Appliance type.
        compose.onNodeWithTag("home_filter_menu_button").assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_sort").assertIsDisplayed()
        compose.onAllNodesWithTag("home_filter_parent_room").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_parent_category").assertIsDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.screen_default_sort)).assertCountEquals(0)
        compose.onAllNodesWithText(app.getString(R.string.screen_category_all)).assertCountEquals(0)
        compose.onAllNodesWithTag("home_filter_reset_item").assertCountEquals(0)
        capture("${localeTag}_1_no_rooms")
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()

        // Add rooms -> toolbar stays uncluttered (no room button, search pill width unchanged),
        // and the Room entry appears inside the cascading filter menu.
        compose.runOnIdle { rooms = listOf(firstRoom, secondRoom) }
        compose.waitForIdle()
        compose.onAllNodesWithTag("home_room_filter_button").assertCountEquals(0)
        val searchWidthWithRooms = compose.onNodeWithTag("home_search_bar").fetchSemanticsNode().boundsInRoot.width
        assertEquals(
            "Search pill width must remain stable when rooms are added",
            searchWidthWithoutRooms,
            searchWidthWithRooms,
            0.5f
        )

        // Open cascading filter menu: default state has Sort, Room, Category, and no Reset group.
        val filterButtonBoundsOnScreen = compose.onNodeWithTag("home_filter_menu_button")
            .fetchSemanticsNode().let { node ->
                node.positionOnScreen to node.size
            }
        compose.onNodeWithTag("home_filter_menu_button").assertIsOff().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_parent_sort").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_parent_room").assertIsDisplayed()
        compose.onNodeWithTag("home_filter_parent_category").assertIsDisplayed()
        compose.onAllNodesWithTag("home_filter_reset_item").assertCountEquals(0)

        val initialParentScreenPos = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen
        val initialParentSize = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().size
        val buttonRight = filterButtonBoundsOnScreen.first.x + filterButtonBoundsOnScreen.second.width
        val parentRight = initialParentScreenPos.x + initialParentSize.width
        assertTrue(
            "Parent menu should stay end-aligned above filter button (parentRight=$parentRight, buttonRight=$buttonRight)",
            abs(parentRight - buttonRight) <= 12f
        )
        assertTrue(
            "Parent menu should sit cleanly above filter button",
            initialParentScreenPos.y + initialParentSize.height < filterButtonBoundsOnScreen.first.y
        )

        // Open Room submenu, verify no parent shift, and select a room -> filter button lights up.
        compose.onNodeWithTag("home_filter_parent_room").performClick()
        compose.waitForIdle()
        val roomNode = compose.onNodeWithText(firstRoom).assertIsDisplayed().fetchSemanticsNode()
        val parentPosWithRoom = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen
        assertEquals(
            "Parent menu X must not shift when opening Room submenu",
            initialParentScreenPos.x,
            parentPosWithRoom.x,
            0.5f
        )
        assertEquals(
            "Parent menu Y must not shift when opening Room submenu",
            initialParentScreenPos.y,
            parentPosWithRoom.y,
            0.5f
        )
        assertTrue(
            "Room submenu should sit to the left of parent menu without overlapping",
            roomNode.positionOnScreen.x + roomNode.size.width <= parentPosWithRoom.x + 1f
        )
        compose.onNodeWithText(firstRoom).performClick()
        compose.waitForIdle()
        assertEquals(firstRoom, selectedRoom)
        compose.onAllNodesWithTag("home_filter_parent_room").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_menu_button").assertIsOn()
        assertCircularActiveBackground("home_filter_menu_button", activeContainerArgb, toolbarContainerArgb)

        // Reopen menu with active room -> Reset group is shown; open Category submenu then switch to Sort.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_reset_item").assertIsDisplayed()
        val activeParentScreenPos = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen

        compose.onNodeWithTag("home_filter_parent_category").performClick()
        compose.waitForIdle()
        val acNode = compose.onNodeWithText(app.getString(R.string.screen_category_ac))
            .assertIsDisplayed()
            .fetchSemanticsNode()
        val parentPosWithCategory = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen
        assertEquals(
            "Parent menu X must not shift when opening Category submenu",
            activeParentScreenPos.x,
            parentPosWithCategory.x,
            0.5f
        )
        assertEquals(
            "Parent menu Y must not shift when opening Category submenu",
            activeParentScreenPos.y,
            parentPosWithCategory.y,
            0.5f
        )
        assertTrue(
            "Category submenu should sit to the left of parent menu without overlapping",
            acNode.positionOnScreen.x + acNode.size.width <= parentPosWithCategory.x + 1f
        )
        capture("${localeTag}_2_cascading_category")

        compose.onNodeWithTag("home_filter_parent_sort").performClick()
        compose.waitForIdle()
        val parentPosWithSort = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen
        assertEquals(
            "Parent menu X must not shift when switching to Sort submenu",
            activeParentScreenPos.x,
            parentPosWithSort.x,
            0.5f
        )
        assertEquals(
            "Parent menu Y must not shift when switching to Sort submenu",
            activeParentScreenPos.y,
            parentPosWithSort.y,
            0.5f
        )
        compose.onNodeWithText(app.getString(R.string.screen_recent)).assertIsDisplayed().performClick()
        compose.waitForIdle()

        // Selecting submenu option updates state and dismisses the whole cascading menu.
        assertTrue(recentFirst)
        compose.onAllNodesWithTag("home_filter_parent_sort").assertCountEquals(0)
        compose.onNodeWithTag("home_filter_menu_button").assertIsOn()
        assertCircularActiveBackground("home_filter_menu_button", activeContainerArgb, toolbarContainerArgb)

        // Reopen menu -> Reset filters segmented group resets room, category, and sort together,
        // while parent menu items omit current filter value labels.
        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home_filter_reset_item").assertIsDisplayed()
        compose.onAllNodesWithText(app.getString(R.string.screen_recent)).assertCountEquals(0)
        compose.onAllNodesWithText(firstRoom).assertCountEquals(0)
        compose.onAllNodesWithText(app.getString(R.string.screen_category_all)).assertCountEquals(0)
        capture("${localeTag}_3_active_with_reset")
        compose.onNodeWithTag("home_filter_reset_item").performClick()
        compose.waitForIdle()
        assertEquals(null, selectedRoom)
        assertEquals(false, recentFirst)
        assertEquals(null, selectedCategory)
        compose.onNodeWithTag("home_filter_menu_button").assertIsOff()
        compose.onAllNodesWithText(app.getString(R.string.screen_reset_filters)).assertCountEquals(0)
        assertEquals(0, clickSounds)
    }

    private fun assertCircularActiveBackground(
        tag: String,
        activeContainerArgb: Int,
        toolbarContainerArgb: Int
    ) {
        val bitmap = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val w = bitmap.width
        val h = bitmap.height
        assertTrue("Expected non-empty button bitmap for $tag (${w}x${h})", w >= 24 && h >= 24)
        val inset = (minOf(w, h) * 0.10f).toInt().coerceAtLeast(2)
        val corners = listOf(
            inset to inset,
            (w - 1 - inset) to inset,
            inset to (h - 1 - inset),
            (w - 1 - inset) to (h - 1 - inset)
        )
        corners.forEach { (x, y) ->
            assertEquals(
                "Expected circular clip outside corner ($x,$y) for active $tag instead of rounded rectangle",
                toolbarContainerArgb,
                bitmap.getPixel(x, y)
            )
        }
        val edgeMidpoints = listOf(
            (w / 2) to inset,
            (w / 2) to (h - 1 - inset),
            inset to (h / 2),
            (w - 1 - inset) to (h / 2)
        )
        edgeMidpoints.forEach { (x, y) ->
            assertEquals(
                "Expected active container fill at circle edge midpoint ($x,$y) for $tag",
                activeContainerArgb,
                bitmap.getPixel(x, y)
            )
        }
    }

    @Test
    fun cascadingFilterParentMenuStaysLockedDuringSubmenuAnimationFrames() {
        AppStrings.initialize(app)
        var selectedCategory by mutableStateOf<DeviceCategory?>(null)
        var recentFirst by mutableStateOf(false)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    val searchBarState = rememberContainedSearchBarState()
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.BottomStart
                    ) {
                        HomeBottomFloatingToolbar(
                            searchBarState = searchBarState,
                            searchPlaceholder = app.getString(R.string.screen_search_short),
                            searchCapsuleColor = MaterialTheme.colorScheme.surfaceContainer,
                            onSearchClick = {},
                            rooms = listOf("客厅", "卧室"),
                            selectedRoom = null,
                            selectedCategory = selectedCategory,
                            recentFirst = recentFirst,
                            onSelectRoom = {},
                            onSelectCategory = { selectedCategory = it },
                            onSetRecentFirst = { recentFirst = it },
                            onResetFilters = {
                                selectedCategory = null
                                recentFirst = false
                            },
                            maxAvailableWidth = 311.dp,
                            wide = false,
                            dismissMenusSignal = false,
                            onMenuOpenChange = {},
                            availableApplianceTypes = listOf(ApplianceType.TV, ApplianceType.AC, ApplianceType.FAN)
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("home_filter_menu_button").performClick()
        compose.waitForIdle()

        val lockedOrigin = compose.onNodeWithTag("home_filter_parent_category")
            .fetchSemanticsNode().positionOnScreen

        compose.mainClock.autoAdvance = false
        try {
            fun assertLockedAcrossFrames(phase: String) {
                listOf(16L, 16L, 32L, 48L, 80L, 160L, 250L).forEach { stepMs ->
                    compose.mainClock.advanceTimeBy(stepMs)
                    compose.waitForIdle()
                    val pos = compose.onNodeWithTag("home_filter_parent_category")
                        .fetchSemanticsNode().positionOnScreen
                    assertEquals("$phase: parent X shifted at +${stepMs}ms", lockedOrigin.x, pos.x, 0.5f)
                    assertEquals("$phase: parent Y shifted at +${stepMs}ms", lockedOrigin.y, pos.y, 0.5f)
                }
            }

            compose.onNodeWithTag("home_filter_parent_category").performClick()
            assertLockedAcrossFrames("open category submenu")

            compose.onNodeWithTag("home_filter_parent_room").performClick()
            assertLockedAcrossFrames("switch to room submenu")

            compose.onNodeWithTag("home_filter_parent_sort").performClick()
            assertLockedAcrossFrames("switch to sort submenu")

            compose.onNodeWithTag("home_filter_parent_sort").performClick()
            assertLockedAcrossFrames("collapse sort submenu")
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
