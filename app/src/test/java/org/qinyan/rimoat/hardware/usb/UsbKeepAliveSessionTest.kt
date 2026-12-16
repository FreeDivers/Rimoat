package org.qinyan.rimoat.hardware.usb

import android.app.Application
import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Parcelable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.ElkSmartProtocol
import org.qinyan.rimoat.hardware.learning.IrLearner
import org.qinyan.rimoat.hardware.learning.LazyUsbLearner
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [KeepAliveUsbManagerShadow::class, KeepAliveUsbConnectionShadow::class]
)
class UsbKeepAliveSessionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val usb get() = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val manager get() = Shadow.extract<KeepAliveUsbManagerShadow>(usb)

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        manager.reset()
    }

    private fun buildDevice(name: String, deviceId: Int, vid: Int, pid: Int): UsbDevice {
        val endpoints = listOf(1, 0x81).map { address ->
            ReflectionHelpers.callConstructor(
                UsbEndpoint::class.java,
                ClassParameter.from(Int::class.javaPrimitiveType, address),
                ClassParameter.from(Int::class.javaPrimitiveType, UsbConstants.USB_ENDPOINT_XFER_BULK),
                ClassParameter.from(Int::class.javaPrimitiveType, 64),
                ClassParameter.from(Int::class.javaPrimitiveType, 1)
            )
        }
        val intf = ReflectionHelpers.callConstructor(
            UsbInterface::class.java,
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, "fixture"),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(Int::class.javaPrimitiveType, 0)
        ).also { ReflectionHelpers.setField(it, "mEndpoints", endpoints.toTypedArray<Parcelable>()) }

        return Shadow.newInstanceOf(UsbDevice::class.java).also {
            ReflectionHelpers.setField(it, "mName", name)
            ReflectionHelpers.setField(it, "mVendorId", vid)
            ReflectionHelpers.setField(it, "mProductId", pid)
            ReflectionHelpers.setField(it, "mInterfaces", arrayOf(intf))
            runCatching { ReflectionHelpers.setField(it, "mDeviceId", deviceId) }
        }
    }

    private fun elkSmartDevice(name: String = "usb-elk-1") =
        buildDevice(name, 101, UsbDeviceFilter.ELKSMART_VID, 0x0131)

    private fun tiqiaaDevice(name: String = "usb-tiqiaa-1") =
        buildDevice(name, 202, UsbDeviceFilter.TIQIAA_VID_SILABS, UsbDeviceFilter.TIQIAA_PID)

    private fun sampleRaw() = IrSignal.Raw(38_000, intArrayOf(9000, 4500, 560, 560))

    @Test
    fun elkSmartRapidTransmitsReuseConnectionAndProbeOnce() = runBlocking {
        val device = elkSmartDevice()
        manager.devices[device.deviceName] = device
        val attempt = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART)
        manager.attempts.add(attempt)

        val transmitter = ElkSmartUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            repeat(5) {
                transmitter.transmit(sampleRaw()).getOrThrow()
            }
            assertEquals(1, manager.openCalls)
            assertEquals(listOf(0), attempt.claims)
            assertEquals(1, attempt.elkSmartProbeCount.get())
            assertTrue(attempt.releases.isEmpty())
            assertEquals(0, attempt.closes.get())
            assertTrue(transmitter.hasCachedSession())
        } finally {
            transmitter.closeCachedSession()
        }
        assertEquals(listOf(0), attempt.releases)
        assertEquals(1, attempt.closes.get())
    }

    @Test
    fun tiqiaaRapidTransmitsReuseConnection() = runBlocking {
        val device = tiqiaaDevice()
        manager.devices[device.deviceName] = device
        val attempt = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        manager.attempts.add(attempt)

        val transmitter = TiqiaaUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            repeat(5) {
                transmitter.transmit(sampleRaw()).getOrThrow()
            }
            assertEquals(1, manager.openCalls)
            assertEquals(listOf(0), attempt.claims)
            assertEquals(5, attempt.writes.size)
            assertTrue(attempt.releases.isEmpty())
            assertEquals(0, attempt.closes.get())
            assertTrue(transmitter.hasCachedSession())
        } finally {
            transmitter.closeCachedSession()
        }
        assertEquals(listOf(0), attempt.releases)
        assertEquals(1, attempt.closes.get())
    }

    @Test
    fun idleTimeoutAutomaticallyClosesSessionAndNextTransmitOpensFresh() = runBlocking {
        val elkDevice = elkSmartDevice()
        manager.devices[elkDevice.deviceName] = elkDevice
        val closedLatch = CountDownLatch(1)
        val first = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART, onClose = { closedLatch.countDown() })
        val second = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART)
        manager.attempts.addAll(listOf(first, second))

        val transmitter = ElkSmartUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 80L)
        try {
            transmitter.transmit(sampleRaw()).getOrThrow()
            assertEquals(0, first.closes.get())
            assertTrue(transmitter.hasCachedSession())

            assertTrue("Idle timeout must automatically close cached USB connection", closedLatch.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(0), first.releases)
            assertEquals(1, first.closes.get())
            assertFalse(transmitter.hasCachedSession())

            transmitter.transmit(sampleRaw()).getOrThrow()
            assertEquals(2, manager.openCalls)
            assertEquals(1, second.elkSmartProbeCount.get())
        } finally {
            transmitter.closeCachedSession()
        }
        assertEquals(1, second.closes.get())
    }

    @Test
    fun lazyUsbLearnerReleasesCachedTransmitSessionBeforeOpeningReceiver() = runBlocking {
        val elkDevice = elkSmartDevice()
        val tiqiaaDev = tiqiaaDevice()
        manager.devices[elkDevice.deviceName] = elkDevice
        manager.devices[tiqiaaDev.deviceName] = tiqiaaDev
        val elkAttempt = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART)
        val tiqiaaAttempt = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        manager.attempts.addAll(listOf(elkAttempt, tiqiaaAttempt))

        val elkTx = ElkSmartUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        val tiqiaaTx = TiqiaaUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            elkTx.transmit(sampleRaw()).getOrThrow()
            tiqiaaTx.transmit(sampleRaw()).getOrThrow()
            assertTrue(elkTx.hasCachedSession())
            assertTrue(tiqiaaTx.hasCachedSession())
            assertEquals(0, elkAttempt.closes.get())
            assertEquals(0, tiqiaaAttempt.closes.get())

            var releasedBeforeOpen = false
            val learner = LazyUsbLearner(elkDevice.deviceName, LearnerType.USB_ELKSMART) {
                releasedBeforeOpen = !elkTx.hasCachedSession() &&
                    !tiqiaaTx.hasCachedSession() &&
                    elkAttempt.closes.get() == 1 &&
                    tiqiaaAttempt.closes.get() == 1 &&
                    elkAttempt.releases == listOf(0) &&
                    tiqiaaAttempt.releases == listOf(0)
                object : IrLearner, AutoCloseable {
                    override val type = LearnerType.USB_ELKSMART
                    override val isAvailable = MutableStateFlow(true)
                    override val state = MutableStateFlow<LearningState>(LearningState.Idle)
                    override suspend fun startLearning(timeoutSeconds: Int): Result<IrSignal.Raw> {
                        val captured = sampleRaw()
                        state.value = LearningState.Captured(captured)
                        return Result.success(captured)
                    }
                    override fun cancel() {}
                    override fun close() {}
                }
            }
            try {
                assertTrue(learner.startLearning(3).isSuccess)
                assertTrue("Cached transmit sessions must close before LazyUsbLearner opens receiver", releasedBeforeOpen)
            } finally {
                learner.close()
            }
        } finally {
            elkTx.closeCachedSession()
            tiqiaaTx.closeCachedSession()
        }
    }

    @Test
    fun deviceDetachAndPermissionLossImmediatelyCloseCachedSessions() = runBlocking {
        val device = tiqiaaDevice()
        manager.devices[device.deviceName] = device
        val attempt1 = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        val attempt2 = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        manager.attempts.addAll(listOf(attempt1, attempt2))

        val transmitter = TiqiaaUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            transmitter.transmit(sampleRaw()).getOrThrow()
            assertTrue(transmitter.hasCachedSession())
            assertEquals(0, attempt1.closes.get())

            // 1. Detach immediately releases & closes cached connection.
            transmitter.onDeviceDetached(device.deviceName)
            assertFalse(transmitter.hasCachedSession())
            assertEquals(listOf(0), attempt1.releases)
            assertEquals(1, attempt1.closes.get())

            // 2. Re-open then revoke permission: transmit fails and closes cached connection immediately.
            transmitter.transmit(sampleRaw()).getOrThrow()
            assertEquals(2, manager.openCalls)
            assertEquals(0, attempt2.closes.get())

            manager.permitted = false
            val denied = transmitter.transmit(sampleRaw())
            assertTrue(denied.isFailure)
            assertEquals(app.getString(R.string.msg_usb_permission_missing), denied.exceptionOrNull()?.message)
            assertFalse(transmitter.hasCachedSession())
            assertEquals(listOf(0), attempt2.releases)
            assertEquals(1, attempt2.closes.get())
            assertEquals(2, manager.openCalls)
        } finally {
            transmitter.closeCachedSession()
        }
    }

    @Test
    fun ioErrorInvalidatesBrokenConnectionAndNextTransmitRecoversOnFreshConnection() = runBlocking {
        val elkDevice = elkSmartDevice()
        manager.devices[elkDevice.deviceName] = elkDevice
        val broken = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART)
        val fresh = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.ELKSMART)
        manager.attempts.addAll(listOf(broken, fresh))

        val elkTx = ElkSmartUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            elkTx.transmit(sampleRaw()).getOrThrow()
            assertEquals(1, manager.openCalls)
            assertEquals(0, broken.closes.get())

            // Inject write failure on the reused connection.
            broken.failNextWrite = true
            val failed = elkTx.transmit(sampleRaw())
            assertTrue(failed.isFailure)
            assertTrue(failed.exceptionOrNull() is IOException)
            assertFalse(elkTx.hasCachedSession())
            assertEquals(listOf(0), broken.releases)
            assertEquals(1, broken.closes.get())

            // Next transmit opens a brand-new connection, re-identifies, and succeeds.
            elkTx.transmit(sampleRaw()).getOrThrow()
            assertEquals(2, manager.openCalls)
            assertEquals(1, fresh.elkSmartProbeCount.get())
            assertTrue(elkTx.hasCachedSession())
        } finally {
            elkTx.closeCachedSession()
        }
        assertEquals(1, fresh.closes.get())

        // Repeat I/O error recovery test for Tiqiaa as well.
        manager.reset()
        val tiqiaaDev = tiqiaaDevice()
        manager.devices[tiqiaaDev.deviceName] = tiqiaaDev
        val tiqiaaBroken = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        val tiqiaaFresh = KeepAliveAttempt(mode = KeepAliveAttempt.Mode.TIQIAA)
        manager.attempts.addAll(listOf(tiqiaaBroken, tiqiaaFresh))

        val tiqiaaTx = TiqiaaUsbTransmitter(app, refreshImmediately = true, idleTimeoutMs = 5_000L)
        try {
            tiqiaaTx.transmit(sampleRaw()).getOrThrow()
            assertEquals(1, manager.openCalls)
            assertEquals(0, tiqiaaBroken.closes.get())

            tiqiaaBroken.failNextWrite = true
            val failed = tiqiaaTx.transmit(sampleRaw())
            assertTrue(failed.isFailure)
            assertTrue(failed.exceptionOrNull() is IOException)
            assertFalse(tiqiaaTx.hasCachedSession())
            assertEquals(listOf(0), tiqiaaBroken.releases)
            assertEquals(1, tiqiaaBroken.closes.get())

            tiqiaaTx.transmit(sampleRaw()).getOrThrow()
            assertEquals(2, manager.openCalls)
            assertTrue(tiqiaaTx.hasCachedSession())
        } finally {
            tiqiaaTx.closeCachedSession()
        }
        assertEquals(1, tiqiaaFresh.closes.get())
    }
}

