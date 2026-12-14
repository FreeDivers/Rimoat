package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.screens.tvRemoteItems
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi")
class HoldTooltipPolicyRoborazziTest {
    @get:Rule val compose = createComposeRule()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun labeledRemoteButtonsSuppressHoldTooltipWhileIconOnlyDpadKeepsIt() {
        val signal = listOf(9000, 4500, 560)
        val profile = RemoteProfile(
            id = "tv_tooltip_policy",
            name = "客厅电视",
            category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("up", app.getString(R.string.control_up), key = ButtonKey.UP, rawPattern = signal),
                RemoteButton("down", app.getString(R.string.control_down), key = ButtonKey.DOWN, rawPattern = signal),
                RemoteButton("left", app.getString(R.string.control_left), key = ButtonKey.LEFT, rawPattern = signal),
                RemoteButton("right", app.getString(R.string.control_right), key = ButtonKey.RIGHT, rawPattern = signal),
                RemoteButton("ok", app.getString(R.string.control_ok), key = ButtonKey.OK, rawPattern = signal),
                RemoteButton("vol_up", app.getString(R.string.screen_volume_up), key = ButtonKey.VOLUME_UP, rawPattern = signal),
                RemoteButton("vol_down", app.getString(R.string.screen_volume_down), key = ButtonKey.VOLUME_DOWN, rawPattern = signal),
                RemoteButton("ch_up", app.getString(R.string.screen_channel_up), key = ButtonKey.CHANNEL_UP, rawPattern = signal),
                RemoteButton("ch_down", app.getString(R.string.screen_channel_down), key = ButtonKey.CHANNEL_DOWN, rawPattern = signal)
            )
        )
        val repeats = mutableListOf<String>()

        compose.setContent {
            IrRemoteTheme(dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            tvRemoteItems(
                                profile = profile,
                                onSendButton = {},
                                onRepeatButton = { repeats += it.id }
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/tv_hold_tooltip_before.webp",
            roborazziOptions = options
        )

        val volumeUpLabel = app.getString(R.string.screen_volume_up)
        val okLabel = app.getString(R.string.control_ok)
        val upLabel = app.getString(R.string.control_up)

        compose.mainClock.autoAdvance = false

        fun advanceHoldPastTooltipReveal() {
            compose.mainClock.advanceTimeBy(500L)
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(300L)
            compose.mainClock.advanceTimeByFrame()
        }

        // 1. Holding a rocker button that already displays its text label ("音量+") shows no tooltip.
        val volumeUp = compose.onNodeWithContentDescription(volumeUpLabel).assertIsDisplayed()
        volumeUp.performTouchInput { down(center) }
        advanceHoldPastTooltipReveal()
        compose.onNode(isPopup()).assertDoesNotExist()
        assertTrue("Continuous repeat should still trigger while holding volume up", "vol_up" in repeats)
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/tv_hold_tooltip_rocker_held.webp",
            roborazziOptions = options
        )
        volumeUp.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(200L)
        compose.mainClock.advanceTimeByFrame()

        // 2. Holding the D-pad OK button that already displays "OK" shows no tooltip.
        val okButton = compose.onNodeWithContentDescription(okLabel).assertIsDisplayed()
        okButton.performTouchInput { down(center) }
        advanceHoldPastTooltipReveal()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/tv_hold_tooltip_ok_held.webp",
            roborazziOptions = options
        )
        okButton.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(200L)
        compose.mainClock.advanceTimeByFrame()

        // 3. Holding an icon-only D-pad direction ("上") still shows its plain tooltip.
        val upButton = compose.onNodeWithContentDescription(upLabel).assertIsDisplayed()
        upButton.performTouchInput { down(center) }
        advanceHoldPastTooltipReveal()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.onNode(isPopup()).assertIsDisplayed()
        compose.onNodeWithText(upLabel).assertIsDisplayed()
        upButton.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(200L)
        compose.mainClock.advanceTimeByFrame()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/tv_hold_tooltip_after.webp",
            roborazziOptions = options
        )
    }
}
