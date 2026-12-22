package org.qinyan.rimoat

import android.app.Application
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.ui.screens.ControlDisabledLearningFeedback
import org.qinyan.rimoat.ui.screens.rememberControlLearningUnavailableFeedback
import org.qinyan.rimoat.ui.screens.ControlReceiveCapability
import org.qinyan.rimoat.ui.screens.isLearningHardwareReady
import org.qinyan.rimoat.ui.screens.resolveControlReceiveCapability
import org.qinyan.rimoat.ui.screens.unavailableReasonRes
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN", application = Application::class)
class ControlLearningCapabilityAndRepeatTest {
    @get:Rule
    val strings = AppStringsResourceRule()

    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    @Test
    fun resolveControlReceiveCapabilityCoversAllHardwareAndPermissionStates() {
        assertEquals(
            ControlReceiveCapability.Unmanaged,
            resolveControlReceiveCapability(
                hasLearnerManager = false,
                hasTransmitterManager = false,
                learnerCheckComplete = false,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.Unavailable,
                availableTransmitterTypes = emptySet(),
                usbDevices = emptyList(),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )
        assertTrue(ControlReceiveCapability.Unmanaged.isLearningHardwareReady)
        assertNull(ControlReceiveCapability.Unmanaged.unavailableReasonRes())

        // Checking state
        assertEquals(
            ControlReceiveCapability.Checking,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = true,
                learnerCheckComplete = false,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.Checking,
                availableTransmitterTypes = emptySet(),
                usbDevices = emptyList(),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )

        // USB Serial (IR Toy / YS-IRTM) ready
        val irToySettings = SerialIrSettings(
            module = SerialIrModule.IR_TOY,
            vendorId = 0x04D8,
            productId = 0xFD08,
            baudRate = 115200
        )
        val serialReady = resolveControlReceiveCapability(
            hasLearnerManager = true,
            hasTransmitterManager = true,
            learnerCheckComplete = true,
            learnerType = LearnerType.USB_SERIAL,
            isLearnerAvailable = true,
            learnerForceMock = false,
            learnerHardwareState = LearnerHardwareState.Ready(LearnerType.USB_SERIAL),
            availableTransmitterTypes = setOf(TransmitterType.USB_SERIAL),
            usbDevices = listOf(
                UsbAccessState("/dev/bus/usb/001/001", "IR Toy", granted = true, transmitterType = TransmitterType.USB_SERIAL)
            ),
            serialSettings = irToySettings,
            serialSettingsLoaded = true
        )
        assertEquals(ControlReceiveCapability.Ready(LearnerType.USB_SERIAL), serialReady)
        assertTrue(serialReady.isLearningHardwareReady)

        // USB permission states: Waiting / Required / Denied
        assertEquals(
            ControlReceiveCapability.WaitingUsbPermission,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = true,
                learnerCheckComplete = true,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.AwaitingUsbPermission(LearnerType.USB_TIQIAA, "/dev/bus/usb/001/002"),
                availableTransmitterTypes = emptySet(),
                usbDevices = listOf(
                    UsbAccessState("/dev/bus/usb/001/002", "Tiqiaa", granted = false, pending = true, transmitterType = TransmitterType.USB_TIQIAA)
                ),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )
        assertEquals(
            ControlReceiveCapability.UsbPermissionDenied,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = true,
                learnerCheckComplete = true,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.Unavailable,
                availableTransmitterTypes = emptySet(),
                usbDevices = listOf(
                    UsbAccessState("/dev/bus/usb/001/002", "Tiqiaa", granted = false, denied = true, transmitterType = TransmitterType.USB_TIQIAA)
                ),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )
        assertEquals(
            ControlReceiveCapability.UsbPermissionRequired,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = false,
                learnerCheckComplete = true,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.AwaitingUsbPermission(LearnerType.USB_SERIAL, "/dev/bus/usb/001/003"),
                availableTransmitterTypes = emptySet(),
                usbDevices = emptyList(),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = false
            )
        )

        // Demo selected vs Demo no hardware
        assertEquals(
            ControlReceiveCapability.DemoSelected,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = true,
                learnerCheckComplete = true,
                learnerType = LearnerType.MOCK,
                isLearnerAvailable = true,
                learnerForceMock = true,
                learnerHardwareState = LearnerHardwareState.Simulated,
                availableTransmitterTypes = emptySet(),
                usbDevices = emptyList(),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )
        assertEquals(
            ControlReceiveCapability.DemoNoHardware,
            resolveControlReceiveCapability(
                hasLearnerManager = true,
                hasTransmitterManager = true,
                learnerCheckComplete = true,
                learnerType = LearnerType.NONE,
                isLearnerAvailable = false,
                learnerForceMock = false,
                learnerHardwareState = LearnerHardwareState.Unavailable,
                availableTransmitterTypes = setOf(TransmitterType.BUILT_IN),
                usbDevices = emptyList(),
                serialSettings = SerialIrSettings(),
                serialSettingsLoaded = true
            )
        )

        val expectedReasons = mapOf(
            ControlReceiveCapability.DemoNoHardware to R.string.home_learn_unavailable_no_receiver,
            ControlReceiveCapability.UsbPermissionRequired to R.string.home_learn_unavailable_usb_permission_required,
            ControlReceiveCapability.WaitingUsbPermission to R.string.home_learn_unavailable_usb_waiting,
            ControlReceiveCapability.UsbPermissionDenied to R.string.home_learn_unavailable_usb_permission_denied,
            ControlReceiveCapability.DemoSelected to R.string.home_learn_unavailable_demo_mode,
            ControlReceiveCapability.Checking to R.string.home_learn_unavailable_checking
        )
        expectedReasons.forEach { (capability, resId) ->
            assertFalse(capability.isLearningHardwareReady)
            assertEquals(resId, capability.unavailableReasonRes())
            assertTrue(app.getString(resId).isNotBlank())
        }
    }

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun firstLearningTapExplainsReasonOnceAndIgnoresInactiveOrReadyState() = runComposeUiTest {
        val host = SnackbarHostState()
        val active = mutableStateOf(false)
        val receive = mutableStateOf<ControlReceiveCapability>(ControlReceiveCapability.DemoNoHardware)
        lateinit var feedback: ControlDisabledLearningFeedback
        setContent {
            feedback = rememberControlLearningUnavailableFeedback(receive.value, host, active.value)
        }
        runOnIdle {
            assertFalse(feedback.onDisabledTap())
            assertFalse(feedback.onShowReasonNow())
            active.value = true
        }
        runOnIdle {
            assertNull(host.currentSnackbarData)
            assertTrue(feedback.onDisabledTap())
        }
        val first = runOnIdle { checkNotNull(host.currentSnackbarData) }
        assertEquals(app.getString(R.string.home_learn_unavailable_no_receiver), first.visuals.message)
        runOnIdle {
            assertTrue(feedback.onDisabledTap())
            assertTrue(feedback.onShowReasonNow())
        }
        runOnIdle {
            assertTrue(first === host.currentSnackbarData)
            receive.value = ControlReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        runOnIdle {
            assertNull(host.currentSnackbarData)
            assertFalse(feedback.onDisabledTap())
            assertFalse(feedback.onShowReasonNow())
        }
    }

    @Test
    fun repeatButtonKeepsRc5TogglePhaseConstantWhileDistinctPressesAlternate() = runBlocking {
        val rc5 = IrProtocolEncoder.encodeRc5(address = 0, command = 16)
        val volUp = RemoteButton(
            id = "vol_up",
            label = "音量+",
            key = ButtonKey.VOLUME_UP,
            signalType = SignalType.RAW,
            frequencyHz = rc5.primary.frequencyHz,
            rawPattern = rc5.primary.patternMicros.toList(),
            alternateFrequencyHz = rc5.alternate.frequencyHz,
            alternateRawPattern = rc5.alternate.patternMicros.toList(),
            isLearned = true
        )
        val profile = RemoteProfile(
            id = "rc5_tv",
            name = "Philips TV",
            category = DeviceCategory.TV,
            buttons = listOf(volUp)
        )
        val sent = mutableListOf<IrSignal.Raw>()
        val executor = RemoteCommandExecutor(
            readProfile = { id -> profile.takeIf { it.id == id } },
            commitSettings = { _, _ -> },
            encoder = null,
            route = { TransmitterType.BUILT_IN },
            transmit = { signals, _, _, before ->
                before()
                sent += signals.filterIsInstance<IrSignal.Raw>()
                TransmissionReceipt(simulated = false)
            }
        )
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = profile.id,
            initialProfile = profile,
            commandExecutor = executor
        ).also { store.put("vm", it) }

        try {
            // Initial press sends phase 0; repeats keep phase 0; next distinct press flips to phase 1.
            vm.sendButton(volUp)
            awaitCondition { sent.size == 1 && !vm.isTransmitting.value }

            vm.repeatButton(volUp)
            awaitCondition { sent.size == 2 && !vm.isTransmitting.value }

            vm.repeatButton(volUp)
            awaitCondition { sent.size == 3 && !vm.isTransmitting.value }

            vm.sendButton(volUp)
            awaitCondition { sent.size == 4 && !vm.isTransmitting.value }

            assertTrue(sent[0].patternMicros.contentEquals(sent[1].patternMicros))
            assertTrue(sent[0].patternMicros.contentEquals(sent[2].patternMicros))
            assertFalse(sent[0].patternMicros.contentEquals(sent[3].patternMicros))
        } finally {
            store.clear()
        }
    }

    @Test
    fun viewModelReceiveCapabilityUpdatesWhenReceiverAttaches() = runBlocking {
        val learner = IrLearnerManager(context = null)
        val store = ViewModelStore()
        val vm = RemoteControlViewModel(
            remoteId = "tv_hw",
            learnerManager = learner,
            initialProfile = RemoteProfile("tv_hw", "TV", category = DeviceCategory.TV)
        ).also { store.put("vm", it) }

        try {
            assertEquals(ControlReceiveCapability.DemoNoHardware, vm.receiveCapability.value)
            assertFalse(vm.receiveCapability.value.isLearningHardwareReady)

            learner.attachTestReceiver(
                IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560), CaptureSource.HARDWARE)
            )
            withTimeout(5_000L) {
                while (vm.receiveCapability.value != ControlReceiveCapability.Ready(LearnerType.USB_TIQIAA)) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    withContext(Dispatchers.Default) { delay(10) }
                }
            }
            assertTrue(vm.receiveCapability.value.isLearningHardwareReady)
        } finally {
            learner.cancel()
            store.clear()
        }
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
