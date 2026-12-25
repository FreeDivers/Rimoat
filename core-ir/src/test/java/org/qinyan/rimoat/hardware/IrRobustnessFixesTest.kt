package org.qinyan.rimoat.hardware

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Looper
import android.os.Parcelable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.SerialIrSettingsStore
import org.qinyan.rimoat.hardware.learning.ElkSmartProtocol
import org.qinyan.rimoat.hardware.learning.ElkSmartUsbLearner
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningErrorReason
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.LearningTimeoutException
import org.qinyan.rimoat.hardware.learning.TiqiaaUsbLearner
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.hardware.learning.UsbSerialIrLearner
import org.qinyan.rimoat.hardware.serial.CloseableSerialPort
import org.qinyan.rimoat.hardware.serial.IrToyProtocol
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.hardware.serial.SerialPortCoordinator
import org.qinyan.rimoat.hardware.serial.SerialPortIo
import org.qinyan.rimoat.hardware.serial.UsbBusyException
import org.qinyan.rimoat.hardware.serial.UsbSerialTransmitter
import org.qinyan.rimoat.hardware.usb.BaseManagedUsbSession
import org.qinyan.rimoat.hardware.usb.UsbDeviceKey
import org.qinyan.rimoat.hardware.usb.UsbKeepAliveCache
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.PackagedStringResources
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [
        RobustnessUsbManagerShadow::class,
        RobustnessUsbConnectionShadow::class,
        RobustnessUsbDeviceShadow::class
    ]
)
class IrRobustnessFixesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val usb get() = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val usbShadow get() = Shadow.extract<RobustnessUsbManagerShadow>(usb)
    private val settingsFile get() = File(app.filesDir, "serial_ir.json")

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        usbShadow.reset()
        RobustnessUsbDeviceShadow.productNameFailures.clear()
        RobustnessUsbDeviceShadow.serialNumbers.clear()
        RobustnessUsbConnectionShadow.reset()
        settingsFile.delete()
        SerialPortCoordinator.notifySettingsChanged(null)
    }

    @After
    fun tearDown() {
        usbShadow.reset()
        RobustnessUsbDeviceShadow.productNameFailures.clear()
        RobustnessUsbDeviceShadow.serialNumbers.clear()
        RobustnessUsbConnectionShadow.reset()
        settingsFile.delete()
        SerialPortCoordinator.notifySettingsChanged(null)
    }

    private fun endpoint(address: Int, type: Int = UsbConstants.USB_ENDPOINT_XFER_BULK): UsbEndpoint =
        ReflectionHelpers.callConstructor(
            UsbEndpoint::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, address),
            ClassParameter.from(Int::class.javaPrimitiveType, type),
            ClassParameter.from(Int::class.javaPrimitiveType, 64),
            ClassParameter.from(Int::class.javaPrimitiveType, 1)
        )

    private fun usbInterface(id: Int = 0, interfaceClass: Int = UsbConstants.USB_CLASS_VENDOR_SPEC): UsbInterface =
        ReflectionHelpers.callConstructor(
            UsbInterface::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, id),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, "if-$id"),
            ClassParameter.from(Int::class.javaPrimitiveType, interfaceClass),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(Int::class.javaPrimitiveType, 0)
        ).also {
            val eps = listOf(endpoint(0x02), endpoint(0x82))
            ReflectionHelpers.setField(it, "mEndpoints", eps.toTypedArray<Parcelable>())
        }

    private fun ch340Device(
        name: String,
        deviceId: Int,
        productName: String,
        serialNumber: String? = null
    ): UsbDevice =
        Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", 0x1A86)
            ReflectionHelpers.setField(it, "mProductId", 0x7523)
            ReflectionHelpers.setField(it, "mProductName", productName)
            if (serialNumber != null) {
                RobustnessUsbDeviceShadow.serialNumbers[name] = serialNumber
            }
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(usbInterface()))
            runCatching { ReflectionHelpers.setField(it, "mDeviceId", deviceId) }
        }

    private fun tiqiaaDevice(name: String = "/dev/bus/usb/001/099"): UsbDevice =
        Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
            ReflectionHelpers.setField(it, "mProductId", UsbDeviceFilter.TIQIAA_PID)
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(usbInterface()))
        }

    private fun elkSmartDevice(name: String = "/dev/bus/usb/001/098"): UsbDevice =
        Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", UsbDeviceFilter.ELKSMART_VID)
            ReflectionHelpers.setField(it, "mProductId", 0x0131)
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(usbInterface()))
        }

    @Test
    fun usbSerialLearnerDetectsBusyByTypeNotLocalizedMessage() = runBlocking {
        val settings = SerialIrSettings(module = SerialIrModule.YS_IRTM, baudRate = 9600)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holderPort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    entered.countDown()
                    release.await(3, TimeUnit.SECONDS)
                    return 0
                }
            }
            override fun closeQuietly() = Unit
        }
        val holder = UsbSerialIrLearner(settings, holderPort, resetSettleMs = 0L, pollDelayMs = 1L)
        val contender = UsbSerialIrLearner(settings, holderPort, resetSettleMs = 0L, pollDelayMs = 1L)
        val job = launch(Dispatchers.IO) { holder.startLearning(timeoutSeconds = 5) }
        val prevResolver = AppStrings.setResourceResolverForTests(PackagedStringResources("en"))
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val busyResult = contender.startLearning(timeoutSeconds = 2)
            assertTrue(busyResult.isFailure)
            assertTrue(busyResult.exceptionOrNull() is UsbBusyException)
            assertEquals(
                LearningErrorReason.USB_BUSY,
                (contender.state.value as LearningState.Error).reason
            )
        } finally {
            AppStrings.setResourceResolverForTests(prevResolver)
            release.countDown()
            holder.cancel()
            job.join()
            holder.close()
            contender.close()
        }

        // Same localized msg_usb_busy text thrown as plain IllegalStateException must NOT classify as USB_BUSY.
        val spoofedMessagePort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    throw IllegalStateException(AppStrings.get(R.string.msg_usb_busy))
                }
            }
            override fun closeQuietly() = Unit
        }
        val spoofedLearner = UsbSerialIrLearner(settings, spoofedMessagePort, resetSettleMs = 0L, pollDelayMs = 1L)
        try {
            val res = spoofedLearner.startLearning(timeoutSeconds = 2)
            assertTrue(res.isFailure)
            assertEquals(
                LearningErrorReason.USB_LEARNING_FAILED,
                (spoofedLearner.state.value as LearningState.Error).reason
            )
        } finally {
            spoofedLearner.close()
        }
    }

    @Test
    fun usbSerialLearnerCancelDuringDecodeCannotOverwriteStateToCaptured() = runBlocking {
        // 1. YS-IRTM: cancel fires while read() is returning a complete valid 3-byte NEC frame.
        val ysSettings = SerialIrSettings(module = SerialIrModule.YS_IRTM, baudRate = 9600)
        var ysDelivered = false
        lateinit var ysLearner: UsbSerialIrLearner
        val ysPort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    if (timeoutMs == 10) return 0 // drainInput
                    if (!ysDelivered) {
                        ysDelivered = true
                        ysLearner.cancel()
                        buffer[0] = 0x00
                        buffer[1] = 0xFF.toByte()
                        buffer[2] = 0x45
                        return 3
                    }
                    return 0
                }
            }
            override fun closeQuietly() = Unit
        }
        ysLearner = UsbSerialIrLearner(ysSettings, ysPort, resetSettleMs = 0L, pollDelayMs = 1L)
        try {
            val res = ysLearner.startLearning(timeoutSeconds = 5)
            assertTrue("Cancelled YS-IRTM capture must fail", res.isFailure)
            assertEquals(LearningState.Idle, ysLearner.state.value)
        } finally {
            ysLearner.close()
        }

        // 2. IR Toy: cancel fires while read() delivers the final terminator ticks.
        val irToySettings = SerialIrSettings(module = SerialIrModule.IR_TOY, baudRate = 115200)
        val payload = IrToyProtocol.encode(IrProtocolEncoder.encodeNec(IrSignal.Nec(0x12, 0x34)))
        var handshakeOffset = 0
        val handshake = "S01".toByteArray(Charsets.US_ASCII)
        var payloadDelivered = false
        lateinit var irToyLearner: UsbSerialIrLearner
        val irToyPort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    if (timeoutMs == 10) return 0 // drainInput
                    if (handshakeOffset < handshake.size) {
                        val n = handshake.size - handshakeOffset
                        handshake.copyInto(buffer, 0, handshakeOffset, handshake.size)
                        handshakeOffset += n
                        return n
                    }
                    if (!payloadDelivered) {
                        payloadDelivered = true
                        irToyLearner.cancel()
                        payload.copyInto(buffer)
                        return payload.size
                    }
                    return 0
                }
            }
            override fun closeQuietly() = Unit
        }
        irToyLearner = UsbSerialIrLearner(irToySettings, irToyPort, resetSettleMs = 0L, pollDelayMs = 1L)
        try {
            val res = irToyLearner.startLearning(timeoutSeconds = 5)
            assertTrue("Cancelled IR Toy capture must fail", res.isFailure)
            assertEquals(LearningState.Idle, irToyLearner.state.value)
        } finally {
            irToyLearner.close()
        }
    }

    @Test
    fun monotonicClocksHandleNegativeStartAndWraparoundAcrossUsbLearners() = runBlocking {
        // 1. UsbSerialIrLearner idle-gap finalization works with negative monotonic timestamps.
        val irToySettings = SerialIrSettings(module = SerialIrModule.IR_TOY, baudRate = 115200)
        val withoutSentinel = IrToyProtocol.encode(IrProtocolEncoder.encodeNec(IrSignal.Nec(0x12, 0x34)))
            .let { it.copyOf(it.size - 2) }
        val negClock = AtomicLong(-10_000L)
        var sentHandshake = false
        var sentPayload = false
        val serialIdlePort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    if (timeoutMs == 10) return 0
                    if (!sentHandshake) {
                        sentHandshake = true
                        "S01".toByteArray(Charsets.US_ASCII).copyInto(buffer)
                        return 3
                    }
                    if (!sentPayload) {
                        sentPayload = true
                        withoutSentinel.copyInto(buffer)
                        return withoutSentinel.size
                    }
                    negClock.addAndGet(250L)
                    return 0
                }
            }
            override fun closeQuietly() = Unit
        }
        val serialIdleLearner = UsbSerialIrLearner(
            settings = irToySettings,
            port = serialIdlePort,
            clockMs = negClock::get,
            resetSettleMs = 0L,
            irToyIdleGapMs = 200L,
            pollDelayMs = 1L
        )
        try {
            val signal = serialIdleLearner.startLearning(timeoutSeconds = 5).getOrThrow()
            assertEquals(38_000, signal.frequencyHz)
            assertTrue(serialIdleLearner.state.value is LearningState.Captured)
        } finally {
            serialIdleLearner.close()
        }

        // 2. UsbSerialIrLearner timeout survives Long.MAX_VALUE wraparound.
        val wrapClock = AtomicLong(Long.MAX_VALUE - 500L)
        var ysDrained = false
        val wrapPort = object : CloseableSerialPort {
            override val io = object : SerialPortIo {
                override fun write(data: ByteArray, timeoutMs: Int) = Unit
                override fun read(buffer: ByteArray, timeoutMs: Int): Int {
                    if (!ysDrained && timeoutMs == 10) {
                        ysDrained = true
                        return 0
                    }
                    wrapClock.addAndGet(600L)
                    return 0
                }
            }
            override fun closeQuietly() = Unit
        }
        val wrapSerialLearner = UsbSerialIrLearner(
            settings = SerialIrSettings(module = SerialIrModule.YS_IRTM, baudRate = 9600),
            port = wrapPort,
            clockMs = wrapClock::get,
            resetSettleMs = 0L,
            pollDelayMs = 1L
        )
        try {
            val res = wrapSerialLearner.startLearning(timeoutSeconds = 1)
            assertTrue(res.exceptionOrNull() is LearningTimeoutException)
            assertEquals(LearningState.Timeout, wrapSerialLearner.state.value)
        } finally {
            wrapSerialLearner.close()
        }

        // 3. TiqiaaUsbLearner timeout works with negative origin and Long.MAX_VALUE wraparound.
        for (startMs in listOf(-5_000L, Long.MAX_VALUE - 500L)) {
            val clock = AtomicLong(startMs)
            val device = tiqiaaDevice()
            val conn = ReflectionHelpers.callConstructor(
                UsbDeviceConnection::class.java,
                ClassParameter.from(UsbDevice::class.java, device)
            )
            RobustnessUsbConnectionShadow.reset()
            RobustnessUsbConnectionShadow.onRead = {
                clock.addAndGet(600L)
                -1
            }
            val learner = TiqiaaUsbLearner(
                device = device,
                connection = conn,
                claimedInterface = device.getInterface(0),
                outEndpoint = device.getInterface(0).getEndpoint(0),
                inEndpoint = device.getInterface(0).getEndpoint(1),
                clockMs = clock::get
            )
            try {
                val res = learner.startLearning(timeoutSeconds = 1)
                assertTrue(res.exceptionOrNull() is LearningTimeoutException)
                assertEquals(LearningState.Timeout, learner.state.value)
            } finally {
                learner.close()
            }
        }

        // 4. ElkSmartUsbLearner timeout works with negative origin and Long.MAX_VALUE wraparound.
        for (startMs in listOf(-5_000L, Long.MAX_VALUE - 500L)) {
            val clock = AtomicLong(startMs)
            val device = elkSmartDevice()
            val conn = ReflectionHelpers.callConstructor(
                UsbDeviceConnection::class.java,
                ClassParameter.from(UsbDevice::class.java, device)
            )
            RobustnessUsbConnectionShadow.reset()
            val authReply = ElkSmartProtocol.AUTHORIZE + byteArrayOf(0x70, 1)
            var authSent = false
            RobustnessUsbConnectionShadow.onRead = { buf ->
                if (!authSent) {
                    authSent = true
                    authReply.copyInto(buf)
                    authReply.size
                } else {
                    clock.addAndGet(600L)
                    -1
                }
            }
            val learner = ElkSmartUsbLearner(
                device = device,
                connection = conn,
                claimedInterface = device.getInterface(0),
                outEndpoint = device.getInterface(0).getEndpoint(0),
                inEndpoint = device.getInterface(0).getEndpoint(1),
                clockMs = clock::get
            )
            try {
                val res = learner.startLearning(timeoutSeconds = 1)
                assertTrue(res.exceptionOrNull() is LearningTimeoutException)
                assertEquals(LearningState.Timeout, learner.state.value)
            } finally {
                learner.close()
            }
        }
    }

    @Test
    fun irTransmitterManagerOffloadsCloseOnDetachAndReleaseAndCancelsOwnedScope() = runBlocking {
        // 1. Detach broadcast on main thread closes cached USB session off main/caller thread.
        val externalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val managerWithExternalScope = IrTransmitterManager(app, externalScope)
        try {
            val device = tiqiaaDevice()
            val closedOnDetach = CountDownLatch(1)
            val detachCloseThread = AtomicReference<Thread?>()
            RobustnessUsbConnectionShadow.reset()
            RobustnessUsbConnectionShadow.onClose = {
                detachCloseThread.set(Thread.currentThread())
                closedOnDetach.countDown()
            }
            val conn = ReflectionHelpers.callConstructor(
                UsbDeviceConnection::class.java,
                ClassParameter.from(UsbDevice::class.java, device)
            )
            @Suppress("UNCHECKED_CAST")
            val cache = ReflectionHelpers.getField<UsbKeepAliveCache<BaseManagedUsbSession>>(
                managerWithExternalScope.tiqiaaTransmitter,
                "sessionCache"
            )
            cache.release(
                BaseManagedUsbSession(UsbDeviceKey.from(device), conn, device.getInterface(0)),
                keepAlive = true
            )

            val receiver = ReflectionHelpers.getField<BroadcastReceiver>(managerWithExternalScope, "usbReceiver")
            val callerThread = Thread.currentThread()
            receiver.onReceive(
                app,
                Intent(UsbManager.ACTION_USB_DEVICE_DETACHED).putExtra(UsbManager.EXTRA_DEVICE, device)
            )

            assertTrue("Detach must close cached USB session", closedOnDetach.await(3, TimeUnit.SECONDS))
            assertTrue("Detach close must not run on caller thread", detachCloseThread.get() !== callerThread)
            assertTrue("Detach close must not run on main thread", detachCloseThread.get() !== Looper.getMainLooper().thread)

            managerWithExternalScope.release()
            assertTrue("External scope must remain active after release", externalScope.isActive)
        } finally {
            externalScope.coroutineContext[Job]?.cancelAndJoin()
        }

        // 2. release() on self-owned scope cancels the scope and closes cached USB session off caller thread.
        val ownedManager = IrTransmitterManager(app)
        val ownedScope = IrTransmitterManager::class.java.getDeclaredField("scope").run {
            isAccessible = true
            get(ownedManager) as CoroutineScope
        }
        val device = tiqiaaDevice("/dev/bus/usb/001/097")
        val closedOnRelease = CountDownLatch(1)
        val releaseCloseThread = AtomicReference<Thread?>()
        RobustnessUsbConnectionShadow.reset()
        RobustnessUsbConnectionShadow.onClose = {
            releaseCloseThread.set(Thread.currentThread())
            closedOnRelease.countDown()
        }
        val conn = ReflectionHelpers.callConstructor(
            UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, device)
        )
        @Suppress("UNCHECKED_CAST")
        val cache = ReflectionHelpers.getField<UsbKeepAliveCache<BaseManagedUsbSession>>(
            ownedManager.tiqiaaTransmitter,
            "sessionCache"
        )
        cache.release(
            BaseManagedUsbSession(UsbDeviceKey.from(device), conn, device.getInterface(0)),
            keepAlive = true
        )

        val callerThread = Thread.currentThread()
        ownedManager.release()

        assertFalse("Self-owned scope must be cancelled on release", ownedScope.isActive)
        assertTrue("release() must close cached USB session", closedOnRelease.await(3, TimeUnit.SECONDS))
        assertTrue("release() close must not run on caller thread", releaseCloseThread.get() !== callerThread)
        assertTrue("release() close must not run on main thread", releaseCloseThread.get() !== Looper.getMainLooper().thread)
    }

    @Test
    fun productNameExceptionsDoNotAbortSerialDeviceScanning() = runBlocking {
        val badSecDevice = ch340Device("/dev/bus/usb/001/001", 1, "Broken Sec", "BAD-1")
        val badRunDevice = ch340Device("/dev/bus/usb/001/002", 2, "Broken Runtime", "BAD-2")
        val healthyDevice = ch340Device("/dev/bus/usb/001/003", 3, "Healthy CH340", "HEALTHY-SN")
        RobustnessUsbDeviceShadow.productNameFailures[badSecDevice.deviceName] = SecurityException("denied")
        RobustnessUsbDeviceShadow.productNameFailures[badRunDevice.deviceName] = RuntimeException("binder failed")
        usbShadow.devices[badSecDevice.deviceName] = badSecDevice
        usbShadow.devices[badRunDevice.deviceName] = badRunDevice
        usbShadow.devices[healthyDevice.deviceName] = healthyDevice
        usbShadow.permissions[badSecDevice.deviceName] = true
        usbShadow.permissions[badRunDevice.deviceName] = true
        usbShadow.permissions[healthyDevice.deviceName] = true

        // 1. UsbSerialTransmitter keeps all devices and falls back cleanly for failing productName reads.
        val txScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transmitter = UsbSerialTransmitter(app, txScope)
        try {
            withTimeout(3_000) {
                transmitter.loaded.first { it }
                val listed = transmitter.devices.first { it.size == 3 }
                assertEquals(
                    listOf(badSecDevice.deviceName, badRunDevice.deviceName, healthyDevice.deviceName),
                    listed.map { it.deviceName }
                )
                assertTrue(listed.last().label.contains("Healthy CH340"))
                assertFalse(listed[0].label.contains("null"))
                assertFalse(listed[1].label.contains("null"))
            }
        } finally {
            transmitter.closeCachedSession()
            txScope.coroutineContext[Job]?.cancelAndJoin()
        }

        // 2. IrLearnerManager finishes scanning despite productName exceptions on earlier devices.
        SerialIrSettingsStore(settingsFile).write(
            SerialIrSettings(
                module = SerialIrModule.YS_IRTM,
                vendorId = healthyDevice.vendorId,
                productId = healthyDevice.productId,
                serialNumber = "HEALTHY-SN",
                baudRate = 9600
            )
        )
        val learnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val learnerManager = IrLearnerManager(
            context = app,
            scope = learnerScope,
            builtInLearnerProvider = { null },
            serialSettingsProvider = null,
            serialLearnerFactory = { _, _, _ -> null }
        )
        try {
            learnerManager.scanUsbDevices()
            withTimeout(3_000) {
                val ready = learnerManager.hardwareState.first { it is LearnerHardwareState.Ready }
                assertEquals(LearnerHardwareState.Ready(LearnerType.USB_SERIAL, healthyDevice.deviceName), ready)
            }
        } finally {
            learnerManager.unregisterReceiver()
            learnerScope.coroutineContext[Job]?.cancelAndJoin()
        }
    }
}