class KeepAliveAttempt(
    val mode: Mode,
    private val onClose: () -> Unit = {}
) {
    enum class Mode { ELKSMART, TIQIAA }

    val claims = mutableListOf<Int>()
    val releases = mutableListOf<Int>()
    val writes = mutableListOf<ByteArray>()
    val pendingReads = ArrayDeque<ByteArray>()
    val elkSmartProbeCount = AtomicInteger(0)
    val closes = AtomicInteger(0)
    @Volatile var failNextWrite: Boolean = false
    private var tiqiaaSeq: Byte = 0

    fun handleWrite(data: ByteArray): Int {
        val copy = data.copyOf()
        writes.add(copy)
        if (failNextWrite) {
            failNextWrite = false
            return copy.size - 1
        }
        when (mode) {
            Mode.ELKSMART -> {
                if (copy.contentEquals(ElkSmartProtocol.AUTHORIZE)) {
                    elkSmartProbeCount.incrementAndGet()
                    pendingReads.add(ElkSmartProtocol.AUTHORIZE + byteArrayOf(0x70, 0x01))
                }
            }
            Mode.TIQIAA -> {
                if (copy.size >= 8 && copy[4].toInt() == 1) {
                    tiqiaaSeq = copy[7]
                }
                if (copy.size >= 5 && copy[4] == copy[3]) {
                    val ack = ByteArray(63) { 0x5F }
                    byteArrayOf(
                        1, 10, 6, 1, 1,
                        0x53, 0x54, tiqiaaSeq, 0x4F, 9, 0x45, 0x4E
                    ).copyInto(ack)
                    pendingReads.add(ack)
                }
            }
        }
        return copy.size
    }

    fun handleRead(buffer: ByteArray): Int {
        val reply = pendingReads.removeFirstOrNull() ?: return -1
        reply.copyInto(buffer)
        return reply.size
    }

    fun markClosed() {
        closes.incrementAndGet()
        onClose()
    }
}

