package org.qinyan.rimoat.hardware.serial

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Parcelable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.SerialIrSettingsStore
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.UsbSessionAccess
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LazyUsbLearner
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningErrorReason
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbSerialIrLearner
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [SerialTestUsbManagerShadow::class]
)
class UsbSerialKeepAliveAndLearnerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val usb get() = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val usbShadow get() = Shadow.extract<SerialTestUsbManagerShadow>(usb)
    private val settingsFile get() = File(app.filesDir, "serial_ir.json")

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        usbShadow.reset()
        settingsFile.delete()
        SerialPortCoordinator.notifySettingsChanged(null)
    }

    @After
    fun tearDown() {
        usbShadow.reset()
        settingsFile.delete()
        SerialPortCoordinator.notifySettingsChanged(null)
    }

    private fun buildEndpoint(address: Int, type: Int): UsbEndpoint =
        ReflectionHelpers.callConstructor(
            UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, address),
            ClassParameter.from(Int::class.javaPrimitiveType, type),
            ClassParameter.from(Int::class.javaPrimitiveType, 64),
            ClassParameter.from(Int::class.javaPrimitiveType, 1)
        )

    private fun buildInterface(
        id: Int,
        interfaceClass: Int,
        interfaceSubclass: Int = 0,
        vararg endpoints: UsbEndpoint
    ): UsbInterface = ReflectionHelpers.callConstructor(
        UsbInterface::class.java,
        ClassParameter.from(Int::class.javaPrimitiveType, id),
        ClassParameter.from(Int::class.javaPrimitiveType, 0),
        ClassParameter.from(String::class.java, "serial-if-$id"),
        ClassParameter.from(Int::class.javaPrimitiveType, interfaceClass),
        ClassParameter.from(Int::class.javaPrimitiveType, interfaceSubclass),
        ClassParameter.from(Int::class.javaPrimitiveType, 0)
    ).also {
        ReflectionHelpers.setField(it, "mEndpoints", endpoints.toList().toTypedArray<Parcelable>())
    }

    private fun ch340Device(name: String = "/dev/bus/usb/001/010", deviceId: Int = 10): UsbDevice {
        val intf = buildInterface(
            id = 0,
            interfaceClass = UsbConstants.USB_CLASS_VENDOR_SPEC,
            interfaceSubclass = 0,
            buildEndpoint(0x02, UsbConstants.USB_ENDPOINT_XFER_BULK),
            buildEndpoint(0x82, UsbConstants.USB_ENDPOINT_XFER_BULK)
        )
        return Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", 0x1A86)
            ReflectionHelpers.setField(it, "mProductId", 0x7523)
            ReflectionHelpers.setField(it, "mProductName", "CH340 Serial")
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(intf))
            runCatching { ReflectionHelpers.setField(it, "mDeviceId", deviceId) }
        }
    }

    private fun irToyCdcDevice(name: String = "/dev/bus/usb/001/011", deviceId: Int = 11): UsbDevice {
        val commIntf = buildInterface(
            id = 0,
            interfaceClass = UsbConstants.USB_CLASS_COMM,
            interfaceSubclass = 2, // CDC ACM subclass
            buildEndpoint(0x81, UsbConstants.USB_ENDPOINT_XFER_INT)
        )
        val dataIntf = buildInterface(
            id = 1,
            interfaceClass = UsbConstants.USB_CLASS_CDC_DATA,
            interfaceSubclass = 0,
            buildEndpoint(0x02, UsbConstants.USB_ENDPOINT_XFER_BULK),
            buildEndpoint(0x82, UsbConstants.USB_ENDPOINT_XFER_BULK)
        )
        return Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", 0x04D8)
            ReflectionHelpers.setField(it, "mProductId", 0xFD08)
            ReflectionHelpers.setField(it, "mProductName", "USB IR Toy v2")
            ReflectionHelpers.setField(it, "mClass", UsbConstants.USB_CLASS_COMM)
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(commIntf, dataIntf))
            runCatching { ReflectionHelpers.setField(it, "mDeviceId", deviceId) }
        }
    }

    private fun fastSession(io: SerialPortIo): SerialIrSession =
        SerialIrSession(io, resetSettleMs = 0L, ysPostAckDelayMs = 0L)

    @Test
    fun irToyRapidTransmitsReusePortAndHandshakeOnce() = runBlocking {
        val device = irToyCdcDevice()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = true
        val config = SerialIrSettings(
            module = SerialIrModule.IR_TOY,
            vendorId = device.vendorId,
            productId = device.productId,
            baudRate = 115200
        )
        SerialIrSettingsStore(settingsFile).write(config)

        val openCount = AtomicInteger(0)
        val openedPorts = CopyOnWriteArrayList<FakeSerialPort>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(
            context = app,
            scope = scope,
            idleTimeoutMs = 5_000L,
            portOpener = { _, _, openedSettings ->
                openCount.incrementAndGet()
                FakeSerialPort(mode = FakeSerialPort.Mode.IR_TOY_TX, openedSettings = openedSettings).also {
                    openedPorts.add(it)
                }
            },
            sessionFactory = ::fastSession
        )
        try {
            withTimeout(3_000) { transmitter.loaded.first { it } }
            val nec = IrSignal.Nec(0x12, 0x34)
            repeat(5) {
                transmitter.transmit(nec).getOrThrow()
            }
            assertEquals(1, openCount.get())
            val port = openedPorts.single()
            assertEquals(115200, port.openedSettings.baudRate)
            assertEquals(0, port.closeCount.get())
            assertTrue(transmitter.hasCachedSession())
            assertEquals(1, port.writes.count { it.contentEquals(byteArrayOf('v'.code.toByte())) })
            assertEquals(1, port.writes.count { it.contentEquals(byteArrayOf('S'.code.toByte())) })
            assertEquals(5, port.writes.count { it.contentEquals(byteArrayOf(0x26, 0x25, 0x24, 0x03)) })
        } finally {
            transmitter.closeCachedSession()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        assertEquals(1, openedPorts.single().closeCount.get())
    }

    @Test
    fun ysIrtmRapidTransmitsReuseConfiguredSerialPort() = runBlocking {
        val device = ch340Device()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = true
        val config = SerialIrSettings(
            module = SerialIrModule.YS_IRTM,
            vendorId = device.vendorId,
            productId = device.productId,
            baudRate = 9600
        )
        SerialIrSettingsStore(settingsFile).write(config)

        val openCount = AtomicInteger(0)
        val openedPorts = CopyOnWriteArrayList<FakeSerialPort>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(
            context = app,
            scope = scope,
            idleTimeoutMs = 5_000L,
            portOpener = { _, _, openedSettings ->
                openCount.incrementAndGet()
                FakeSerialPort(mode = FakeSerialPort.Mode.YS_IRTM_TX, openedSettings = openedSettings).also {
                    openedPorts.add(it)
                }
            },
            sessionFactory = ::fastSession
        )
        try {
            withTimeout(3_000) { transmitter.loaded.first { it } }
            repeat(5) { idx ->
                transmitter.transmit(IrSignal.Nec(0x12, 0x30 + idx)).getOrThrow()
            }
            assertEquals(1, openCount.get())
            val port = openedPorts.single()
            assertEquals(5, port.writes.size)
            assertEquals(0, port.closeCount.get())
            assertTrue(transmitter.hasCachedSession())
        } finally {
            transmitter.closeCachedSession()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        assertEquals(1, openedPorts.single().closeCount.get())
    }

    @Test
    fun idleTimeoutAutomaticallyClosesSerialSessionAndNextTransmitOpensFresh() = runBlocking {
        val device = irToyCdcDevice()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = true
        SerialIrSettingsStore(settingsFile).write(
            SerialIrSettings(
                module = SerialIrModule.IR_TOY,
                vendorId = device.vendorId,
                productId = device.productId,
                baudRate = 115200
            )
        )

        val firstClosed = CountDownLatch(1)
        val openedPorts = CopyOnWriteArrayList<FakeSerialPort>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(
            context = app,
            scope = scope,
            idleTimeoutMs = 80L,
            portOpener = { _, _, openedSettings ->
                val isFirst = openedPorts.isEmpty()
                FakeSerialPort(
                    mode = FakeSerialPort.Mode.IR_TOY_TX,
                    openedSettings = openedSettings,
                    onClose = if (isFirst) ({ firstClosed.countDown() }) else ({})
                ).also { openedPorts.add(it) }
            },
            sessionFactory = ::fastSession
        )
        try {
            withTimeout(3_000) { transmitter.loaded.first { it } }
            transmitter.transmit(IrSignal.Nec(0x12, 0x34)).getOrThrow()
            assertEquals(1, openedPorts.size)
            assertEquals(0, openedPorts[0].closeCount.get())
            assertTrue(transmitter.hasCachedSession())

            assertTrue("Idle timeout must automatically close cached serial port", firstClosed.await(3, TimeUnit.SECONDS))
            assertEquals(1, openedPorts[0].closeCount.get())
            assertFalse(transmitter.hasCachedSession())

            transmitter.transmit(IrSignal.Nec(0x12, 0x35)).getOrThrow()
            assertEquals(2, openedPorts.size)
            assertEquals(1, openedPorts[1].writes.count { it.contentEquals(byteArrayOf('S'.code.toByte())) })
        } finally {
            transmitter.closeCachedSession()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        assertEquals(1, openedPorts[1].closeCount.get())
    }

    @Test
    fun detachPermissionLossConfigChangeAndIoErrorImmediatelyReleaseSession() = runBlocking {
        val device = ch340Device()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = true
        val initialConfig = SerialIrSettings(
            module = SerialIrModule.YS_IRTM,
            vendorId = device.vendorId,
            productId = device.productId,
            baudRate = 9600
        )
        SerialIrSettingsStore(settingsFile).write(initialConfig)

        val openedPorts = CopyOnWriteArrayList<FakeSerialPort>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(
            context = app,
            scope = scope,
            idleTimeoutMs = 5_000L,
            portOpener = { _, _, openedSettings ->
                FakeSerialPort(
                    mode = FakeSerialPort.Mode.YS_IRTM_TX,
                    openedSettings = openedSettings
                ).also { openedPorts.add(it) }
            },
            sessionFactory = ::fastSession
        )
        try {
            withTimeout(3_000) { transmitter.loaded.first { it } }

            // 1. Detach closes cached session immediately.
            transmitter.transmit(IrSignal.Nec(0x12, 0x34)).getOrThrow()
            assertEquals(1, openedPorts.size)
            assertEquals(0, openedPorts[0].closeCount.get())
            transmitter.onDeviceDetached(device.deviceName)
            assertFalse(transmitter.hasCachedSession())
            assertEquals(1, openedPorts[0].closeCount.get())

            // 2. Permission revocation closes cached session and fails transmit.
            transmitter.transmit(IrSignal.Nec(0x12, 0x35)).getOrThrow()
            assertEquals(2, openedPorts.size)
            assertEquals(0, openedPorts[1].closeCount.get())
            usbShadow.permissions[device.deviceName] = false
            val denied = transmitter.transmit(IrSignal.Nec(0x12, 0x36))
            assertTrue(denied.isFailure)
            assertFalse(transmitter.hasCachedSession())
            assertEquals(1, openedPorts[1].closeCount.get())

            // 3. Serial config change (baud rate 9600 -> 19200) closes cached session and reopens with new baud.
            usbShadow.permissions[device.deviceName] = true
            transmitter.transmit(IrSignal.Nec(0x12, 0x37)).getOrThrow()
            assertEquals(3, openedPorts.size)
            assertEquals(9600, openedPorts[2].openedSettings.baudRate)
            assertEquals(0, openedPorts[2].closeCount.get())

            val connId = transmitter.devices.value.single().connectionId
            transmitter.saveSettings(initialConfig.copy(baudRate = 19200), connId).getOrThrow()
            assertFalse(transmitter.hasCachedSession())
            assertEquals(1, openedPorts[2].closeCount.get())

            transmitter.transmit(IrSignal.Nec(0x12, 0x38)).getOrThrow()
            assertEquals(4, openedPorts.size)
            assertEquals(19200, openedPorts[3].openedSettings.baudRate)
            assertEquals(0, openedPorts[3].closeCount.get())

            // 4. I/O write failure closes broken session and next transmit recovers on a fresh port.
            openedPorts[3].failNextWrite = true
            val ioFailed = transmitter.transmit(IrSignal.Nec(0x12, 0x39))
            assertTrue(ioFailed.isFailure)
            assertTrue(ioFailed.exceptionOrNull() is IOException)
            assertFalse(transmitter.hasCachedSession())
            assertEquals(1, openedPorts[3].closeCount.get())

            transmitter.transmit(IrSignal.Nec(0x12, 0x3A)).getOrThrow()
            assertEquals(5, openedPorts.size)
            assertEquals(0, openedPorts[4].closeCount.get())
        } finally {
            transmitter.closeCachedSession()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        assertEquals(1, openedPorts.last().closeCount.get())
    }

    @Test
    fun switchingBetweenTransmitAndLearnEvictsKeepAliveAndBlocksConcurrentTransmit() = runBlocking {
        val device = ch340Device()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = true
        val config = SerialIrSettings(
            module = SerialIrModule.YS_IRTM,
            vendorId = device.vendorId,
            productId = device.productId,
            baudRate = 9600
        )
        SerialIrSettingsStore(settingsFile).write(config)

        val txPorts = CopyOnWriteArrayList<FakeSerialPort>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(
            context = app,
            scope = scope,
            idleTimeoutMs = 5_000L,
            portOpener = { _, _, openedSettings ->
                FakeSerialPort(mode = FakeSerialPort.Mode.YS_IRTM_TX, openedSettings = openedSettings).also {
                    txPorts.add(it)
                }
            },
            sessionFactory = ::fastSession
        )
        try {
            withTimeout(3_000) { transmitter.loaded.first { it } }
            transmitter.transmit(IrSignal.Nec(0x12, 0x34)).getOrThrow()
            assertTrue(transmitter.hasCachedSession())
            assertEquals(0, txPorts.single().closeCount.get())

            val listeningEntered = CountDownLatch(1)
            val deliverFrame = CountDownLatch(1)
            val learnPort = FakeSerialPort(
                mode = FakeSerialPort.Mode.RAW_LEARN,
                openedSettings = config,
                onReadEmpty = {
                    listeningEntered.countDown()
                    if (deliverFrame.await(3, TimeUnit.SECONDS)) {
                        enqueue(0x00, 0xFF, 0x45)
                    }
                }
            )
            var txClosedBeforeLearnerOpened = false
            val lazyLearner = LazyUsbLearner(device.deviceName, LearnerType.USB_SERIAL) {
                txClosedBeforeLearnerOpened = !transmitter.hasCachedSession() && txPorts.single().closeCount.get() == 1
                UsbSerialIrLearner(
                    settings = config,
                    port = learnPort,
                    deviceName = device.deviceName,
                    resetSettleMs = 0L,
                    pollDelayMs = 1L
                )
            }

            val learnResultDeferred = CompletableDeferred<Result<IrSignal.Raw>>()
            val learnJob = launch(Dispatchers.IO) {
                learnResultDeferred.complete(lazyLearner.startLearning(timeoutSeconds = 5))
            }

            assertTrue("Learner must enter read loop", listeningEntered.await(3, TimeUnit.SECONDS))
            assertTrue("Keep-alive transmit session must close before learner opens port", txClosedBeforeLearnerOpened)

            // While learning holds the serial port, transmit must fail immediately without opening a new port.
            val blockedTransmit = transmitter.transmit(IrSignal.Nec(0x12, 0x35))
            assertTrue(blockedTransmit.isFailure)
            assertEquals(app.getString(R.string.msg_usb_learning_active), blockedTransmit.exceptionOrNull()?.message)
            assertEquals(1, txPorts.size)

            // Finish learning and confirm port release immediately unblocks subsequent transmits.
            deliverFrame.countDown()
            val captured = withTimeout(3_000) { learnResultDeferred.await() }.getOrThrow()
            learnJob.join()
            assertEquals(38_000, captured.frequencyHz)
            assertEquals(CaptureSource.HARDWARE, captured.captureSource)
            assertEquals(1, learnPort.closeCount.get())
            assertFalse(UsbSessionAccess.mutex.isLocked)

            transmitter.transmit(IrSignal.Nec(0x12, 0x36)).getOrThrow()
            assertEquals(2, txPorts.size)
            assertTrue(transmitter.hasCachedSession())
        } finally {
            transmitter.closeCachedSession()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun irToyLearnerDecodesSamplingTicksTerminatesOnSentinelAndResetsOnExit() = runBlocking {
        val necRaw = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x12, 0x34))
        val irToyPayload = IrToyProtocol.encode(necRaw)
        val settings = SerialIrSettings(module = SerialIrModule.IR_TOY, baudRate = 115200)

        for (fragmented in listOf(true, false)) {
            val port = FakeSerialPort(
                mode = FakeSerialPort.Mode.IR_TOY_LEARN,
                openedSettings = settings,
                fragmentedReads = fragmented
            ).apply {
                irToySamplingData = irToyPayload
            }
            val learner = UsbSerialIrLearner(
                settings = settings,
                port = port,
                resetSettleMs = 0L,
                pollDelayMs = 1L
            )
            try {
                val signal = learner.startLearning(timeoutSeconds = 5).getOrThrow()
                assertEquals(38_000, signal.frequencyHz)
                assertEquals(CaptureSource.HARDWARE, signal.captureSource)
                assertEquals(0, signal.patternMicros.size % 2)
                assertTrue(learner.state.value is LearningState.Captured)
                assertArrayEquals(
                    UsbUartProtocol.buildYsIrtmNecPacket(0x12, 0x34),
                    UsbUartProtocol.buildYsIrtmPacket(signal)
                )
                // Handshake sequence: reset (5x 0x00) -> 'S' -> (capture) -> reset (5x 0x00) on exit.
                assertTrue(port.writes.size >= 3)
                assertArrayEquals(IrToyProtocol.RESET_COMMAND, port.writes.first())
                assertArrayEquals(IrToyProtocol.SAMPLING_MODE_COMMAND, port.writes[1])
                assertArrayEquals(IrToyProtocol.RESET_COMMAND, port.writes.last())
            } finally {
                learner.close()
            }
            assertEquals(1, port.closeCount.get())
        }
    }

    @Test
    fun irToyLearnerTerminatesOnIdleGapResetsOnCancelAndRejectsBadHandshake() = runBlocking {
        val settings = SerialIrSettings(module = SerialIrModule.IR_TOY, baudRate = 115200)
        val necRaw = IrProtocolEncoder.encodeNec(IrSignal.Nec(0x20, 0x08))
        val withoutSentinel = IrToyProtocol.encode(necRaw).let { it.copyOf(it.size - 2) }

        // 1. Idle gap after valid pulses (no 0xFFFF sentinel) terminates frame cleanly.
        val fakeClock = AtomicLong(1_000L)
        val idlePort = FakeSerialPort(
            mode = FakeSerialPort.Mode.IR_TOY_LEARN,
            openedSettings = settings,
            onReadEmpty = { fakeClock.addAndGet(150L) }
        ).apply {
            irToySamplingData = withoutSentinel
        }
        val idleLearner = UsbSerialIrLearner(
            settings = settings,
            port = idlePort,
            clockMs = fakeClock::get,
            resetSettleMs = 0L,
            irToyIdleGapMs = 200L,
            pollDelayMs = 1L
        )
        try {
            val captured = idleLearner.startLearning(timeoutSeconds = 5).getOrThrow()
            assertEquals(38_000, captured.frequencyHz)
            assertEquals(CaptureSource.HARDWARE, captured.captureSource)
            assertArrayEquals(
                UsbUartProtocol.buildYsIrtmNecPacket(0x20, 0x08),
                UsbUartProtocol.buildYsIrtmPacket(captured)
            )
            assertArrayEquals(IrToyProtocol.RESET_COMMAND, idlePort.writes.last())
        } finally {
            idleLearner.close()
        }

        // 2. Cancelling while listening sends 0x00 reset and transitions cleanly to Idle.
        val enteredListen = CountDownLatch(1)
        val cancelPort = FakeSerialPort(
            mode = FakeSerialPort.Mode.IR_TOY_LEARN,
            openedSettings = settings,
            onReadEmpty = { enteredListen.countDown() }
        )
        val cancelLearner = UsbSerialIrLearner(
            settings = settings,
            port = cancelPort,
            resetSettleMs = 0L,
            pollDelayMs = 5L
        )
        val cancelResult = CompletableDeferred<Result<IrSignal.Raw>>()
        val job = launch(Dispatchers.IO) {
            cancelResult.complete(cancelLearner.startLearning(timeoutSeconds = 10))
        }
        try {
            assertTrue(enteredListen.await(3, TimeUnit.SECONDS))
            cancelLearner.cancel()
            val res = withTimeout(3_000) { cancelResult.await() }
            job.join()
            assertTrue(res.isFailure)
            assertEquals(LearningState.Idle, cancelLearner.state.value)
            assertArrayEquals(IrToyProtocol.RESET_COMMAND, cancelPort.writes.last())
        } finally {
            job.cancel()
            cancelLearner.close()
        }

        // 3. Invalid handshake response reports LearningState.Error(USB_LEARNING_FAILED).
        val badPort = FakeSerialPort(
            mode = FakeSerialPort.Mode.IR_TOY_LEARN,
            openedSettings = settings,
            samplingReply = "ERR"
        )
        val badLearner = UsbSerialIrLearner(
            settings = settings,
            port = badPort,
            resetSettleMs = 0L,
            pollDelayMs = 1L
        )
        try {
            val failed = badLearner.startLearning(timeoutSeconds = 2)
            assertTrue(failed.isFailure)
            val errState = badLearner.state.value as LearningState.Error
            assertEquals(LearningErrorReason.USB_LEARNING_FAILED, errState.reason)
            assertArrayEquals(IrToyProtocol.RESET_COMMAND, badPort.writes.last())
        } finally {
            badLearner.close()
        }
    }

    @Test
    fun ysIrtmLearnerCapturesStandardAndExtendedThreeByteNecFrames() = runBlocking {
        val settings = SerialIrSettings(module = SerialIrModule.YS_IRTM, baudRate = 9600)

        // Standard NEC [0x00, 0xFF, 0x45] with stale pre-existing bytes drained first and 1-byte fragmented reads.
        val stdDelivered = AtomicBoolean(false)
        val stdPort = FakeSerialPort(
            mode = FakeSerialPort.Mode.RAW_LEARN,
            openedSettings = settings,
            fragmentedReads = true,
            onReadEmpty = {
                if (stdDelivered.compareAndSet(false, true)) {
                    enqueue(0x00, 0xFF, 0x45)
                }
            }
        ).apply {
            staleDrainReads = 1
        }
        val stdLearner = UsbSerialIrLearner(
            settings = settings,
            port = stdPort,
            resetSettleMs = 0L,
            pollDelayMs = 1L
        )
        try {
            val captured = stdLearner.startLearning(timeoutSeconds = 5).getOrThrow()
            assertEquals(0, stdPort.staleDrainReads)
            assertEquals(38_000, captured.frequencyHz)
            assertEquals(CaptureSource.HARDWARE, captured.captureSource)
            assertTrue(stdLearner.state.value is LearningState.Captured)
            assertArrayEquals(
                UsbUartProtocol.buildYsIrtmNecPacket(0x00, 0x45, extended = false),
                UsbUartProtocol.buildYsIrtmPacket(captured)
            )
        } finally {
            stdLearner.close()
        }

        // Extended NEC [0x34, 0x12, 0x56]
        val extDelivered = AtomicBoolean(false)
        val extPort = FakeSerialPort(
            mode = FakeSerialPort.Mode.RAW_LEARN,
            openedSettings = settings,
            onReadEmpty = {
                if (extDelivered.compareAndSet(false, true)) {
                    enqueue(0x34, 0x12, 0x56)
                }
            }
        )
        val extLearner = UsbSerialIrLearner(
            settings = settings,
            port = extPort,
            resetSettleMs = 0L,
            pollDelayMs = 1L
        )
        try {
            val captured = extLearner.startLearning(timeoutSeconds = 5).getOrThrow()
            assertEquals(38_000, captured.frequencyHz)
            assertEquals(CaptureSource.HARDWARE, captured.captureSource)
            assertArrayEquals(
                UsbUartProtocol.buildYsIrtmNecPacket(0x1234, 0x56, extended = true),
                UsbUartProtocol.buildYsIrtmPacket(captured)
            )
        } finally {
            extLearner.close()
        }
    }

    @Test
    fun irLearnerManagerDiscoversConfiguredSerialDevicesAndTracksPermissionLifecycle() = runBlocking {
        val device = irToyCdcDevice()
        usbShadow.devices[device.deviceName] = device
        usbShadow.permissions[device.deviceName] = false
        val config = SerialIrSettings(
            module = SerialIrModule.IR_TOY,
            vendorId = device.vendorId,
            productId = device.productId,
            baudRate = 115200
        )
        SerialIrSettingsStore(settingsFile).write(config)

        val necPayload = IrToyProtocol.encode(IrProtocolEncoder.encodeNec(IrSignal.Nec(0x12, 0x34)))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = IrLearnerManager(
            context = app,
            scope = scope,
            builtInLearnerProvider = { null },
            serialSettingsProvider = null,
            serialLearnerFactory = { _, _, learnerSettings ->
                val port = FakeSerialPort(
                    mode = FakeSerialPort.Mode.IR_TOY_LEARN,
                    openedSettings = learnerSettings
                ).apply { irToySamplingData = necPayload }
                UsbSerialIrLearner(
                    settings = learnerSettings,
                    port = port,
                    deviceName = device.deviceName,
                    resetSettleMs = 0L,
                    pollDelayMs = 1L
                )
            }
        )
        try {
            withTimeout(3_000) {
                manager.scanUsbDevices()
                val awaiting = manager.hardwareState.first { it is LearnerHardwareState.AwaitingUsbPermission }
                assertEquals(
                    LearnerHardwareState.AwaitingUsbPermission(LearnerType.USB_SERIAL, device.deviceName),
                    awaiting
                )
            }

            // Grant USB permission -> becomes Ready(USB_SERIAL) and captures hardware signal.
            usbShadow.permissions[device.deviceName] = true
            manager.scanUsbDevices()
            withTimeout(3_000) {
                assertEquals(LearnerType.USB_SERIAL, manager.learnerType.first { it == LearnerType.USB_SERIAL })
                assertTrue(manager.isAvailable.first { it })
                assertEquals(
                    LearnerHardwareState.Ready(LearnerType.USB_SERIAL, device.deviceName),
                    manager.hardwareState.first { it is LearnerHardwareState.Ready }
                )
            }

            val captured = manager.startLearning(timeoutSeconds = 5).getOrThrow()
            assertEquals(38_000, captured.frequencyHz)
            assertEquals(CaptureSource.HARDWARE, captured.captureSource)
            assertTrue(manager.receiveConfirmed.value)

            // Reconfiguring serial module to UNCONFIGURED notifies IrLearnerManager to drop the serial learner.
            val tx = UsbSerialTransmitter(app, scope)
            try {
                withTimeout(3_000) { tx.loaded.first { it } }
                tx.saveSettings(SerialIrSettings(module = SerialIrModule.UNCONFIGURED), null).getOrThrow()
                withTimeout(3_000) {
                    assertTrue(manager.learnerType.first { it != LearnerType.USB_SERIAL } != LearnerType.USB_SERIAL)
                    assertTrue(manager.hardwareState.first { it !is LearnerHardwareState.Ready } !is LearnerHardwareState.Ready)
                }
            } finally {
                tx.closeCachedSession()
            }
        } finally {
            manager.cancel()
            manager.unregisterReceiver()
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}

private class FakeSerialPort(
    private val mode: Mode,
    val openedSettings: SerialIrSettings,
    private val fragmentedReads: Boolean = false,
    private val samplingReply: String = "S01",
    private val onClose: () -> Unit = {},
    private val onReadEmpty: FakeSerialPort.() -> Unit = {}
) : CloseableSerialPort {
    enum class Mode { YS_IRTM_TX, IR_TOY_TX, IR_TOY_LEARN, RAW_LEARN }

    val writes = CopyOnWriteArrayList<ByteArray>()
    val closeCount = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    private val replies = ArrayDeque<Byte>()
    private var irToyTransmitting = false
    private var irToyBytesSent = 0
    @Volatile var failNextWrite = false
    @Volatile var staleDrainReads = 0
    @Volatile var irToySamplingData: ByteArray? = null

    fun enqueue(vararg bytes: Int) {
        synchronized(replies) {
            bytes.forEach { replies.addLast(it.toByte()) }
        }
    }

    fun enqueueBytes(bytes: ByteArray) {
        synchronized(replies) {
            bytes.forEach { replies.addLast(it) }
        }
    }

    override val io: SerialPortIo = object : SerialPortIo {
        override fun write(data: ByteArray, timeoutMs: Int) {
            if (closed.get()) throw IOException("Port closed")
            if (failNextWrite) {
                failNextWrite = false
                throw IOException("Injected serial write failure")
            }
            val copy = data.copyOf()
            writes.add(copy)
            when (mode) {
                Mode.YS_IRTM_TX -> enqueue(0xF1)
                Mode.IR_TOY_TX -> handleIrToyTxWrite(copy)
                Mode.IR_TOY_LEARN -> handleIrToyLearnWrite(copy)
                Mode.RAW_LEARN -> Unit
            }
        }

        override fun read(buffer: ByteArray, timeoutMs: Int): Int {
            if (closed.get()) return -1
            if (staleDrainReads > 0 && timeoutMs <= 10) {
                staleDrainReads--
                buffer[0] = 0xAA.toByte()
                return 1
            }
            synchronized(replies) {
                if (replies.isNotEmpty()) {
                    val count = if (fragmentedReads) 1 else minOf(buffer.size, replies.size)
                    repeat(count) { i -> buffer[i] = replies.removeFirst() }
                    return count
                }
            }
            if (timeoutMs > 10) {
                onReadEmpty(this@FakeSerialPort)
                synchronized(replies) {
                    if (replies.isNotEmpty()) {
                        val count = if (fragmentedReads) 1 else minOf(buffer.size, replies.size)
                        repeat(count) { i -> buffer[i] = replies.removeFirst() }
                        return count
                    }
                }
            }
            return 0
        }
    }

    private fun handleIrToyTxWrite(data: ByteArray) {
        when {
            data.contentEquals(IrToyProtocol.RESET_COMMAND) -> {
                irToyTransmitting = false
                irToyBytesSent = 0
                synchronized(replies) { replies.clear() }
            }
            data.contentEquals(byteArrayOf('v'.code.toByte())) -> enqueueBytes("V222".toByteArray(Charsets.US_ASCII))
            data.contentEquals(IrToyProtocol.SAMPLING_MODE_COMMAND) -> enqueueBytes("S01".toByteArray(Charsets.US_ASCII))
            data.contentEquals(byteArrayOf(0x26, 0x25, 0x24, 0x03)) -> {
                irToyTransmitting = true
                irToyBytesSent = 0
                enqueue(62)
            }
            irToyTransmitting -> {
                irToyBytesSent += data.size
                enqueue(62)
                if (data.size >= 2 && data[data.lastIndex - 1] == 0xFF.toByte() && data[data.lastIndex] == 0xFF.toByte()) {
                    enqueue('t'.code, irToyBytesSent ushr 8, irToyBytesSent and 0xFF, 'C'.code)
                    irToyTransmitting = false
                }
            }
        }
    }

    private fun handleIrToyLearnWrite(data: ByteArray) {
        when {
            data.contentEquals(IrToyProtocol.RESET_COMMAND) -> {
                synchronized(replies) { replies.clear() }
            }
            data.contentEquals(IrToyProtocol.SAMPLING_MODE_COMMAND) -> {
                enqueueBytes(samplingReply.toByteArray(Charsets.US_ASCII))
                if (samplingReply == "S01") {
                    irToySamplingData?.let { enqueueBytes(it) }
                }
            }
        }
    }

    override fun closeQuietly() {
        if (!closed.compareAndSet(false, true)) return
        closeCount.incrementAndGet()
        onClose()
    }
}

@Implements(UsbManager::class)
class SerialTestUsbManagerShadow {
    val devices = hashMapOf<String, UsbDevice>()
    val permissions = hashMapOf<String, Boolean>()

    fun reset() {
        devices.clear()
        permissions.clear()
    }

    @Implementation
    fun getDeviceList(): HashMap<String, UsbDevice> = HashMap(devices)

    @Implementation
    fun hasPermission(device: UsbDevice): Boolean =
        devices.containsKey(device.deviceName) && (permissions[device.deviceName] == true)
}