@Implements(UsbManager::class)
class RobustnessUsbManagerShadow {
    val devices = ConcurrentHashMap<String, UsbDevice>()
    val permissions = ConcurrentHashMap<String, Boolean>()

    fun reset() {
        devices.clear()
        permissions.clear()
    }

    @Implementation
    fun getDeviceList(): HashMap<String, UsbDevice> = HashMap(devices)

    @Implementation
    fun hasPermission(device: UsbDevice): Boolean = permissions[device.deviceName] == true
}

@Implements(UsbDevice::class)
class RobustnessUsbDeviceShadow {
    @RealObject
    lateinit var realDevice: UsbDevice

    companion object {
        val productNameFailures = ConcurrentHashMap<String, RuntimeException>()
        val serialNumbers = ConcurrentHashMap<String, String>()
    }

    @Implementation
    fun getProductName(): String? {
        val name = ReflectionHelpers.getField<String?>(realDevice, "mName")
        if (name != null) {
            productNameFailures[name]?.let { throw it }
        }
        return ReflectionHelpers.getField(realDevice, "mProductName")
    }

    @Implementation
    fun getSerialNumber(): String? {
        val name = ReflectionHelpers.getField<String?>(realDevice, "mName")
        return if (name != null) serialNumbers[name] else null
    }
}

@Implements(UsbDeviceConnection::class)
class RobustnessUsbConnectionShadow {
    companion object {
        @Volatile var onRead: ((ByteArray) -> Int)? = null
        @Volatile var onClose: (() -> Unit)? = null
        private val drainReturned = AtomicInteger(0)

        fun reset() {
            onRead = null
            onClose = null
            drainReturned.set(0)
        }
    }

    @Implementation
    fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, length: Int, timeout: Int): Int {
        if (endpoint.direction == UsbConstants.USB_DIR_OUT) return length
        if (timeout <= 20 && drainReturned.getAndIncrement() < 1) return -1
        return onRead?.invoke(buffer) ?: -1
    }

    @Implementation
    fun releaseInterface(intf: UsbInterface): Boolean = true

    @Implementation
    fun close() {
        onClose?.invoke()
    }
}