@Implements(UsbManager::class)
class KeepAliveUsbManagerShadow {
    val devices = hashMapOf<String, UsbDevice>()
    val attempts = mutableListOf<KeepAliveAttempt>()
    var openCalls: Int = 0
    @Volatile var permitted: Boolean = true

    fun reset() {
        devices.clear()
        attempts.clear()
        openCalls = 0
        permitted = true
    }

    @Implementation
    fun getDeviceList(): HashMap<String, UsbDevice> = HashMap(devices)

    @Implementation
    fun hasPermission(device: UsbDevice): Boolean = permitted && devices.containsKey(device.deviceName)

    @Implementation
    fun openDevice(device: UsbDevice): UsbDeviceConnection? {
        val attempt = attempts.getOrNull(openCalls++) ?: return null
        return ReflectionHelpers.callConstructor(
            UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, device)
        ).also {
            Shadow.extract<KeepAliveUsbConnectionShadow>(it).attempt = attempt
        }
    }
}

@Implements(UsbDeviceConnection::class)
class KeepAliveUsbConnectionShadow {
    lateinit var attempt: KeepAliveAttempt

    @Implementation
    fun claimInterface(intf: UsbInterface, force: Boolean): Boolean {
        attempt.claims.add(intf.id)
        return true
    }

    @Implementation
    fun bulkTransfer(endpoint: UsbEndpoint, buffer: ByteArray, length: Int, timeout: Int): Int {
        return if (endpoint.direction == UsbConstants.USB_DIR_OUT) {
            attempt.handleWrite(buffer.copyOf(length))
        } else {
            attempt.handleRead(buffer)
        }
    }

    @Implementation
    fun releaseInterface(intf: UsbInterface): Boolean {
        attempt.releases.add(intf.id)
        return true
    }

    @Implementation
    fun close() {
        attempt.markClosed()
    }
}
