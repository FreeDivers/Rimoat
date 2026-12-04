package org.qinyan.rimoat.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RoomAndSortBarRoborazziTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String) {
        compose.onRoot().captureRoboImage(
            "src/test/snapshots/images/RoomAndSortBar_${name}.webp",
            roborazziOptions = options
        )
    }

    @Test
    fun shortAndLongRoomSelectionAnimatesWidthAndGapZh() = exerciseRoomAndSortBar("zh")

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun shortAndLongRoomSelectionAnimatesWidthAndGapEn() = exerciseRoomAndSortBar("en")

    @Test
    fun sortSelectionAnimatesWidthBothWaysZh() = exerciseSortAnimation()

    @Test
    @Config(qualifiers = "en-w411dp-h891dp-mdpi")
    fun sortSelectionAnimatesWidthBothWaysEn() = exerciseSortAnimation()

    private fun exerciseSortAnimation() {
        AppStrings.initialize(app)
        val sortDesc = app.getString(R.string.screen_sort)
        val defaultSortLabel = app.getString(R.string.screen_default_sort)
        val recentSortLabel = app.getString(R.string.screen_recent)
        var recentFirst by mutableStateOf(false)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Box(Modifier.fillMaxWidth()) {
                        RoomAndSortBar(
                            rooms = emptyList(),
                            selectedRoom = null,
                            recentFirst = recentFirst,
                            onSelectRoom = {},
                            onSetRecentFirst = { recentFirst = it }
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        val nameBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot

        // Switch from Name -> Recently used and verify mid-animation expansion.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(sortDesc).performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        compose.onNodeWithText(recentSortLabel).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        val midExpandWidth = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot.width

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val recentBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected sort button to expand for '$recentSortLabel' (${recentBounds.width} > ${nameBounds.width})",
            recentBounds.width > nameBounds.width + 10f
        )
        assertTrue(
            "Expected sort expanding animation to pass through intermediate width (start=${nameBounds.width}, mid=$midExpandWidth, end=${recentBounds.width})",
            midExpandWidth > nameBounds.width && midExpandWidth < recentBounds.width
        )

        // Switch back from Recently used -> Name and verify mid-animation shrink.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(sortDesc).performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        compose.onNodeWithText(defaultSortLabel).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        val midShrinkWidth = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot.width

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val backToNameBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected sort button to shrink back for '$defaultSortLabel' (${backToNameBounds.width} < ${recentBounds.width})",
            backToNameBounds.width < recentBounds.width - 10f
        )
        assertTrue(
            "Expected sort shrinking animation to pass through intermediate width (start=${recentBounds.width}, mid=$midShrinkWidth, end=${backToNameBounds.width})",
            midShrinkWidth < recentBounds.width && midShrinkWidth > backToNameBounds.width
        )
    }

    private fun exerciseRoomAndSortBar(localeTag: String) {
        AppStrings.initialize(app)
        val roomDesc = app.getString(R.string.screen_room)
        val sortDesc = app.getString(R.string.screen_sort)
        val shortRoom = if (localeTag == "zh") "厅" else "A"
        val longRoom = if (localeTag == "zh") "客厅与餐厅和阳台" else "Living Room & Dining"
        var selectedRoom by mutableStateOf<String?>(null)
        var recentFirst by mutableStateOf(false)

        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Box(Modifier.fillMaxWidth()) {
                        RoomAndSortBar(
                            rooms = listOf(shortRoom, longRoom),
                            selectedRoom = selectedRoom,
                            recentFirst = recentFirst,
                            onSelectRoom = { selectedRoom = it },
                            onSetRecentFirst = { recentFirst = it }
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        capture("${localeTag}_1_all_rooms")

        val initialRoomBounds = compose.onNodeWithContentDescription(roomDesc)
            .fetchSemanticsNode().boundsInRoot
        val initialSortBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot
        val initialGap = initialSortBounds.left - initialRoomBounds.right

        // Select a room shorter than "全部房间" / "All rooms" and verify mid-animation + settled state.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(roomDesc).performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        compose.onNodeWithText(shortRoom).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        val midShrinkRoomRight = compose.onNodeWithContentDescription(roomDesc)
            .fetchSemanticsNode().boundsInRoot.right
        val midShrinkSortLeft = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot.left

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        capture("${localeTag}_2_short_room")

        val shortRoomBounds = compose.onNodeWithContentDescription(roomDesc)
            .fetchSemanticsNode().boundsInRoot
        val shortSortBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot
        val shortGap = shortSortBounds.left - shortRoomBounds.right

        assertTrue(
            "Expected room button to shrink for '$shortRoom' (${shortRoomBounds.width} < ${initialRoomBounds.width})",
            shortRoomBounds.width < initialRoomBounds.width - 10f
        )
        assertTrue(
            "Expected sort button to move closer (${shortSortBounds.left} < ${initialSortBounds.left})",
            shortSortBounds.left < initialSortBounds.left - 10f
        )
        assertTrue(
            "Expected gap to stay compact (initial=$initialGap, short=$shortGap)",
            abs(shortGap - initialGap) < 4f
        )
        assertTrue(
            "Expected shrinking animation to pass through intermediate width (initial=${initialRoomBounds.right}, mid=$midShrinkRoomRight, end=${shortRoomBounds.right})",
            midShrinkRoomRight < initialRoomBounds.right && midShrinkRoomRight > shortRoomBounds.right
        )
        assertTrue(
            "Expected sort button to animate closer (initial=${initialSortBounds.left}, mid=$midShrinkSortLeft, end=${shortSortBounds.left})",
            midShrinkSortLeft < initialSortBounds.left && midShrinkSortLeft > shortSortBounds.left
        )

        // Select a longer room name and verify smooth expansion animation.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(roomDesc).performClick()
        compose.mainClock.advanceTimeBy(120)
        compose.waitForIdle()
        compose.onNodeWithText(longRoom).assertIsDisplayed().performClick()
        compose.mainClock.advanceTimeBy(48)
        compose.waitForIdle()
        val midExpandRoomRight = compose.onNodeWithContentDescription(roomDesc)
            .fetchSemanticsNode().boundsInRoot.right
        val midExpandSortLeft = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot.left

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        capture("${localeTag}_3_long_room")

        val longRoomBounds = compose.onNodeWithContentDescription(roomDesc)
            .fetchSemanticsNode().boundsInRoot
        val longSortBounds = compose.onNodeWithContentDescription(sortDesc)
            .fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected room button to expand for '$longRoom' (${longRoomBounds.width} > ${shortRoomBounds.width})",
            longRoomBounds.width > shortRoomBounds.width + 20f
        )
        assertTrue(
            "Expected sort button to shift forward (${longSortBounds.left} > ${shortSortBounds.left})",
            longSortBounds.left > shortSortBounds.left + 20f
        )
        assertTrue(
            "Expected expanding animation to pass through intermediate width (start=${shortRoomBounds.right}, mid=$midExpandRoomRight, end=${longRoomBounds.right})",
            midExpandRoomRight > shortRoomBounds.right && midExpandRoomRight < longRoomBounds.right
        )
        assertTrue(
            "Expected sort button to animate forward (start=${shortSortBounds.left}, mid=$midExpandSortLeft, end=${longSortBounds.left})",
            midExpandSortLeft > shortSortBounds.left && midExpandSortLeft < longSortBounds.left
        )
    }
}
