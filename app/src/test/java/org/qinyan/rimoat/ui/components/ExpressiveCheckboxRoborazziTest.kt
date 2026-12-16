package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.ImportDocument
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.screens.MigrationImportDialog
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
@OptIn(ExperimentalRoborazziApi::class)
class ExpressiveCheckboxRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        RuntimeEnvironment.setFontScale(1f)
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun segmentedRowsToggleDisabledAndSilenceClickSoundsLight() {
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        var acChecked by mutableStateOf(true)
        var tvChecked by mutableStateOf(false)
        var fanChecked by mutableStateOf(false)
        var standaloneChecked by mutableStateOf(false)

        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ProvideExpressiveCanvas {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(ExpressiveSurface.canvas)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                        ) {
                            ExpressiveCheckboxRow(
                                title = "客厅空调",
                                description = "客厅",
                                icon = Icons.Rounded.AcUnit,
                                checked = acChecked,
                                onCheckedChange = { acChecked = it },
                                index = 0,
                                count = 3
                            )
                            ExpressiveCheckboxRow(
                                title = "客厅电视",
                                description = "客厅",
                                icon = Icons.Rounded.Tv,
                                checked = tvChecked,
                                onCheckedChange = { tvChecked = it },
                                index = 1,
                                count = 3
                            )
                            ExpressiveCheckboxRow(
                                title = "卧室风扇",
                                description = "达到上限已禁用",
                                icon = Icons.Rounded.Air,
                                checked = fanChecked,
                                enabled = false,
                                onCheckedChange = { fanChecked = it },
                                index = 2,
                                count = 3
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("独立复选框", style = MaterialTheme.typography.bodyMedium)
                                ExpressiveCheckbox(
                                    checked = standaloneChecked,
                                    onCheckedChange = { standaloneChecked = it },
                                    modifier = Modifier.testTag("standalone_checkbox")
                                )
                            }
                        }
                    }
                }
            }
        }

        val checkboxRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        val acNode = composeRule.onNodeWithText("客厅空调")
        val tvNode = composeRule.onNodeWithText("客厅电视")
        val fanNode = composeRule.onNodeWithText("卧室风扇")
        val standaloneNode = composeRule.onNodeWithTag("standalone_checkbox")

        acNode.assert(checkboxRole).assertIsOn().assertIsEnabled()
        tvNode.assert(checkboxRole).assertIsOff().assertIsEnabled()
        fanNode.assert(checkboxRole).assertIsOff().assertIsNotEnabled()
        standaloneNode.assert(checkboxRole).assertIsOff().assertIsEnabled()

        composeRule.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_checkbox_light_before.webp",
            roborazziOptions = screenshotOptions
        )

        tvNode.performClick()
        fanNode.performClick()
        standaloneNode.performClick()
        composeRule.waitForIdle()

        assertTrue(tvChecked)
        assertFalse(fanChecked)
        assertTrue(standaloneChecked)
        tvNode.assertIsOn()
        fanNode.assertIsOff()
        standaloneNode.assertIsOn()
        assertEquals("ExpressiveCheckbox interactions must remain silent", 0, clickSounds)

        composeRule.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_checkbox_light_after.webp",
            roborazziOptions = screenshotOptions
        )
    }

    @Test
    fun segmentedRowsAmoledDarkThemeContrastAndToggle() {
        var first by mutableStateOf(true)
        var second by mutableStateOf(false)

        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false, pureBlackBackground = true) {
                ProvideExpressiveCanvas {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ExpressiveSurface.canvas)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                    ) {
                        ExpressiveCheckboxRow(
                            title = "客厅空调",
                            description = "已选中",
                            icon = Icons.Rounded.AcUnit,
                            checked = first,
                            onCheckedChange = { first = it },
                            index = 0,
                            count = 2
                        )
                        ExpressiveCheckboxRow(
                            title = "卧室电视",
                            description = "未选中",
                            icon = Icons.Rounded.Tv,
                            checked = second,
                            onCheckedChange = { second = it },
                            index = 1,
                            count = 2
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("客厅空调").assertIsOn()
        composeRule.onNodeWithText("卧室电视").assertIsOff()
        composeRule.onRoot().captureRoboImage(
            "src/test/screenshots/expressive_checkbox_amoled.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.onNodeWithText("卧室电视").performClick()
        composeRule.waitForIdle()
        assertTrue(second)
        composeRule.onNodeWithText("卧室电视").assertIsOn()
    }

    @Test
    fun migrationImportDialogUsesUnifiedTrailingCheckboxRowsDark() {
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        val document = ImportDocument(
            backup = RemoteBackup(
                remotes = listOf(
                    RemoteProfile(id = "tv_1", name = "客厅电视", category = DeviceCategory.TV, room = "客厅")
                ),
                rooms = listOf("客厅"),
                preferences = PortablePreferences(
                    dynamicColors = true,
                    pureBlack = true,
                    volumeKeyMapping = false
                )
            )
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    MigrationImportDialog(
                        document = document,
                        existingIds = emptySet(),
                        busy = false,
                        onDismiss = {},
                        onImport = { _, _, _ -> }
                    )
                }
            }
        }

        val inDialog = hasAnyAncestor(isDialog())
        val pureBlackLabel = app.getString(
            R.string.migration_pure_black,
            app.getString(R.string.control_on)
        )
        val pureBlackRow = composeRule.onNode(hasText(pureBlackLabel) and inDialog)
        pureBlackRow
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()

        pureBlackRow.performClick()
        composeRule.waitForIdle()
        pureBlackRow.assertIsOn()
        assertEquals(0, clickSounds)

        composeRule.onNode(isDialog()).captureRoboImage(
            "src/test/screenshots/expressive_checkbox_migration_dialog_dark.webp",
            roborazziOptions = screenshotOptions
        )
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun usbDialogCheckboxRowWrapsCleanlyAt200FontScale() {
        RuntimeEnvironment.setFontScale(2f)
        var measuredFontScale = 1f
        val device = UsbAccessState(
            deviceName = "/dev/bus/usb/001/002",
            label = "CH340 USB Serial",
            granted = false,
            transmitterType = TransmitterType.USB_SERIAL,
            productName = "CH340 USB Serial"
        )
        var confirmedRemember: Boolean? = null

        composeRule.setContent {
            measuredFontScale = LocalDensity.current.fontScale
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ExternalUsbPermissionDialog(
                    device = device,
                    onConfirmAuthorize = { confirmedRemember = it },
                    onDismissPrompt = {}
                )
            }
        }

        assertTrue("Expected real resource fontScale >= 2.0, got $measuredFontScale", measuredFontScale >= 2f)
        val inDialog = hasAnyAncestor(isDialog())
        val rememberNode = composeRule.onNode(hasText(app.getString(R.string.usb_permission_prompt_remember)) and inDialog)
        rememberNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()

        rememberNode.performClick()
        composeRule.waitForIdle()
        rememberNode.assertIsOn()

        composeRule.onNode(isDialog()).captureRoboImage(
            "src/test/screenshots/expressive_checkbox_usb_dialog_large_font.webp",
            roborazziOptions = screenshotOptions
        )

        composeRule.onNode(hasText(app.getString(R.string.usb_permission_prompt_confirm)) and inDialog)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(true, confirmedRemember)
    }
}
