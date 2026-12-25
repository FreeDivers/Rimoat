package org.qinyan.rimoat.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h240dp-mdpi", application = Application::class)
@OptIn(ExperimentalRoborazziApi::class)
class ExpressivePageSwitcherTouchTargetRoborazziTest {

    @get:Rule
    val compose = createComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun tabsMeetMinimum48dpTouchTargetAtDefaultFontScale() {
        RuntimeEnvironment.setFontScale(1f)
        var selected by mutableIntStateOf(0)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(color = ExpressiveSurface.canvas) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                            ExpressivePageSwitcher(
                                labels = listOf("常规功能", "更多功能"),
                                selectedIndex = selected,
                                onSelect = { selected = it }
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("常规功能").assertHeightIsAtLeast(48.dp).assertIsSelected()
        compose.onNodeWithText("更多功能").assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(1, selected) }
        compose.onNodeWithText("更多功能").assertIsSelected()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_page_switcher_48dp_default.webp",
            roborazziOptions = options
        )
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h240dp-mdpi")
    fun tabsRemainAtLeast48dpAndReadableAtDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        var selected by mutableIntStateOf(0)
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(color = ExpressiveSurface.canvas) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                            ExpressivePageSwitcher(
                                labels = listOf("常规功能", "更多功能"),
                                selectedIndex = selected,
                                onSelect = { selected = it }
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("常规功能").assertHeightIsAtLeast(48.dp).assertIsSelected()
        compose.onNodeWithText("更多功能").assertHeightIsAtLeast(48.dp)
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_page_switcher_48dp_200pct_dark.webp",
            roborazziOptions = options
        )
    }
}
