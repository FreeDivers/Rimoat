package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.DarkColorScheme
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.LightColorScheme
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
@OptIn(ExperimentalRoborazziApi::class)
class ExpressiveCommonComponentsRoborazziTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun expressiveSurfaceTokensExposeLightDarkAndAmoledHierarchy() {
        var dark by mutableStateOf(false)
        var pureBlack by mutableStateOf(false)
        var sheet = Color.Unspecified
        var sheetCard = Color.Unspecified
        var dialogCard = Color.Unspecified
        var selectedCard = Color.Unspecified
        var onSelectedCard = Color.Unspecified

        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = false, pureBlackBackground = pureBlack) {
                sheet = ExpressiveSurface.sheetContainer
                sheetCard = ExpressiveSurface.sheetCard
                dialogCard = ExpressiveSurface.dialogCard
                selectedCard = ExpressiveSurface.selectedCard
                onSelectedCard = ExpressiveSurface.onSelectedCard
            }
        }
        compose.runOnIdle {
            assertEquals(LightColorScheme.surfaceContainer, sheet)
            assertEquals(LightColorScheme.surfaceContainerLowest, sheetCard)
            assertEquals(LightColorScheme.surfaceContainerLowest, dialogCard)
            assertEquals(LightColorScheme.primaryContainer, selectedCard)
            assertEquals(LightColorScheme.onPrimaryContainer, onSelectedCard)
            dark = true
        }
        compose.runOnIdle {
            assertEquals(DarkColorScheme.surfaceContainerLow, sheet)
            assertEquals(DarkColorScheme.surfaceContainer, sheetCard)
            assertEquals(DarkColorScheme.surfaceContainerHighest, dialogCard)
            assertEquals(DarkColorScheme.primaryContainer, selectedCard)
            assertEquals(DarkColorScheme.onPrimaryContainer, onSelectedCard)
            pureBlack = true
        }
        compose.runOnIdle {
            assertEquals(DarkColorScheme.surfaceContainerLow, sheet)
            assertEquals(DarkColorScheme.surfaceContainer, sheetCard)
            assertEquals(DarkColorScheme.surfaceContainerHighest, dialogCard)
        }
    }

    @Test
    fun pageSwitcherAndSearchBarAndSettingsRowsInLight() {
        verifyShowcase(dark = false, fontScale = 1f, suffix = "light")
    }

    @Test
    fun pageSwitcherAndSearchBarAndSettingsRowsInDark() {
        verifyShowcase(dark = true, fontScale = 1f, suffix = "dark")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun pageSwitcherAndSettingsRowsAdaptToNarrowDoubleFontScaleLight() {
        verifyShowcase(dark = false, fontScale = 2f, suffix = "narrow_large_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun pageSwitcherAndSettingsRowsAdaptToNarrowDoubleFontScaleDark() {
        verifyShowcase(dark = true, fontScale = 2f, suffix = "narrow_large_dark")
    }

    private fun verifyShowcase(dark: Boolean, fontScale: Float, suffix: String) {
        RuntimeEnvironment.setFontScale(fontScale)
        var page by mutableIntStateOf(0)
        var query by mutableStateOf("")
        var selectedRoom by mutableStateOf("客厅")
        var colorModeIndex by mutableIntStateOf(0)
        val colorModes = listOf("跟随系统", "浅色模式", "深色模式")

        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RemoteSearchBar(
                                query = query,
                                onQueryChange = { query = it },
                                placeholder = "搜索遥控器或品牌"
                            )
                            ExpressivePageSwitcher(
                                labels = listOf("常用控制", "更多功能与扩展"),
                                selectedIndex = page,
                                onSelect = { page = it }
                            )
                            SectionHeader("外观与显示")
                            Column(verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                                SettingsChoiceAction(
                                    title = "颜色模式",
                                    icon = Icons.Rounded.Brightness6,
                                    value = colorModes[colorModeIndex],
                                    options = colorModes,
                                    selectedIndex = colorModeIndex,
                                    onSelected = { colorModeIndex = it },
                                    index = 0,
                                    count = 3
                                )
                                SettingsValueRow(
                                    title = "红外发射通道",
                                    icon = Icons.Rounded.SettingsInputAntenna,
                                    value = "自动选择",
                                    trailingIcon = Icons.Rounded.Brightness6,
                                    trailingIconSize = 24.dp,
                                    enabled = true,
                                    onClick = {},
                                    index = 1,
                                    count = 3
                                )
                                SettingsAction(
                                    title = "回收站",
                                    icon = Icons.Rounded.Delete,
                                    index = 2,
                                    count = 3,
                                    onClick = {}
                                )
                            }
                            RoomPickerField(
                                room = selectedRoom,
                                rooms = listOf("客厅", "主卧", "书房"),
                                onRoomChange = { selectedRoom = it }
                            )
                        }
                    }
                }
            }
        }

        compose.onNodeWithText("更多功能与扩展").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, page) }
        compose.onNodeWithText("更多功能与扩展").assertIsSelected()
        compose.onNodeWithText("主卧").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("主卧", selectedRoom) }
        compose.onNodeWithText("搜索遥控器或品牌").performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/p0_components_$suffix.webp", roborazziOptions = options)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun roomCreateDialogUsesSingleLineFieldAtDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        var selectedRoom by mutableStateOf("")
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Surface(Modifier.fillMaxSize(), color = ExpressiveSurface.canvas) {
                        RoomPickerField(
                            room = selectedRoom,
                            rooms = listOf("客厅"),
                            onRoomChange = { selectedRoom = it },
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.room_picker_create)).performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
        val input = compose.onNode(hasSetTextAction() and hasText(app.getString(R.string.screen_room_name)))
        input.performTextInput("阳光大阳台")
        compose.onNode(isDialog()).captureRoboImage("src/test/screenshots/p0_room_create_dialog_dark.webp", roborazziOptions = options)
        compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
        compose.runOnIdle {
            assertEquals("阳光大阳台", selectedRoom)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun singleChoiceRowsAdaptInsideDialogLightAtDoubleFontScale() {
        verifySingleChoiceDialog(dark = false, screenshot = "p0_choice_dialog_light")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun singleChoiceRowsAdaptInsideDialogDarkAtDoubleFontScale() {
        verifySingleChoiceDialog(dark = true, screenshot = "p0_choice_dialog_dark")
    }

    private fun verifySingleChoiceDialog(dark: Boolean, screenshot: String) {
        RuntimeEnvironment.setFontScale(2f)
        var selectedIndex by mutableIntStateOf(0)
        val items = listOf(
            "内置红外发射器" to "使用手机顶部红外模组",
            "USB 串口红外" to "外接 CH340 串口模块"
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                MotionAlertDialog(
                    onDismissRequest = {},
                    title = { Text("选择发射源") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                            items.forEachIndexed { index, (title, desc) ->
                                ExpressiveSingleChoiceRow(
                                    title = title,
                                    description = desc,
                                    selected = selectedIndex == index,
                                    onClick = { selectedIndex = index },
                                    icon = Icons.Rounded.Usb,
                                    index = index,
                                    count = items.size
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {}, shapes = ButtonDefaults.shapes()) {
                            Text("确定")
                        }
                    }
                )
            }
        }
        compose.onNodeWithText("内置红外发射器").assertIsSelected()
        compose.onNode(isDialog()).captureRoboImage("src/test/screenshots/$screenshot.webp", roborazziOptions = options)
    }
}
