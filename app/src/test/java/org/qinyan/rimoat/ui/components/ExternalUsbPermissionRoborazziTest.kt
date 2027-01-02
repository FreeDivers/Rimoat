package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.ExternalUsbPermissionMode
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.screens.SettingsScreen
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
@OptIn(ExperimentalRoborazziApi::class)
class ExternalUsbPermissionRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val screenshotErrors = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun captureDialog(name: String) {
        screenshotErrors.checkSucceeds {
            composeRule.onNode(isDialog()).captureRoboImage(
                "src/test/screenshots/$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    @Test
    fun lightDialogShowsDeviceProductNameSilenceClickSoundsAndFiresCallbacks() {
        val device = UsbAccessState(
            deviceName = "/dev/bus/usb/001/002",
            label = "CH340 USB Serial",
            granted = false,
            transmitterType = TransmitterType.USB_SERIAL,
            productName = "CH340 USB Serial"
        )
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        var confirmedRemember: Boolean? = null
        var dismissedRemember: Boolean? = null
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    if (showDialog) {
                        ExternalUsbPermissionDialog(
                            device = device,
                            onConfirmAuthorize = {
                                confirmedRemember = it
                                showDialog = false
                            },
                            onDismissPrompt = {
                                dismissedRemember = it
                                showDialog = false
                            }
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val dialogComposeView = findAndroidComposeView(ShadowDialog.getLatestDialog().window!!.decorView)
        assertFalse(checkNotNull(dialogComposeView).isSoundEffectsEnabled)

        val expectedDisplay = app.getString(
            R.string.usb_permission_device_with_product,
            app.getString(R.string.control_serial_ir),
            "CH340 USB Serial"
        )
        val expectedMessage = app.getString(R.string.usb_permission_prompt_message, expectedDisplay)
        assertFalse(expectedMessage.contains('\u00B7'))

        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember))
            .assertIsOff()
            .assertIsDisplayed()

        captureDialog("external_usb_permission_dialog_light")

        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember))
            .performClick()
            .assertIsOn()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_confirm))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(true, confirmedRemember)
        assertEquals(null, dismissedRemember)
        assertEquals(0, clickSounds)
    }

    private fun findAndroidComposeView(root: View): View? {
        if (root.javaClass.name.contains("AndroidComposeView")) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findAndroidComposeView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun darkDialogOmitsGenericProductNameAndRemembersExplicitNotNowChoice() {
        val device = UsbAccessState(
            deviceName = "/dev/bus/usb/001/003",
            label = app.getString(R.string.msg_usb_ir_device),
            granted = false,
            transmitterType = TransmitterType.USB_TIQIAA,
            productName = ""
        )
        var clickSounds = 0
        val sound = object : SoundEffect {
            override fun playClickSound() {
                clickSounds++
            }
        }
        var confirmedRemember: Boolean? = null
        var dismissedRemember: Boolean? = null
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    if (showDialog) {
                        ExternalUsbPermissionDialog(
                            device = device,
                            onConfirmAuthorize = {
                                confirmedRemember = it
                                showDialog = false
                            },
                            onDismissPrompt = {
                                dismissedRemember = it
                                showDialog = false
                            }
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val expectedMessage = app.getString(
            R.string.usb_permission_prompt_message,
            app.getString(R.string.control_tiqiaa)
        )
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        captureDialog("external_usb_permission_dialog_dark")

        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember))
            .performClick()
            .assertIsOn()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_cancel)).performClick()
        composeRule.waitForIdle()

        assertEquals(null, confirmedRemember)
        assertEquals(true, dismissedRemember)
        assertEquals(0, clickSounds)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun narrowLargeFontDialogKeepsScrollableMessageAndReachableButtons() {
        RuntimeEnvironment.setFontScale(2.0f)
        val device = UsbAccessState(
            deviceName = "/dev/bus/usb/001/004",
            label = "ElkSmart USB IR",
            granted = false,
            transmitterType = TransmitterType.USB_ELKSMART,
            productName = "ElkSmart USB IR"
        )
        var actualFontScale = 0f
        var confirmedRemember: Boolean? = null
        var showDialog by mutableStateOf(true)

        try {
            composeRule.setContent {
                actualFontScale = LocalDensity.current.fontScale
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    if (showDialog) {
                        ExternalUsbPermissionDialog(
                            device = device,
                            onConfirmAuthorize = {
                                confirmedRemember = it
                                showDialog = false
                            },
                            onDismissPrompt = { showDialog = false }
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            assertEquals(2.0f, app.resources.configuration.fontScale, 0f)
            assertEquals(2.0f, actualFontScale, 0f)

            composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_confirm)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_cancel)).assertIsDisplayed()

            captureDialog("external_usb_permission_dialog_narrow_200")

            composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_confirm)).performClick()
            composeRule.waitForIdle()
            assertEquals(false, confirmedRemember)
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun settingsChoiceShowsRememberedSuppressionAndCanSelectAllThreeModes() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app).apply {
            setExternalUsbPermissionMode(ExternalUsbPermissionMode.NEVER_ASK)
        }
        val vm = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(
                        viewModel = vm.settings,
                        onBack = {},
                        backupViewModel = vm.backup
                    )
                }
            }
            composeRule.waitForIdle()

            val channelTitle = app.getString(R.string.control_ir_channel)
            val sectionTitle = app.getString(R.string.settings_usb_permission_section)
            val title = app.getString(R.string.settings_usb_permission_mode)
            val askLabel = app.getString(R.string.settings_usb_permission_ask_every_time)
            val autoLabel = app.getString(R.string.settings_usb_permission_auto_request)
            val neverLabel = app.getString(R.string.settings_usb_permission_never_ask)

            // USB permission mode moves out of the top-level settings list into the transmitter sheet.
            composeRule.onNodeWithText(title).assertDoesNotExist()
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(channelTitle))
            composeRule.onNodeWithText(channelTitle).performClick()
            composeRule.waitForIdle()

            val sheet = isDialog()
            val sheetScroll = composeRule.onNode(hasScrollAction() and hasAnyAncestor(sheet))
            val row = composeRule.onNode(hasText(title) and hasAnyAncestor(sheet))
            val popup = isPopup()
            val askOption = composeRule.onNode(hasText(askLabel) and hasAnyAncestor(popup))
            val autoOption = composeRule.onNode(hasText(autoLabel) and hasAnyAncestor(popup))
            val neverOption = composeRule.onNode(hasText(neverLabel) and hasAnyAncestor(popup))

            sheetScroll.performScrollToNode(hasText(sectionTitle))
            composeRule.onNode(hasText(sectionTitle) and hasAnyAncestor(sheet)).assertIsDisplayed()
            sheetScroll.performScrollToNode(hasText(title))
            composeRule.onNode(hasText(title) and hasText(neverLabel) and hasAnyAncestor(sheet)).assertIsDisplayed()

            row.performClick()
            neverOption.assertIsSelected()
            askOption.assertIsNotSelected()
            autoOption.assertIsNotSelected()
            screenshotErrors.checkSucceeds {
                composeRule.onNode(popup).assertIsDisplayed().captureRoboImage(
                    "src/test/screenshots/external_usb_permission_settings_choices.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            askOption.performClick()
            composeRule.onNode(popup).assertDoesNotExist()
            composeRule.onNode(hasText(title) and hasText(askLabel) and hasAnyAncestor(sheet)).assertIsDisplayed()
            assertEquals(ExternalUsbPermissionMode.ASK_EVERY_TIME, themePreferences.externalUsbPermissionMode.value)
            screenshotErrors.checkSucceeds {
                composeRule.onNode(sheet).captureRoboImage(
                    "src/test/screenshots/external_usb_permission_settings_restored.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            row.performClick()
            askOption.assertIsSelected()
            autoOption.performClick()
            composeRule.onNode(popup).assertDoesNotExist()
            composeRule.onNode(hasText(title) and hasText(autoLabel) and hasAnyAncestor(sheet)).assertIsDisplayed()
            assertEquals(ExternalUsbPermissionMode.AUTO_REQUEST, themePreferences.externalUsbPermissionMode.value)

            row.performClick()
            autoOption.assertIsSelected()
            neverOption.performClick()
            composeRule.onNode(popup).assertDoesNotExist()
            composeRule.onNode(hasText(title) and hasText(neverLabel) and hasAnyAncestor(sheet)).assertIsDisplayed()
            assertEquals(ExternalUsbPermissionMode.NEVER_ASK, themePreferences.externalUsbPermissionMode.value)
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }
}
