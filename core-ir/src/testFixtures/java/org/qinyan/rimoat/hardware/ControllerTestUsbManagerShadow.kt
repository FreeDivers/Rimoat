package org.qinyan.rimoat.hardware

import android.app.PendingIntent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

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
