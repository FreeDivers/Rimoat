package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import kotlinx.coroutines.CompletableDeferred
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.junit.Assert.assertSame
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.serial.SerialDeviceOption
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class, ExperimentalMaterial3Api::class)
class SerialIrSettingsRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val composeRule = createComposeRule()

    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Test
    fun channelSheetOpensSettingsAndRemainsAvailableAfterCancel() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val job = SupervisorJob()
        val manager = IrTransmitterManager(app, CoroutineScope(job + Dispatchers.Default))
        try {
            composeRule.waitUntil(10_000) { manager.serialSettingsLoaded.value }
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    TransmitterSelectionBottomSheet(
                        manager, rememberModalBottomSheetState(skipPartiallyExpanded = true), {}
                    )
                }
            }
            val settings = composeRule.onNodeWithText(app.getString(R.string.control_serial_config))
            settings.assertIsDisplayed()
            capture("serial_channel_before")
            val unavailable = composeRule.onNode(hasStateDescription(app.getString(R.string.control_collapsed)))
            unavailable.performClick()
            val expanded = composeRule.onNode(hasStateDescription(app.getString(R.string.control_expanded)))
            expanded.assertIsDisplayed()
            val footer = settings.fetchSemanticsNode().boundsInRoot.center.y
            composeRule.mainClock.autoAdvance = false
            try {
                expanded.performClick()
                repeat(18) {
                    composeRule.mainClock.advanceTimeByFrame()
                    assertEquals(footer, settings.fetchSemanticsNode().boundsInRoot.center.y, 2f)
                }
            } finally {
                composeRule.mainClock.autoAdvance = true
            }
            unavailable.assertIsDisplayed()
            settings.assertIsDisplayed()
            capture("serial_channel_collapsed")
            settings.performClick()
            composeRule.onNodeWithText(SerialIrModule.UNCONFIGURED.label).assertIsSelected()
            composeRule.onNodeWithText(SerialIrModule.YS_IRTM.label).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.control_cancel)).performClick()
            settings.assertIsDisplayed().performClick()
            composeRule.onNodeWithText(SerialIrModule.UNCONFIGURED.label).assertIsSelected()
            composeRule.onNodeWithText(app.getString(R.string.control_cancel)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.control_ir_channel)).assertIsDisplayed()
        } finally {
            manager.release()
            runBlocking { job.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun selectingModuleExpandsTheCenteredDialogWithoutResizingTheWindow() {
        assertCenteredExpansion(wide = false)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w900dp-h560dp-land-mdpi")
    fun wideDialogExpandsParametersBesideTheModuleList() {
        assertCenteredExpansion(wide = true)
    }

    private fun assertCenteredExpansion(wide: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        var screenIsWide = false
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                screenIsWide = rememberWideLayout()
                SerialIrSettingsForm(SerialIrSettings(), emptyList(), {}, { _, _ -> Result.success(Unit) }, {})
            }
        }
        val dialog = composeRule.onNode(isDialog())
        val title = composeRule.onNodeWithText(app.getString(R.string.control_serial_config))
        val cancel = composeRule.onNodeWithText(app.getString(R.string.control_cancel))
        val save = composeRule.onNodeWithText(app.getString(R.string.control_save))
        val parameters = composeRule.onNodeWithText(app.getString(R.string.control_serial_parameters))
        val unconfigured = composeRule.onNodeWithText(SerialIrModule.UNCONFIGURED.label)
        val lastModule = composeRule.onNodeWithText(SerialIrModule.IR_TOY.label)
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
        val saveBounds = save.fetchSemanticsNode().boundsInRoot
        val dialogCenter = dialog.fetchSemanticsNode().boundsInRoot.center.y
        // The Material surface uses equal padding above the title and below the buttons.
        assertEquals(dialogCenter, (titleBounds.top + cancelBounds.bottom) / 2, 2f)
        assertEquals(wide, screenIsWide)
        val window = ShadowDialog.getLatestDialog().window!!
        val windowHeight = window.decorView.height
        val windowWidth = window.decorView.width
        if (wide) assertTrue("The collapsed surface should wrap the module list", titleBounds.top > 24f)
        unconfigured.assertIsSelected()
        parameters.assertDoesNotExist()
        capture(if (wide) "serial_module_wide_unconfigured" else "serial_module_unconfigured")

        for (option in listOf(SerialIrModule.YS_IRTM, SerialIrModule.IR_TOY)) {
            val module = composeRule.onNodeWithText(option.label)
            val listOffset = lastModule.fetchSemanticsNode().boundsInRoot.top - titleBounds.top
            val footerPositions = mutableListOf(cancelBounds.center.y)
            val expectsVerticalGrowth = !wide || option == SerialIrModule.YS_IRTM
            val parametersText = app.getString(R.string.control_serial_parameters)
            composeRule.mainClock.autoAdvance = false
            try {
                module.performTouchInput { click() }
                composeRule.mainClock.advanceTimeUntil(2_000) {
                    val titleTop = title.fetchSemanticsNode().boundsInRoot.top
                    val lastModuleTop = lastModule.fetchSemanticsNode().boundsInRoot.top
                    assertEquals("The module list follows the title", listOffset, lastModuleTop - titleTop, 1f)
                    assertEquals(windowHeight, window.decorView.height)
                    assertEquals(windowWidth, window.decorView.width)
                    val currentCancelBounds = cancel.fetchSemanticsNode().boundsInRoot
                    val footer = currentCancelBounds.center.y
                    assertEquals(dialogCenter, (titleTop + currentCancelBounds.bottom) / 2, 2f)
                    assertEquals(saveBounds.center.y - cancelBounds.center.y,
                        save.fetchSemanticsNode().boundsInRoot.center.y - footer, 1f)
                    assertTrue("The footer should not jump upwards", footer >= footerPositions.last() - 0.5f)
                    footerPositions.add(footer)
                    val growthSatisfied = if (expectsVerticalGrowth) {
                        footer > footerPositions.first()
                    } else {
                        composeRule.onAllNodesWithText(parametersText).fetchSemanticsNodes().isNotEmpty()
                    }
                    growthSatisfied && footerPositions.takeLast(5).distinct().size == 1
                }
            } finally {
                composeRule.mainClock.autoAdvance = true
            }
            module.assertIsSelected()
            if (expectsVerticalGrowth) {
                assertTrue("The footer should pass through intermediate positions", footerPositions.distinct().size > 2)
            }
            assertEquals(cancel.fetchSemanticsNode().boundsInRoot.center.y, footerPositions.last(), 1f)
            parameters.assertIsDisplayed()
            val parameterBounds = parameters.fetchSemanticsNode().boundsInRoot
            val lastModuleBounds = lastModule.fetchSemanticsNode().boundsInRoot
            if (wide) {
                val left = composeRule.onNodeWithTag("two_pane_primary").fetchSemanticsNode().boundsInRoot
                val right = composeRule.onNodeWithTag("two_pane_secondary").fetchSemanticsNode().boundsInRoot
                assertEquals(left.top, right.top, 1f)
                assertTrue("Parameters expand in the right pane", parameterBounds.left > lastModuleBounds.right)
            } else {
                assertTrue("Parameters expand below the last module", parameterBounds.top > lastModuleBounds.bottom)
            }
            cancel.assertIsDisplayed()
            save.assertIsDisplayed().assertIsEnabled()

            if (option == SerialIrModule.YS_IRTM) {
                if (!wide) capture("serial_module_expanded")
                field(R.string.control_baud_rate).performScrollTo().assertIsDisplayed()
                field(R.string.control_module_address).performScrollTo().assertIsDisplayed()
                capture(if (wide) "serial_module_wide_ys" else "serial_module_configured")
            } else {
                field(R.string.control_baud_rate).assertDoesNotExist()
                field(R.string.control_module_address).assertDoesNotExist()
                capture(if (wide) "serial_module_wide_usb" else "serial_module_ir_toy")
            }

            unconfigured.performScrollTo().performTouchInput { click() }
            unconfigured.assertIsSelected()
            parameters.assertDoesNotExist()
            assertEquals(titleBounds, title.fetchSemanticsNode().boundsInRoot)
            assertEquals(cancelBounds, cancel.fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test
    fun systemBarInsetsDoNotResizeOrMoveTheOpenForm() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val showing = mutableStateOf(true)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                if (showing.value) SerialIrSettingsForm(
                    saved = SerialIrSettings(), devices = emptyList(), onRequestPermission = {},
                    onSave = { _, _ -> Result.success(Unit) }, onDismiss = { showing.value = false }
                )
            }
        }
        val title = composeRule.onNodeWithText(app.getString(R.string.control_serial_config))
        title.assertIsDisplayed()
        val window = ShadowDialog.getLatestDialog().window!!
        fun dispatchBars(top: Int, bottom: Int) {
            composeRule.runOnUiThread {
                window.decorView.dispatchApplyWindowInsets(
                    WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(), Insets.of(0, top, 0, bottom))
                        .setVisible(WindowInsets.Type.systemBars(), true).build()
                )
            }
            composeRule.waitForIdle()
        }
        dispatchBars(0, 0)
        val initialTitle = title.fetchSemanticsNode().boundsInRoot
        val initialDialog = composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        capture("serial_dialog_open")

        // System bars can arrive after the dialog's first layout during its entrance animation.
        dispatchBars(24, 48)
        assertEquals("System bars must not shift the title", initialTitle, title.fetchSemanticsNode().boundsInRoot)
        assertEquals("System bars must not resize the dialog", initialDialog,
            composeRule.onNode(isDialog()).fetchSemanticsNode().boundsInRoot)
        capture("serial_dialog_insets")
        val footerBottom = composeRule.onNodeWithText(app.getString(R.string.control_cancel))
            .fetchSemanticsNode().boundsInRoot.bottom
        composeRule.onNode(isDialog()).performTouchInput {
            click(Offset(center.x, footerBottom - initialDialog.top + 48f))
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun configuredFormRemainsScrollableAndSavesAtLargeFontSize() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val showing = mutableStateOf(true)
        var saved: SerialIrSettings? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                if (showing.value) SerialIrSettingsForm(
                    saved = SerialIrSettings(module = SerialIrModule.YS_IRTM), devices = emptyList(),
                    onRequestPermission = {}, onSave = { settings, _ -> saved = settings; Result.success(Unit) },
                    onDismiss = { showing.value = false }
                )
            }
        }
        composeRule.onNodeWithText(SerialIrModule.YS_IRTM.label).assertIsSelected()
        assertEquals(2f, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        composeRule.onNodeWithText(app.getString(R.string.control_cancel)).assertIsDisplayed().assertIsEnabled()
        val port = composeRule.onNode(hasText(app.getString(R.string.control_port_index)) and hasSetTextAction())
        port.performScrollTo().performTextReplacement("1")
        composeRule.onNodeWithText(SerialIrModule.IR_TOY.label).performScrollTo().performClick()
        composeRule.onNodeWithText(SerialIrModule.IR_TOY.label).assertIsSelected()
        composeRule.onNode(hasText(app.getString(R.string.control_baud_rate))).assertDoesNotExist()
        capture("serial_dialog_large_font")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertNotNull(saved)
            assertEquals(SerialIrModule.IR_TOY, saved!!.module)
            assertEquals(1, saved!!.portIndex)
            assertEquals(115200, saved!!.baudRate)
            assertTrue(!showing.value)
        }
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun deviceSelectorPicksUsbSerialAndRequestsPermissionWhenUngranted() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val device = SerialDeviceOption(
            deviceName = "/dev/bus/usb/001/002",
            label = "CH340 USB Serial",
            vendorId = 0x1A86,
            productId = 0x7523,
            portCount = 2,
            granted = false,
            serialNumber = "SN001",
            connectionId = "conn-1"
        )
        var requestedDevice: String? = null
        var savedConnection: String? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SerialIrSettingsForm(
                    saved = SerialIrSettings(module = SerialIrModule.YS_IRTM),
                    devices = listOf(device),
                    onRequestPermission = { requestedDevice = it },
                    onSave = { _, connectionId -> savedConnection = connectionId; Result.success(Unit) },
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText(app.getString(R.string.control_select_serial)).performScrollTo().assertIsDisplayed()
        capture("serial_dialog_selector_before")
        composeRule.onNodeWithText(app.getString(R.string.control_select_serial)).performClick()
        composeRule.onNodeWithText("CH340 USB Serial").assertIsDisplayed().performClick()
        composeRule.onNodeWithText(app.getString(R.string.control_authorize_usb)).performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals("/dev/bus/usb/001/002", requestedDevice) }
        capture("serial_dialog_configured_portrait")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.runOnIdle { assertEquals("conn-1", savedConnection) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun invalidAddressAndSaveFailureRenderResourceMessagesWithoutRawExceptionText() {
        RuntimeEnvironment.setFontScale(1f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SerialIrSettingsForm(
                    saved = SerialIrSettings(module = SerialIrModule.YS_IRTM, portIndex = 0, baudRate = 9600, moduleAddress = 0xA1),
                    devices = emptyList(),
                    onRequestPermission = {},
                    onSave = { _, _ -> Result.failure(java.io.IOException("ENOSPC disk full")) },
                    onDismiss = {}
                )
            }
        }
        val addressField = composeRule.onNode(
            hasText(app.getString(R.string.control_module_address)) and hasSetTextAction()
        )
        addressField.performScrollTo().assertIsDisplayed()
        capture("serial_dialog_address_before")
        addressField.performTextReplacement("FA")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.waitForIdle()
        assertFieldError(R.string.control_module_address, R.string.msg_module_address_range)
        capture("serial_dialog_address_invalid")

        addressField.performScrollTo().performTextReplacement("A1")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.error_storage_full)).performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNode(hasText("ENOSPC disk full", substring = true)).assertDoesNotExist()
        capture("serial_dialog_error_state")
    }
    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun loadedSettingsKeepTheSameWindowAndInitializeThePersistedDraft() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val loaded = mutableStateOf(false)
        val persisted = mutableStateOf(SerialIrSettings())
        var saved: SerialIrSettings? = null
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SerialIrSettingsForm(persisted.value, emptyList(), {},
                    onSave = { config, _ -> saved = config; Result.success(Unit) }, onDismiss = {},
                    loaded = loaded.value)
            }
        }
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.control_save)).assertDoesNotExist()
        val dialog = ShadowDialog.getLatestDialog()
        val window = dialog.window
        composeRule.runOnIdle {
            persisted.value = SerialIrSettings(module = SerialIrModule.YS_IRTM, baudRate = 19200, portIndex = 2)
            loaded.value = true
        }
        composeRule.waitForIdle()
        assertSame(dialog, ShadowDialog.getLatestDialog())
        assertSame(window, ShadowDialog.getLatestDialog().window)
        assertTrue(dialog.isShowing)
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertDoesNotExist()
        composeRule.onNodeWithText(SerialIrModule.YS_IRTM.label).assertIsSelected()
        field(R.string.control_baud_rate).performScrollTo().assertTextContains("19200")
        field(R.string.control_port_index).performScrollTo().assertTextContains("2")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.runOnIdle { assertEquals(persisted.value, saved) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun portAndBaudErrorsBelongToTheirInputsAndClearAfterEditing() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        var saves = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SerialIrSettingsForm(SerialIrSettings(module = SerialIrModule.YS_IRTM), emptyList(), {},
                    onSave = { _, _ -> saves++; Result.success(Unit) }, onDismiss = {})
            }
        }
        data class InvalidInput(val label: Int, val invalid: String, val message: Int, val valid: String)
        for ((label, invalid, message, valid) in listOf(
            InvalidInput(R.string.control_port_index, "x", R.string.control_invalid_port, "0"),
            InvalidInput(R.string.control_port_index, "32", R.string.msg_serial_port_range, "1"),
            InvalidInput(R.string.control_baud_rate, "x", R.string.control_invalid_baud, "9600"),
            InvalidInput(R.string.control_baud_rate, "115200", R.string.msg_serial_baud_rates, "19200")
        )) {
            field(label).performScrollTo().performTextReplacement(invalid)
            composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
            assertFieldError(label, message)
            assertEquals(0, saves)
            field(label).performTextReplacement(valid)
            field(label).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        }
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.runOnIdle { assertEquals(1, saves) }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun darkSelectorAndErrors() = selectorAndError("dark", dark = true)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun amoledSelectorAndErrorsAtLargeFont() = selectorAndError("amoled_large", dark = true, black = true, fontScale = 2f)

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun dynamicLightSelectorAndErrors() = selectorAndError("dynamic_light", dynamic = true)
    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun dynamicDarkSelectorAndErrors() = selectorAndError("dynamic_dark", dark = true, dynamic = true)

    private fun selectorAndError(name: String, dark: Boolean = false, black: Boolean = false,
        dynamic: Boolean = false, fontScale: Float = 1f) {
        RuntimeEnvironment.setFontScale(fontScale)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val device = SerialDeviceOption(deviceName = "/dev/bus/usb/001/002", label = "USB Serial",
            vendorId = 123, productId = 456, portCount = 2, granted = true, serialNumber = null, connectionId = "test-connection")
        val saveResult = CompletableDeferred<Result<Unit>>()
        var saves = 0
        composeRule.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                SerialIrSettingsForm(SerialIrSettings(module = SerialIrModule.YS_IRTM), listOf(device), {},
                    onSave = { _, connection ->
                        assertEquals(device.connectionId, connection)
                        saves++
                        saveResult.await()
                    }, onDismiss = {})
            }
        }
        composeRule.waitForIdle()
        assertEquals(fontScale, ShadowDialog.getLatestDialog().context.resources.configuration.fontScale, 0f)
        composeRule.onNodeWithText(app.getString(R.string.control_select_serial)).performScrollTo().performClick()
        composeRule.onNodeWithText(device.label).performClick()
        composeRule.onNodeWithText(device.label).performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, device.label))
        capture("serial_selector_${name}_selected")
        field(R.string.control_module_address).performScrollTo().performTextReplacement("FA")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).assertIsDisplayed().performClick()
        assertFieldError(R.string.control_module_address, R.string.msg_module_address_range)
        capture("serial_selector_${name}_invalid")
        field(R.string.control_module_address).performTextReplacement("A1")
        composeRule.onNodeWithText(app.getString(R.string.control_save)).performClick()
        composeRule.onNodeWithText(app.getString(R.string.control_saving)).assertIsNotEnabled()
        composeRule.onNodeWithText(app.getString(R.string.control_cancel)).assertIsNotEnabled()
        composeRule.onNodeWithText(device.label).performScrollTo().assertIsNotEnabled()
        composeRule.runOnIdle {
            assertEquals(1, saves)
            saveResult.complete(Result.failure(java.io.IOException("ENOSPC")))
        }
        composeRule.onNodeWithText(app.getString(R.string.error_storage_full)).performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithText(app.getString(R.string.control_save)).assertIsEnabled()
    }

    private fun field(label: Int) = composeRule.onNode(
        hasText(RuntimeEnvironment.getApplication().getString(label)) and hasSetTextAction()
    )

    private fun assertFieldError(label: Int, message: Int) {
        field(label).performScrollTo().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule.onNode(hasText(RuntimeEnvironment.getApplication().getString(message)) and
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    private fun capture(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onNode(isDialog()).captureRoboImage("src/test/screenshots/$name.webp", roborazziOptions = options)
        }
    }

}
