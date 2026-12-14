package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ExternalUsbPermissionMode
import org.qinyan.rimoat.data.PortablePreferenceStore
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.SettingsViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class,
    shadows = [PermissionTestUsbManagerShadow::class]
)
class ExternalUsbPermissionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        Shadow.extract<PermissionTestUsbManagerShadow>(usbManager).reset()
    }

    @Test
    fun deviceFilteringMatchesOnlyUsbHostTransmittersAndExcludesAudioAndBuiltIn() {
        val tiqiaa = UsbAccessState("/dev/bus/usb/001/001", "Tiqiaa", granted = false, transmitterType = TransmitterType.USB_TIQIAA)
        val elksmart = UsbAccessState("/dev/bus/usb/001/002", "ElkSmart", granted = false, transmitterType = TransmitterType.USB_ELKSMART)
        val serial = UsbAccessState("/dev/bus/usb/001/003", "CH340", granted = false, transmitterType = TransmitterType.USB_SERIAL)
        val audio = UsbAccessState("/dev/audio", "Headset", granted = false, transmitterType = TransmitterType.AUDIO)
        val builtIn = UsbAccessState("/dev/ir", "Built-in", granted = false, transmitterType = TransmitterType.BUILT_IN)
        val mock = UsbAccessState("/dev/mock", "Mock", granted = false, transmitterType = TransmitterType.MOCK)

        assertTrue(isExternalUsbPermissionDevice(tiqiaa))
        assertTrue(isExternalUsbPermissionDevice(elksmart))
        assertTrue(isExternalUsbPermissionDevice(serial))
        assertFalse(isExternalUsbPermissionDevice(audio))
        assertFalse(isExternalUsbPermissionDevice(builtIn))
        assertFalse(isExternalUsbPermissionDevice(mock))

        val actionWithOnlyAudioAndBuiltIn = resolveExternalUsbPermissionAction(
            isResumed = true,
            usbDevices = listOf(audio, builtIn, mock),
            permissionMode = ExternalUsbPermissionMode.ASK_EVERY_TIME,
            handledDeviceNames = emptySet()
        )
        assertEquals(ExternalUsbPermissionAction.None, actionWithOnlyAudioAndBuiltIn)

        listOf(tiqiaa, elksmart, serial).forEach { supported ->
            val action = resolveExternalUsbPermissionAction(
                isResumed = true,
                usbDevices = listOf(audio, builtIn, supported),
                permissionMode = ExternalUsbPermissionMode.ASK_EVERY_TIME,
                handledDeviceNames = emptySet()
            )
            assertEquals(ExternalUsbPermissionAction.ShowPrompt(supported), action)
        }
    }

    @Test
    fun themePreferencesAndSettingsViewModelMapLegacyFlagsAndSaveAllModesLocally() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitterManager = IrTransmitterManager(app, scope)
        try {
            val stored = app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
            val prefs = ThemePreferences(app)
            val vm = SettingsViewModel(prefs, transmitterManager)

            assertEquals(ExternalUsbPermissionMode.ASK_EVERY_TIME, vm.externalUsbPermissionMode.value)

            val legacyModes = listOf(
                Triple(false, false, ExternalUsbPermissionMode.ASK_EVERY_TIME),
                Triple(true, false, ExternalUsbPermissionMode.AUTO_REQUEST),
                Triple(false, true, ExternalUsbPermissionMode.NEVER_ASK),
                Triple(true, true, ExternalUsbPermissionMode.AUTO_REQUEST)
            )
            for ((autoRequest, suppressPrompt, mode) in legacyModes) {
                stored.edit()
                    .putBoolean("auto_request_usb_permission", autoRequest)
                    .putBoolean("suppress_usb_permission_prompt", suppressPrompt)
                    .apply()
                composeRule.runOnIdle {
                    assertEquals(mode, prefs.externalUsbPermissionMode.value)
                    assertEquals(mode, vm.externalUsbPermissionMode.value)
                    assertEquals(mode, ThemePreferences(app).externalUsbPermissionMode.value)
                }
            }

            for ((autoRequest, suppressPrompt, mode) in legacyModes.dropLast(1)) {
                vm.setExternalUsbPermissionMode(mode)
                assertEquals(mode, prefs.externalUsbPermissionMode.value)
                assertEquals(mode, vm.externalUsbPermissionMode.value)
                assertEquals(autoRequest, stored.getBoolean("auto_request_usb_permission", false))
                assertEquals(suppressPrompt, stored.getBoolean("suppress_usb_permission_prompt", false))

                PortablePreferenceStore.write(app, PortablePreferences(dynamicColors = true, pureBlack = false))
                assertEquals(mode, ThemePreferences(app).externalUsbPermissionMode.value)
            }
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun foregroundConstraintDefersPromptUntilResumed() {
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.STARTED)
        val device = UsbAccessState("/dev/bus/usb/001/002", "Tiqiaa", granted = false, transmitterType = TransmitterType.USB_TIQIAA)
        val requested = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ExternalUsbPermissionHostContent(
                        usbDevices = listOf(device),
                        permissionMode = ExternalUsbPermissionMode.ASK_EVERY_TIME,
                        onRequestPermission = { name: String -> requested += name },
                        onSetPermissionMode = {}
                    ) {}
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()
        assertTrue(requested.isEmpty())

        composeRule.runOnIdle { lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()

        composeRule.runOnIdle { lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()
    }

    @Test
    fun rememberChoiceYesAndNoTransitionsAndReplugBehaviorWorkCorrectly() {
        val prefs = ThemePreferences(app)
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        val deviceA = UsbAccessState("/dev/bus/usb/001/001", "CH340", granted = false, transmitterType = TransmitterType.USB_SERIAL)
        var devices by mutableStateOf(listOf(deviceA))
        val requested = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    val mode by prefs.externalUsbPermissionMode.collectAsStateWithLifecycle()
                    ExternalUsbPermissionHostContent(
                        usbDevices = devices,
                        permissionMode = mode,
                        onRequestPermission = { name: String -> requested += name },
                        onSetPermissionMode = prefs::setExternalUsbPermissionMode
                    ) {}
                }
            }
        }
        composeRule.waitForIdle()

        // Unremembered choices apply to the current connection.
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(ExternalUsbPermissionMode.ASK_EVERY_TIME, prefs.externalUsbPermissionMode.value)
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()

        // Unplug and replug -> prompts again.
        devices = emptyList()
        composeRule.waitForIdle()
        devices = listOf(deviceA)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()

        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember)).performClick()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(ExternalUsbPermissionMode.NEVER_ASK, prefs.externalUsbPermissionMode.value)

        // Replug does not prompt while suppressed.
        devices = emptyList()
        composeRule.waitForIdle()
        devices = listOf(deviceA)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()

        devices = emptyList()
        composeRule.waitForIdle()
        prefs.setExternalUsbPermissionMode(ExternalUsbPermissionMode.ASK_EVERY_TIME)
        devices = listOf(deviceA)
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()

        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember)).performClick()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_confirm)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(deviceA.deviceName), requested)
        assertEquals(ExternalUsbPermissionMode.AUTO_REQUEST, prefs.externalUsbPermissionMode.value)
    }

    @Test
    fun backAndOutsideDismissIgnoreOnlyThisConnectionEvenWhenRememberIsChecked() {
        val prefs = ThemePreferences(app)
        val device = UsbAccessState("/dev/bus/usb/001/001", "CH340", granted = false, transmitterType = TransmitterType.USB_SERIAL)
        var devices by mutableStateOf(listOf(device))
        val requested = mutableListOf<String>()

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                val mode by prefs.externalUsbPermissionMode.collectAsStateWithLifecycle()
                ExternalUsbPermissionHostContent(
                    usbDevices = devices,
                    permissionMode = mode,
                    onRequestPermission = { requested += it },
                    onSetPermissionMode = prefs::setExternalUsbPermissionMode
                ) {}
            }
        }

        val title = composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title))
        val rememberChoice = composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_remember))
        val dismissActions: List<(ComponentDialog) -> Unit> = listOf(
            { it.onBackPressedDispatcher.onBackPressed() },
            { dialog ->
                val downTime = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(downTime, downTime, action, -1f, -1f, 0)
                    try {
                        assertTrue(dialog.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
            }
        )

        for (dismiss in dismissActions) {
            title.assertIsDisplayed()
            rememberChoice.performClick().assertIsOn()
            composeRule.runOnIdle { dismiss(ShadowDialog.getLatestDialog() as ComponentDialog) }

            title.assertDoesNotExist()
            assertTrue(requested.isEmpty())
            assertEquals(ExternalUsbPermissionMode.ASK_EVERY_TIME, prefs.externalUsbPermissionMode.value)
            val stored = app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
            assertFalse(stored.getBoolean("suppress_usb_permission_prompt", false))

            composeRule.runOnIdle { devices = emptyList() }
            composeRule.waitForIdle()
            composeRule.runOnIdle { devices = listOf(device) }
            title.assertIsDisplayed()
        }
    }

    @Test
    fun autoRequestPreventsInfiniteLoopOnSystemDenialAndResetsOnReplug() {
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        val device = UsbAccessState("/dev/bus/usb/001/005", "ElkSmart", granted = false, transmitterType = TransmitterType.USB_ELKSMART)
        var devices by mutableStateOf(listOf(device))
        val requested = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ExternalUsbPermissionHostContent(
                        usbDevices = devices,
                        permissionMode = ExternalUsbPermissionMode.AUTO_REQUEST,
                        onRequestPermission = { name: String ->
                            requested += name
                            devices = devices.map { state ->
                                if (state.deviceName == name) state.copy(pending = true) else state
                            }
                        },
                        onSetPermissionMode = {}
                    ) {}
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(device.deviceName), requested)

        // System dialog pauses Activity and user denies permission.
        composeRule.runOnIdle { lifecycleOwner.handleEvent(Lifecycle.Event.ON_PAUSE) }
        devices = listOf(device.copy(pending = false, denied = true))
        composeRule.runOnIdle { lifecycleOwner.handleEvent(Lifecycle.Event.ON_RESUME) }
        composeRule.waitForIdle()

        // Must not re-request or pop up dialog after denial.
        assertEquals(listOf(device.deviceName), requested)
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()

        // Unplug and replug resets denial & handled state -> auto-requests once again.
        devices = emptyList()
        composeRule.waitForIdle()
        devices = listOf(device.copy(pending = false, denied = false))
        composeRule.waitForIdle()
        assertEquals(listOf(device.deviceName, device.deviceName), requested)
    }

    @Test
    fun multipleUnauthorizedDevicesAreProcessedSequentiallyWithoutDropping() {
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        val devA = UsbAccessState("/dev/bus/usb/001/001", "Device A", granted = false, transmitterType = TransmitterType.USB_TIQIAA)
        val devB = UsbAccessState("/dev/bus/usb/001/002", "Device B", granted = false, transmitterType = TransmitterType.USB_ELKSMART)
        var devices by mutableStateOf(listOf(devB, devA))
        val requested = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ExternalUsbPermissionHostContent(
                        usbDevices = devices,
                        permissionMode = ExternalUsbPermissionMode.AUTO_REQUEST,
                        onRequestPermission = { name: String ->
                            requested += name
                            devices = devices.map { state ->
                                if (state.deviceName == name) state.copy(pending = true) else state
                            }
                        },
                        onSetPermissionMode = {}
                    ) {}
                }
            }
        }
        composeRule.waitForIdle()

        // Only devA (sorted first by deviceName) is requested while pending.
        assertEquals(listOf(devA.deviceName), requested)

        // Complete devA permission -> devB must be requested next.
        devices = listOf(
            devB,
            devA.copy(pending = false, granted = true)
        )
        composeRule.waitForIdle()
        assertEquals(listOf(devA.deviceName, devB.deviceName), requested)
    }

    @Test
    fun transmitterManagerRefreshHardwareRefreshesUsbPermissionController() = runBlocking {
        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val shadowUsb = Shadow.extract<PermissionTestUsbManagerShadow>(usbManager)
        val device = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
            ReflectionHelpers.setField(dev, "mName", "/dev/bus/usb/001/009")
            ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
            ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
            ReflectionHelpers.setField(dev, "mProductName", "Tiqiaa IR")
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrTransmitterManager(app, scope)
        try {
            // Observe usbDevices (as ExternalUsbPermissionHost does) so the controller is initialized.
            assertTrue(manager.usbDevices.value.isEmpty())
            manager.refreshHardware()
            assertTrue(manager.usbDevices.value.isEmpty())

            shadowUsb.devices[device.deviceName] = device
            shadowUsb.permissions[device.deviceName] = false
            manager.refreshHardware()

            assertEquals(1, manager.usbDevices.value.size)
            val state = manager.usbDevices.value.single()
            assertEquals("/dev/bus/usb/001/009", state.deviceName)
            assertEquals(TransmitterType.USB_TIQIAA, state.transmitterType)
            assertEquals("Tiqiaa IR", state.productName)
            assertFalse(state.granted)

            // Detaching clears state on refreshHardware().
            shadowUsb.devices.remove(device.deviceName)
            manager.refreshHardware()
            assertTrue(manager.usbDevices.value.isEmpty())
        } finally {
            manager.release()
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun rotationHostAndUsbPermissionHostDoNotStackDialogsSimultaneously() {
        val prefs = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(false)
        }
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        val device = UsbAccessState("/dev/bus/usb/001/003", "CH340", granted = false, transmitterType = TransmitterType.USB_SERIAL)
        var devices by mutableStateOf(listOf(device))
        var rotationVisible by mutableStateOf(false)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ExternalUsbPermissionHostContent(
                        usbDevices = devices,
                        permissionMode = ExternalUsbPermissionMode.ASK_EVERY_TIME,
                        onRequestPermission = {},
                        onSetPermissionMode = {},
                        externalPromptBlocking = rotationVisible
                    ) { usbBlocking ->
                        ScreenRotationHost(
                            themePreferences = prefs,
                            isTargetRotationScreen = true,
                            targetScreenKey = "remote:1",
                            isExternalIrConnected = true,
                            deferPrompt = usbBlocking,
                            onPromptVisibilityChanged = { rotationVisible = it }
                        ) {}
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // USB permission prompt appears first; rotation prompt must wait.
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertDoesNotExist()

        // Dismiss USB prompt -> rotation prompt now appears cleanly.
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_cancel)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.usb_permission_prompt_title)).assertDoesNotExist()
        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertIsDisplayed()
    }
}

private class FakeLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply { currentState = initialState }
    override val lifecycle: Lifecycle get() = registry
    fun handleEvent(event: Lifecycle.Event) {
        registry.handleLifecycleEvent(event)
    }
}

@Implements(UsbManager::class)
class PermissionTestUsbManagerShadow {
    val devices = linkedMapOf<String, UsbDevice>()
    val permissions = hashMapOf<String, Boolean>()
    val requested = mutableListOf<String>()

    fun reset() {
        devices.clear()
        permissions.clear()
        requested.clear()
    }

    @Implementation
    fun getDeviceList(): HashMap<String, UsbDevice> = HashMap(devices)

    @Implementation
    fun hasPermission(device: UsbDevice): Boolean = permissions[device.deviceName] == true

    @Implementation
    fun requestPermission(device: UsbDevice, pi: PendingIntent) {
        requested += device.deviceName
    }
}
