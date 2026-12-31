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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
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
import org.junit.Assert.assertFalse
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
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.R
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
        assertTrue(txCheckingState.receive.isLearningHardwareReady)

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
        assertFalse(rxCheckingState.receive.isLearningHardwareReady)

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
        assertFalse(serialDeniedOnly.receive.isLearningHardwareReady)

        // Built-in IR ready + USB receiver permission denied keeps transmit Ready and receive UsbPermissionDenied.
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
        assertFalse(builtInPlusDeniedReceiver.receive.isLearningHardwareReady)

        // Learn-capable USB serial module (IR Toy / YS-IRTM) reports awaiting permission when ungranted,
        // and Ready(USB_SERIAL) once granted and available via IrLearnerManager.
        val configuredIrToy = SerialIrSettings(
            module = SerialIrModule.IR_TOY,
            vendorId = 0x04D8,
            productId = 0xFD08,
            baudRate = 115200
        )
        val serialPermRequired = resolveHomeHardwareState(
            transmitterCheckComplete = true,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.MOCK,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = emptySet(),
            usbDevices = listOf(
                UsbAccessState(
                    deviceName = "/dev/bus/usb/001/011",
                    label = "USB IR Toy v2",
                    granted = false,
                    transmitterType = TransmitterType.USB_SERIAL
                )
            ),
            audioOutput = AudioOutputState(),
            serialSettings = configuredIrToy,
            serialSettingsLoaded = true,
            learnerCheckComplete = true,
            hasLearnerManager = true,
            learnerType = LearnerType.NONE,
            isLearnerAvailable = false,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.UsbPermissionRequired, serialPermRequired.transmit)
        assertEquals(HomeReceiveCapability.UsbPermissionRequired, serialPermRequired.receive)
        assertFalse(serialPermRequired.receive.isLearningHardwareReady)

        val serialReady = resolveHomeHardwareState(
            transmitterCheckComplete = true,
            channelChoice = ChannelChoice.Auto,
            activeTransmitterType = TransmitterType.USB_SERIAL,
            isActiveTransmitterReady = true,
            availableTransmitterTypes = setOf(TransmitterType.USB_SERIAL),
            usbDevices = listOf(
                UsbAccessState(
                    deviceName = "/dev/bus/usb/001/011",
                    label = "USB IR Toy v2",
                    granted = true,
                    transmitterType = TransmitterType.USB_SERIAL
                )
            ),
            audioOutput = AudioOutputState(),
            serialSettings = configuredIrToy,
            serialSettingsLoaded = true,
            learnerCheckComplete = true,
            hasLearnerManager = true,
            learnerType = LearnerType.USB_SERIAL,
            isLearnerAvailable = true,
            learnerForceMock = false
        )
        assertEquals(HomeTransmitCapability.Ready(TransmitterType.USB_SERIAL), serialReady.transmit)
        assertEquals(HomeReceiveCapability.Ready(LearnerType.USB_SERIAL), serialReady.receive)
        assertTrue(serialReady.receive.isLearningHardwareReady)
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
            assertFalse(noHw.receive.isLearningHardwareReady)

            // 2. Built-in transmit only -> Ready(BUILT_IN) + DemoNoHardware.
            shadowIr.hasEmitter = true
            transmitterManager.refreshHardware()
            val builtInOnly = awaitState {
                it.transmit == HomeTransmitCapability.Ready(TransmitterType.BUILT_IN) &&
                    it.receive == HomeReceiveCapability.DemoNoHardware
            }
            assertFalse(builtInOnly.receive.isLearningHardwareReady)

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
            assertFalse(headphonesOnly.receive.isLearningHardwareReady)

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
            assertFalse(pendingPerm.receive.isLearningHardwareReady)

            // Request permission once -> waiting state prevents duplicate requests.
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            assertEquals(1, shadowUsb.requested.size)
            val waiting = awaitState {
                it.transmit == HomeTransmitCapability.WaitingUsbPermission &&
                    it.receive == HomeReceiveCapability.WaitingUsbPermission
            }
            assertFalse(waiting.receive.isLearningHardwareReady)

            // System denies USB permission -> both transmit & receive report UsbPermissionDenied.
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, tiqiaa)
            )
            val denied = awaitState {
                it.transmit == HomeTransmitCapability.UsbPermissionDenied &&
                    it.receive == HomeReceiveCapability.UsbPermissionDenied
            }
            assertFalse(denied.receive.isLearningHardwareReady)

            // Reauthorize and grant -> hot-plug refreshes BOTH transmit and receive to Ready.
            transmitterManager.requestUsbPermission(tiqiaa.deviceName)
            assertEquals(2, shadowUsb.requested.size)
            shadowUsb.permissions[tiqiaa.deviceName] = true
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, tiqiaa)
            )
            val bothReady = awaitState {
                it.transmit == HomeTransmitCapability.Ready(TransmitterType.USB_TIQIAA) &&
                    it.receive == HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
            }
            assertTrue(bothReady.receive.isLearningHardwareReady)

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
                assertTrue(receiveOnly.receive.isLearningHardwareReady)

                // Manual demo channel selection affects transmit independently while receive stays Ready.
                transmitterManager.setChannelChoice(ChannelChoice.Demo)
                val manualDemoTx = awaitState {
                    it.transmit == HomeTransmitCapability.DemoSelected &&
                        it.receive == HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM)
                }
                assertTrue(manualDemoTx.receive.isLearningHardwareReady)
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

    @Test
    @OptIn(ExperimentalTestApi::class)
    fun firstLearningTapExplainsReasonOnceAndIgnoresInactiveOrReadyState() = runComposeUiTest {
        val host = SnackbarHostState()
        val active = mutableStateOf(false)
        val receive = mutableStateOf<HomeReceiveCapability>(HomeReceiveCapability.DemoNoHardware)
        lateinit var feedback: HomeDisabledLearningFeedback
        setContent {
            feedback = rememberHomeLearningUnavailableFeedback(receive.value, host, active.value)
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
            receive.value = HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        runOnIdle {
            assertNull(host.currentSnackbarData)
            assertFalse(feedback.onDisabledTap())
            assertFalse(feedback.onShowReasonNow())
        }
    }

    @Test
    fun onlyMissingTransmitterAndUnapprovedUsbExplainFirstUse() {
        assertEquals(R.string.home_empty_connect_transmitter, HomeTransmitCapability.DemoNoHardware.firstUseHintRes())
        assertEquals(R.string.home_empty_allow_usb, HomeTransmitCapability.UsbPermissionRequired.firstUseHintRes())
        assertEquals(R.string.home_empty_allow_usb, HomeTransmitCapability.UsbPermissionDenied.firstUseHintRes())
        listOf(
            HomeTransmitCapability.Checking,
            HomeTransmitCapability.WaitingUsbPermission,
            HomeTransmitCapability.DemoSelected,
            HomeTransmitCapability.Ready(TransmitterType.BUILT_IN),
            HomeTransmitCapability.Ready(TransmitterType.USB_TIQIAA),
            HomeTransmitCapability.SerialConfigurationRequired,
            HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = true),
            HomeTransmitCapability.AudioConfirmationRequired(multipleOutputs = false),
            HomeTransmitCapability.SelectedChannelDisconnected(TransmitterType.USB_SERIAL)
        ).forEach { assertNull(it.toString(), it.firstUseHintRes()) }
    }

    @Test
    fun receiveCapabilityMapsEveryUnavailableStateToDistinctReasonResource() {
        assertNull(HomeReceiveCapability.Ready(LearnerType.USB_TIQIAA).unavailableReasonRes())
        assertNull(HomeReceiveCapability.Ready(LearnerType.USB_ELKSMART).unavailableReasonRes())
        assertNull(HomeReceiveCapability.Ready(LearnerType.USB_SERIAL).unavailableReasonRes())
        assertNull(HomeReceiveCapability.Ready(LearnerType.HUAWEI_OEM).unavailableReasonRes())

        val mapping = mapOf(
            HomeReceiveCapability.DemoNoHardware to R.string.home_learn_unavailable_no_receiver,
            HomeReceiveCapability.UsbPermissionRequired to R.string.home_learn_unavailable_usb_permission_required,
            HomeReceiveCapability.WaitingUsbPermission to R.string.home_learn_unavailable_usb_waiting,
            HomeReceiveCapability.UsbPermissionDenied to R.string.home_learn_unavailable_usb_permission_denied,
            HomeReceiveCapability.DemoSelected to R.string.home_learn_unavailable_demo_mode,
            HomeReceiveCapability.Checking to R.string.home_learn_unavailable_checking
        )
        mapping.forEach { (capability, expectedRes) ->
            assertFalse(capability.isLearningHardwareReady)
            assertEquals(expectedRes, capability.unavailableReasonRes())
            assertTrue(app.getString(expectedRes).isNotBlank())
        }
        assertEquals(mapping.size, mapping.values.toSet().size)
    }
}
