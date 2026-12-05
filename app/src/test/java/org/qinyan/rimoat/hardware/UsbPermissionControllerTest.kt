package org.qinyan.rimoat.hardware

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.i18n.AppStrings
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    shadows = [ControllerTestUsbManagerShadow::class]
)
class UsbPermissionControllerTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var shadowUsb: ControllerTestUsbManagerShadow

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        val usbManager = app.getSystemService(Context.USB_SERVICE) as UsbManager
        shadowUsb = Shadow.extract(usbManager)
        shadowUsb.reset()
    }

    private fun fakeTiqiaaDevice(
        deviceName: String = "/dev/bus/usb/001/001",
        productName: String = "Tiqiaa IR"
    ): UsbDevice = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
        ReflectionHelpers.setField(dev, "mName", deviceName)
        ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
        ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
        ReflectionHelpers.setField(dev, "mProductName", productName)
    }

    @Test
    fun pendingRequestExpiresAfterTimeoutAndAllowsRetry() {
        val now = AtomicLong(1_000L)
        val device = fakeTiqiaaDevice()
        shadowUsb.devices[device.deviceName] = device
        shadowUsb.permissions[device.deviceName] = false

        val controller = UsbPermissionController(
            context = app,
            onChanged = {},
            uptimeMillis = { now.get() },
            pendingTimeoutMs = 30_000L,
            resumePendingTimeoutMs = 2_000L
        )
        try {
            controller.request(device.deviceName)
            assertEquals(listOf(device.deviceName), shadowUsb.requested)
            assertTrue(controller.devices.value.single().pending)

            // Before timeout, duplicate request is ignored.
            now.addAndGet(29_999L)
            controller.request(device.deviceName)
            assertEquals(1, shadowUsb.requested.size)
            assertTrue(controller.devices.value.single().pending)

            // Once timeout elapses, refresh clears pending and retry succeeds.
            now.addAndGet(1L)
            controller.refresh()
            assertFalse(controller.devices.value.single().pending)

            controller.request(device.deviceName)
            assertEquals(2, shadowUsb.requested.size)
            assertTrue(controller.devices.value.single().pending)
        } finally {
            controller.close()
        }
    }

    @Test
    fun foregroundResumeKeepsPendingDuringGraceWindowSoLateDenialIsRecorded() {
        val now = AtomicLong(5_000L)
        val device = fakeTiqiaaDevice()
        shadowUsb.devices[device.deviceName] = device
        shadowUsb.permissions[device.deviceName] = false

        val controller = UsbPermissionController(
            context = app,
            onChanged = {},
            uptimeMillis = { now.get() },
            pendingTimeoutMs = 30_000L,
            resumePendingTimeoutMs = 2_000L
        )
        try {
            controller.request(device.deviceName)
            assertTrue(controller.devices.value.single().pending)

            // App resumes 5s after request, before the system permission broadcast arrives.
            now.addAndGet(5_000L)
            controller.refresh(fromForegroundResume = true)
            assertTrue(controller.devices.value.single().pending)

            // Broadcast arrives 100ms after onResume with permission still false -> marked denied.
            now.addAndGet(100L)
            app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val state = controller.devices.value.single()
            assertFalse(state.pending)
            assertTrue(state.denied)
            assertFalse(state.granted)
        } finally {
            controller.close()
        }
    }

    @Test
    fun foregroundResumeAutoClearsStalePendingAfterGraceThresholdWithoutBroadcast() {
        val now = AtomicLong(10_000L)
        val device = fakeTiqiaaDevice()
        shadowUsb.devices[device.deviceName] = device
        shadowUsb.permissions[device.deviceName] = false

        val controller = UsbPermissionController(
            context = app,
            onChanged = {},
            uptimeMillis = { now.get() },
            pendingTimeoutMs = 30_000L,
            resumePendingTimeoutMs = 2_000L
        )
        try {
            controller.request(device.deviceName)
            assertTrue(controller.devices.value.single().pending)

            // User dismissed system dialog without triggering broadcast; MainActivity.onResume fires.
            now.addAndGet(1_500L)
            controller.refresh(fromForegroundResume = true)
            assertTrue(controller.devices.value.single().pending)

            // Advance past short foreground resume threshold; scheduled check clears pending.
            now.addAndGet(2_000L)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000L))

            val state = controller.devices.value.single()
            assertFalse(state.pending)
            assertFalse(state.denied)

            // Subsequent authorization request is no longer deadlocked.
            controller.request(device.deviceName)
            assertEquals(2, shadowUsb.requested.size)
            assertTrue(controller.devices.value.single().pending)
        } finally {
            controller.close()
        }
    }

    @Test
    fun concurrentPermissionBroadcastsAndIoRefreshesDoNotRace() {
        val now = AtomicLong(1_000L)
        val devices = (1..4).map { idx -> fakeTiqiaaDevice("/dev/bus/usb/001/00$idx", "Tiqiaa $idx") }
        devices.forEach { dev ->
            shadowUsb.devices[dev.deviceName] = dev
            shadowUsb.permissions[dev.deviceName] = false
        }

        val controller = UsbPermissionController(
            context = app,
            onChanged = {},
            uptimeMillis = { now.get() }
        )
        val executor = Executors.newFixedThreadPool(3)
        val failure = AtomicReference<Throwable?>(null)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(3)

        try {
            executor.execute {
                try {
                    startLatch.await()
                    repeat(200) { i ->
                        controller.refresh(fromForegroundResume = i % 10 == 0)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }
            executor.execute {
                try {
                    startLatch.await()
                    repeat(200) { i ->
                        val name = devices[i % devices.size].deviceName
                        controller.request(name)
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }
            executor.execute {
                try {
                    startLatch.await()
                    repeat(200) { i ->
                        val name = devices[i % devices.size].deviceName
                        shadowUsb.permissions[name] = (i % 3 == 0)
                        // Directly invoke receiver on a separate thread to stress @Synchronized guard.
                        val receiverField = UsbPermissionController::class.java.getDeclaredField("receiver")
                        receiverField.isAccessible = true
                        val receiver = receiverField.get(controller) as android.content.BroadcastReceiver
                        receiver.onReceive(app, Intent(UsbPermissionController.ACTION))
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            startLatch.countDown()
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent access failed", it) }
        } finally {
            executor.shutdownNow()
            controller.close()
        }
    }
}

@Implements(UsbManager::class)
class ControllerTestUsbManagerShadow {
    val devices = ConcurrentHashMap<String, UsbDevice>()
    val permissions = ConcurrentHashMap<String, Boolean>()
    val requested = CopyOnWriteArrayList<String>()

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
