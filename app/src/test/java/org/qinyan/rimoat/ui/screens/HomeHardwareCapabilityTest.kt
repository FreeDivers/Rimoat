package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.hardware.ChannelChoice
import org.qinyan.rimoat.hardware.ControllerTestUsbManagerShadow
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.UsbPermissionController
import org.qinyan.rimoat.hardware.audio.AudioOutputState
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [FakeConsumerIrManager::class, ControllerTestUsbManagerShadow::class]
)
class HomeHardwareCapabilityTest {
    @get:Rule
    val strings = AppStringsResourceRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var shadowIr: FakeConsumerIrManager
    private lateinit var shadowUsb: ControllerTestUsbManagerShadow
    private lateinit var audioManager: AudioManager

    @Before
    fun setUp() {
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        shadowIr = Shadow.extract(consumerIr)
        shadowIr.hasEmitter = false

        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        shadowUsb = Shadow.extract(usbManager)
        shadowUsb.reset()

        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        shadowOf(audioManager).setOutputDevices(emptyList())
        app.getSharedPreferences("rimoat_transmitter", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        shadowIr.hasEmitter = false
        shadowUsb.reset()
        shadowOf(audioManager).setOutputDevices(emptyList())
    }

    private class FakeIrLearner(
        override val type: LearnerType,
        available: Boolean = true
    ) : IrLearner {
        private val _available = MutableStateFlow(available)
        override val isAvailable: StateFlow<Boolean> = _available
        override val state: StateFlow<LearningState> = MutableStateFlow(LearningState.Idle)
        override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> =
            Result.success(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560)))
        override fun cancel() {}
    }

    private fun fakeUsbDevice(
        deviceName: String,
        vendorId: Int,
        productId: Int,
        productName: String
    ): UsbDevice = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
        ReflectionHelpers.setField(dev, "mName", deviceName)
        ReflectionHelpers.setField(dev, "mVendorId", vendorId)
        ReflectionHelpers.setField(dev, "mProductId", productId)
        ReflectionHelpers.setField(dev, "mProductName", productName)
    }

    private fun fakeTiqiaa(name: String = "/dev/bus/usb/001/001"): UsbDevice =
        fakeUsbDevice(name, UsbDeviceFilter.TIQIAA_VID_SILABS, UsbDeviceFilter.TIQIAA_PID, "Tiqiaa IR")

    @Test
    fun checkingAndTransmitReceiveAreEvaluatedIndependently() {
        // Transmit still checking while receive is already ready: each row reflects its own check status.
        val txCheckingState = resolveHomeHardwareState(
            transmitterCheckComplete = false,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.MOCK,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = emptySet(),
            usbDevices = emptyList(),
            audioOutput = AudioOutputState(),
            serialSettings = SerialIrSettings(),
            serialSettingsLoaded = true,
            learnerCheckComplete = true,
            hasLearnerManager = true,
            learnerType = LearnerType.HUAWEI_OEM,
            isLearnerAvailable = true,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.Checking, txCheckingState.transmit)
        assertEquals(HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM), txCheckingState.receive)
        assertEquals(UiText.Resource(R.string.home_hardware_next_checking), txCheckingState.nextStep)
        assertNull(txCheckingState.action)

        // Transmit ready via built-in IR while receive is still checking.
        val rxCheckingState = resolveHomeHardwareState(
            transmitterCheckComplete = true,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.BUILT_IN,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = setOf(TransmitterType.BUILT_IN),
            usbDevices = emptyList(),
            audioOutput = AudioOutputState(),
            serialSettings = SerialIrSettings(),
            serialSettingsLoaded = true,
            learnerCheckComplete = false,
            hasLearnerManager = true,
            learnerType = LearnerType.NONE,
            isLearnerAvailable = false,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.Ready(TransmitterType.BUILT_IN), rxCheckingState.transmit)
        assertEquals(HomeReceiveCapability.Checking, rxCheckingState.receive)
        assertEquals(UiText.Resource(R.string.home_hardware_next_checking), rxCheckingState.nextStep)
        assertNull(rxCheckingState.action)

        // Transmit-only USB serial permission denied leaves receive as DemoNoHardware (not pending permission).
        val serialDeniedOnly = resolveHomeHardwareState(
            transmitterCheckComplete = true,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.MOCK,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = emptySet(),
            usbDevices = listOf(
                UsbAccessState(
                    deviceName = "/dev/bus/usb/001/009",
                    label = "CH340",
                    granted = false,
                    denied = true,
                    transmitterType = TransmitterType.USB_SERIAL
                )
            ),
            audioOutput = AudioOutputState(),
            serialSettings = SerialIrSettings(),
            serialSettingsLoaded = true,
            learnerCheckComplete = true,
            hasLearnerManager = true,
            learnerType = LearnerType.NONE,
            isLearnerAvailable = false,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.UsbPermissionDenied, serialDeniedOnly.transmit)
        assertEquals(HomeReceiveCapability.DemoNoHardware, serialDeniedOnly.receive)
        assertEquals(HomeHardwareActionTarget.OPEN_CHANNEL_SHEET, serialDeniedOnly.action?.target)

        // Built-in IR ready + USB receiver permission denied keeps transmit Ready and routes action to receiver dialog.
        val builtInPlusDeniedReceiver = resolveHomeHardwareState(
            transmitterCheckComplete = true,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.BUILT_IN,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = setOf(TransmitterType.BUILT_IN),
            usbDevices = listOf(
                UsbAccessState(
                    deviceName = "/dev/bus/usb/001/002",
                    label = "Tiqiaa",
                    granted = false,
                    denied = true,
                    transmitterType = TransmitterType.USB_TIQIAA
                )
            ),
            audioOutput = AudioOutputState(),
            serialSettings = SerialIrSettings(),
            serialSettingsLoaded = true,
            learnerCheckComplete = true,
            hasLearnerManager = true,
            learnerType = LearnerType.NONE,
            isLearnerAvailable = false,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.Ready(TransmitterType.BUILT_IN), builtInPlusDeniedReceiver.transmit)
        assertEquals(HomeReceiveCapability.UsbPermissionDenied, builtInPlusDeniedReceiver.receive)
        assertEquals(HomeHardwareActionTarget.OPEN_RECEIVER_DIALOG, builtInPlusDeniedReceiver.action?.target)
    }

    @Test
    fun fakeHardwareManagersCoverBuiltInOnlyReceiveOnlyBothNoHardwareHeadphonesDeniedAndHotPlug() = runBlocking {
        val tempDir = Files.createTempDirectory("home-hw-test-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = RemoteRepository(app, scope)
        repo.awaitLoaded()

        var builtInReceiver: IrLearner? = null
        var transmitterManager = IrTransmitterManager(app, scope)
        var learnerManager = IrLearnerManager(app, scope) { builtInReceiver }
        var viewModel = RemoteListViewModel(
            repository = repo,
            transmitterManager = transmitterManager,
            learnerManager = learnerManager
        )

        fun awaitState(predicate: (HomeHardwareState) -> Boolean): HomeHardwareState {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                val current = viewModel.homeHardwareState.value
                if (predicate(current)) return current
                Thread.sleep(10)
            }
            throw AssertionError("Timed out waiting for hardware state; current=${viewModel.homeHardwareState.value}")
        }

        val collector = scope.launch { viewModel.homeHardwareState.collect {} }
        try {
            // 1. No hardware -> both DemoNoHardware.
            transmitterManager.refreshHardware()
            learnerManager.scanUsbDevices()
            val noHw = awaitState {
                it.transmit == HomeTransmitCapability.DemoNoHardware &&
                    it.receive == HomeReceiveCapability.DemoNoHardware
            }
            assertEquals(UiText.Resource(R.string.home_hardware_next_no_hardware), noHw.nextStep)
            assertNull(noHw.action)

            // 2. Built-in transmit only -> Ready(BUILT_IN) + DemoNoHardware.
            shadowIr.hasEmitter = true
            transmitterManager.refreshHardware()
            val builtInOnly = awaitState {
                it.transmit == HomeTransmitCapability.Ready(TransmitterType.BUILT_IN) &&
                    it.receive == HomeReceiveCapability.DemoNoHardware
            }
            assertEquals(UiText.Resource(R.string.home_hardware_next_tx_only), builtInOnly.nextStep)
            assertNull(builtInOnly.action)

            // Ordinary headphones plugged in while built-in IR is ready must NOT degrade built-in IR.
            val wiredHeadset = AudioDeviceInfoBuilder.newBuilder()
                .setType(AudioDeviceInfo.TYPE_WIRED_HEADSET)
                .build()
            shadowOf(audioManager).setOutputDevices(listOf(wiredHeadset))
            transmitterManager.refreshHardware()
            val builtInWithHeadset = awaitState {
                transmitterManager.audioTransmitter.output.value.connection != null &&
                    it.transmit == HomeTransmitCapability.Ready(TransmitterType.BUILT_IN)
            }
            assertEquals(HomeReceiveCapability.DemoNoHardware, builtInWithHeadset.receive)

            // 3. Ordinary headphones on a device WITHOUT built-in IR -> AudioConfirmationRequired (never Ready).
            shadowIr.hasEmitter = false
            transmitterManager.refreshHardware()
            val headphonesOnly = awaitState {
                it.transmit == HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = false)
            }
            assertEquals(HomeReceiveCapability.DemoNoHardware, headphonesOnly.receive)
            assertEquals(UiText.Resource(R.string.home_hardware_next_audio_unconfirmed), headphonesOnly.nextStep)
            assertEquals(HomeHardwareActionTarget.OPEN_CHANNEL_SHEET, headphonesOnly.action?.target)

            // Unplugging headphones via ACTION_HEADSET_PLUG refreshes back to DemoNoHardware.
            shadowOf(audioManager).setOutputDevices(emptyList())
            app.sendBroadcast(Intent(Intent.ACTION_HEADSET_PLUG).putExtra("state", 0))
            awaitState { it.transmit == HomeTransmitCapability.DemoNoHardware }

            // 4. USB transceiver attached without permission -> denied -> reauthorized -> both ready -> detached.
            val tiqiaa = fakeTiqiaa()
            shadowUsb.devices[tiqiaa.deviceName] = tiqiaa
            shadowUsb.permissions[tiqiaa.deviceName] = false
            app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).setPackage(app.packageName))
            val pendingPerm = awaitState {
                it.transmit == HomeTransmitCapability.UsbPermissionRequired &&
                    it.receive == HomeReceiveCapability.UsbPermissionRequired
            }
            assertEquals(0, shadowUsb.requested.size)
            assertEquals(HomeHardwareActionTarget.OPEN_CHANNEL_SHEET, pendingPerm.action?.target)

            // Request permission once -> waiting state hides action button and prevents duplicate requests.
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            assertEquals(1, shadowUsb.requested.size)
            val waiting = awaitState {
                it.transmit == HomeTransmitCapability.WaitingUsbPermission &&
                    it.receive == HomeReceiveCapability.WaitingUsbPermission
            }
            assertNull(waiting.action)

            // System denies USB permission -> both transmit & receive report UsbPermissionDenied.
            app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
            val denied = awaitState {
                it.transmit == HomeTransmitCapability.UsbPermissionDenied &&
                    it.receive == HomeReceiveCapability.UsbPermissionDenied
            }
            assertEquals(UiText.Resource(R.string.home_hardware_next_usb_denied), denied.nextStep)
            assertEquals(
                UiText.Resource(R.string.home_hardware_action_reauthorize_usb),
                denied.action?.label
            )

            // Reauthorize and grant -> hot-plug refreshes BOTH transmit and receive to Ready.
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            assertEquals(2, shadowUsb.requested.size)
            shadowUsb.permissions[tiqiaa.deviceName] = true
            app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
            val bothReady = awaitState {
                it.transmit == HomeTransmitCapability.Ready(TransmitterType.USB_TIQIAA) &&
                    it.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
            }
            assertEquals(UiText.Resource(R.string.home_hardware_next_both_ready), bothReady.nextStep)
            assertNull(bothReady.action)

            // Unplug USB transceiver -> both refresh back to DemoNoHardware immediately.
            shadowUsb.devices.clear()
            shadowUsb.permissions.clear()
            app.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).setPackage(app.packageName))
            awaitState {
                it.transmit == HomeTransmitCapability.DemoNoHardware &&
                    it.receive == HomeReceiveCapability.DemoNoHardware
            }

            // 5. Receive-only hardware (built-in receiver without emitter) -> DemoNoHardware + Ready(HUAWEI_OEM).
            collector.cancel()
            transmitterManager.release()
            learnerManager.unregisterReceiver()

            builtInReceiver = FakeIrLearner(LearnerType.HUAWEI_OEM, available = true)
            transmitterManager = IrTransmitterManager(app, scope)
            learnerManager = IrLearnerManager(app, scope) { builtInReceiver }
            viewModel = RemoteListViewModel(
                repository = repo,
                transmitterManager = transmitterManager,
                learnerManager = learnerManager
            )
            val rxCollector = scope.launch { viewModel.homeHardwareState.collect {} }
            try {
                transmitterManager.refreshHardware()
                learnerManager.scanUsbDevices()
                val receiveOnly = awaitState {
                    it.transmit == HomeTransmitCapability.DemoNoHardware &&
                        it.receive == HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM)
                }
                assertEquals(UiText.Resource(R.string.home_hardware_next_rx_only), receiveOnly.nextStep)
                assertNull(receiveOnly.action)

                // Manual demo channel selection affects transmit independently while receive stays Ready.
                transmitterManager.setChannelChoice(ChannelChoice.Demo)
                val manualDemoTx = awaitState {
                    it.transmit == HomeTransmitCapability.DemoSelected &&
                        it.receive == HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM)
                }
                assertEquals(HomeHardwareActionTarget.OPEN_CHANNEL_SHEET, manualDemoTx.action?.target)
            } finally {
                rxCollector.cancel()
            }
        } finally {
            collector.cancel()
            transmitterManager.release()
            learnerManager.unregisterReceiver()
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo.close()
            tempDir.deleteRecursively()
        }
    }
}
