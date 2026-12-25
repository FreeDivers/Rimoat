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
import org.qinyan.rimoat.hardware.learning.UsbDeviceReceiver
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
import java.util.concurrent.atomic.AtomicInteger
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
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, device)
            )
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
                        receiver.onReceive(
                            app,
                            Intent(UsbPermissionController.ACTION).putExtra(UsbManager.EXTRA_DEVICE, devices[i % devices.size])
                        )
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

    @Test
    fun usbDeviceReceiverSupportsMultipleListenersWithoutOverwritingAndIsolatesLegacySlot() {
        val firstHits = AtomicInteger(0)
        val secondHits = AtomicInteger(0)
        val legacyHits = AtomicInteger(0)
        val first: () -> Unit = { firstHits.incrementAndGet() }
        val second: () -> Unit = { secondHits.incrementAndGet() }
        val failing: () -> Unit = { error("Simulated listener error") }
        val legacy: () -> Unit = { legacyHits.incrementAndGet() }

        val previousLegacy = UsbDeviceReceiver.onDeviceEvent
        try {
            UsbDeviceReceiver.addListener(failing)
            UsbDeviceReceiver.addListener(first)
            UsbDeviceReceiver.addListener(second)
            UsbDeviceReceiver.onDeviceEvent = legacy

            UsbDeviceReceiver().onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED))
            assertEquals(1, firstHits.get())
            assertEquals(1, secondHits.get())
            assertEquals(1, legacyHits.get())

            // Clearing legacy callback must not wipe listeners registered via addListener.
            UsbDeviceReceiver.onDeviceEvent = null
            UsbDeviceReceiver.notifyDeviceEvent()
            assertEquals(2, firstHits.get())
            assertEquals(2, secondHits.get())
            assertEquals(1, legacyHits.get())

            // Removing one listener keeps remaining listeners active.
            UsbDeviceReceiver.removeListener(first)
            UsbDeviceReceiver.notifyDeviceEvent()
            assertEquals(2, firstHits.get())
            assertEquals(3, secondHits.get())
        } finally {
            UsbDeviceReceiver.removeListener(failing)
            UsbDeviceReceiver.removeListener(first)
            UsbDeviceReceiver.removeListener(second)
            UsbDeviceReceiver.onDeviceEvent = previousLegacy
        }
    }

    @Test
    fun usbDeviceReceiverHandlesConcurrentListenerMutationAndDispatch() {
        val executor = Executors.newFixedThreadPool(3)
        val failure = AtomicReference<Throwable?>(null)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(3)
        val registered = CopyOnWriteArrayList<() -> Unit>()
        try {
            executor.execute {
                try {
                    startLatch.await()
                    repeat(200) {
                        val listener: () -> Unit = {}
                        registered.add(listener)
                        UsbDeviceReceiver.addListener(listener)
                        UsbDeviceReceiver.removeListener(listener)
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
                    repeat(200) {
                        UsbDeviceReceiver.notifyDeviceEvent()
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
                    repeat(200) {
                        UsbDeviceReceiver().onReceive(app, Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED))
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneLatch.countDown()
                }
            }

            startLatch.countDown()
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent UsbDeviceReceiver dispatch failed", it) }
        } finally {
            registered.forEach { UsbDeviceReceiver.removeListener(it) }
            executor.shutdownNow()
        }
    }

    @Test
    fun persistentAndAttachActivityPermissionsRefreshControllerAndClearPriorDenial() {
        val now = AtomicLong(1_000L)
        val changes = AtomicInteger(0)
        val device = fakeTiqiaaDevice()
        shadowUsb.devices[device.deviceName] = device
        shadowUsb.permissions[device.deviceName] = false

        val controller = UsbPermissionController(
            context = app,
            onChanged = { changes.incrementAndGet() },
            uptimeMillis = { now.get() }
        )
        try {
            // Initial request denied via permission broadcast.
            controller.request(device.deviceName)
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, device)
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val deniedState = controller.devices.value.single()
            assertTrue(deniedState.denied)
            assertFalse(deniedState.granted)

            // User grants persistent "Always allow" via system attach dialog -> UsbAttachActivity notifies receiver.
            val beforeAttachChanges = changes.get()
            shadowUsb.permissions[device.deviceName] = true
            UsbDeviceReceiver.notifyDeviceEvent()

            val grantedState = controller.devices.value.single()
            assertTrue(grantedState.granted)
            assertFalse(grantedState.denied)
            assertFalse(grantedState.pending)
            assertEquals(beforeAttachChanges + 1, changes.get())

            // Requesting an already persistently-granted device notifies immediately without popping a new dialog.
            val requestsBefore = shadowUsb.requested.size
            controller.request(device.deviceName)
            assertEquals(requestsBefore, shadowUsb.requested.size)
            assertEquals(beforeAttachChanges + 2, changes.get())
        } finally {
            controller.close()
        }

        // After close(), receiver notifications no longer trigger callbacks.
        val afterCloseChanges = changes.get()
        UsbDeviceReceiver.notifyDeviceEvent()
        assertEquals(afterCloseChanges, changes.get())
    }

    @Test
    fun mismatchedNullOrIdlePermissionBroadcastsAreIgnored() {
        val now = AtomicLong(1_000L)
        val changes = AtomicInteger(0)
        val deviceA = fakeTiqiaaDevice("/dev/bus/usb/001/001", "Tiqiaa A")
        val deviceB = fakeTiqiaaDevice("/dev/bus/usb/001/002", "Tiqiaa B")
        val nullNameDevice = Shadow.newInstanceOf(UsbDevice::class.java).also { dev ->
            ReflectionHelpers.setField(dev, "mName", null)
            ReflectionHelpers.setField(dev, "mVendorId", UsbDeviceFilter.TIQIAA_VID_SILABS)
            ReflectionHelpers.setField(dev, "mProductId", UsbDeviceFilter.TIQIAA_PID)
        }
        val emptyNameDevice = fakeTiqiaaDevice("", "Empty")
        shadowUsb.devices[deviceA.deviceName] = deviceA
        shadowUsb.devices[deviceB.deviceName] = deviceB
        shadowUsb.permissions[deviceA.deviceName] = false
        shadowUsb.permissions[deviceB.deviceName] = false

        val controller = UsbPermissionController(
            context = app,
            onChanged = { changes.incrementAndGet() },
            uptimeMillis = { now.get() }
        )
        try {
            // No active pending request: broadcast for deviceA must be ignored.
            val beforeIdle = changes.get()
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, deviceA)
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(beforeIdle, changes.get())
            assertTrue(controller.devices.value.none { it.denied })

            // Request permission for deviceA.
            controller.request(deviceA.deviceName)
            val afterRequest = changes.get()
            assertTrue(controller.devices.value.first { it.deviceName == deviceA.deviceName }.pending)

            // Missing EXTRA_DEVICE, null/empty deviceName, and unrelated deviceB must all be ignored.
            app.sendBroadcast(Intent(UsbPermissionController.ACTION).setPackage(app.packageName))
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, nullNameDevice)
            )
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, emptyNameDevice)
            )
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, deviceB)
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(afterRequest, changes.get())
            val stateA = controller.devices.value.first { it.deviceName == deviceA.deviceName }
            val stateB = controller.devices.value.first { it.deviceName == deviceB.deviceName }
            assertTrue(stateA.pending)
            assertFalse(stateA.denied)
            assertFalse(stateB.pending)
            assertFalse(stateB.denied)

            // Matching broadcast for deviceA settles only deviceA.
            app.sendBroadcast(
                Intent(UsbPermissionController.ACTION)
                    .setPackage(app.packageName)
                    .putExtra(UsbManager.EXTRA_DEVICE, deviceA)
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(afterRequest + 1, changes.get())
            val settledA = controller.devices.value.first { it.deviceName == deviceA.deviceName }
            val settledB = controller.devices.value.first { it.deviceName == deviceB.deviceName }
            assertFalse(settledA.pending)
            assertTrue(settledA.denied)
            assertFalse(settledB.denied)
        } finally {
            controller.close()
        }
    }
}
