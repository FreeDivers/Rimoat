package org.qinyan.rimoat.hardware

import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import org.qinyan.rimoat.hardware.learning.UsbDeviceReceiver
import org.qinyan.rimoat.hardware.serial.UsbUartProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbAccessState(
    val deviceName: String,
    val labelText: UiText,
    val granted: Boolean,
    val pending: Boolean = false,
    val denied: Boolean = false,
    val transmitterType: TransmitterType = TransmitterType.USB,
    val productName: String? = null
) {
    constructor(
        deviceName: String,
        label: String,
        granted: Boolean,
        pending: Boolean = false,
        denied: Boolean = false,
        transmitterType: TransmitterType = TransmitterType.USB,
        productName: String? = null
    ) : this(
        deviceName = deviceName,
        labelText = UiText.Dynamic(label),
        granted = granted,
        pending = pending,
        denied = denied,
        transmitterType = transmitterType,
        productName = productName
    )

    val label: String
        get() = AppStrings.resolve(labelText)
}

/** Permission discovery never opens or claims a USB interface. */
class UsbPermissionController internal constructor(
    private val context: Context,
    private val uptimeMillis: () -> Long = { SystemClock.uptimeMillis() },
    private val pendingTimeoutMs: Long = PENDING_TIMEOUT_MS,
    private val resumePendingTimeoutMs: Long = RESUME_PENDING_TIMEOUT_MS,
    refreshImmediately: Boolean = true,
    private val onChanged: () -> Unit
) {
    constructor(
        context: Context,
        refreshImmediately: Boolean = true,
        onChanged: () -> Unit
    ) : this(
        context = context,
        uptimeMillis = { SystemClock.uptimeMillis() },
        pendingTimeoutMs = PENDING_TIMEOUT_MS,
        resumePendingTimeoutMs = RESUME_PENDING_TIMEOUT_MS,
        refreshImmediately = refreshImmediately,
        onChanged = onChanged
    )
    companion object {
        const val ACTION = "org.qinyan.rimoat.USB_PERMISSION"
        const val PENDING_TIMEOUT_MS = 30_000L
        const val RESUME_PENDING_TIMEOUT_MS = 2_000L
    }

    private val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val _devices = MutableStateFlow<List<UsbAccessState>>(emptyList())
    val devices = _devices.asStateFlow()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingExpiryCheck = Runnable { refresh() }
    private var pendingName: String? = null
    private var pendingSinceUptimeMs: Long = 0L
    private var foregroundResumeSinceUptimeMs: Long = 0L
    private var closed = false
    private val deniedNames = mutableSetOf<String>()
    private val deviceEventListener: () -> Unit = {
        onDeviceEvent()
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val active = synchronized(this@UsbPermissionController) {
                if (closed) return@synchronized false
                onPermissionResult(intent)
            }
            if (active) onChanged()
        }
    }

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(ACTION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        UsbDeviceReceiver.addListener(deviceEventListener)
        if (refreshImmediately) refresh()
    }

    @Synchronized
    private fun clearPendingLocked() {
        pendingName = null
        pendingSinceUptimeMs = 0L
        foregroundResumeSinceUptimeMs = 0L
        mainHandler.removeCallbacks(pendingExpiryCheck)
    }

    @Synchronized
    private fun schedulePendingCheckLocked(delayMs: Long) {
        if (closed) return
        mainHandler.removeCallbacks(pendingExpiryCheck)
        mainHandler.postDelayed(pendingExpiryCheck, delayMs.coerceAtLeast(0L))
    }

    @Synchronized
    private fun clearExpiredPendingLocked(nowUptimeMs: Long, fromForegroundResume: Boolean) {
        if (pendingName == null) return
        val pendingElapsed = nowUptimeMs - pendingSinceUptimeMs
        if (pendingElapsed < 0L || pendingElapsed >= pendingTimeoutMs) {
            clearPendingLocked()
            return
        }
        if (fromForegroundResume && foregroundResumeSinceUptimeMs == 0L) {
            foregroundResumeSinceUptimeMs = nowUptimeMs
            val remainingTimeoutMs = (pendingTimeoutMs - pendingElapsed).coerceAtLeast(0L)
            schedulePendingCheckLocked(minOf(resumePendingTimeoutMs, remainingTimeoutMs))
            return
        }
        if (foregroundResumeSinceUptimeMs != 0L) {
            val resumeElapsed = nowUptimeMs - foregroundResumeSinceUptimeMs
            if (resumeElapsed < 0L || resumeElapsed >= resumePendingTimeoutMs) {
                clearPendingLocked()
            }
        }
    }

    private fun onDeviceEvent() {
        val active = synchronized(this) {
            if (closed) return@synchronized false
            refresh()
            true
        }
        if (active) onChanged()
    }

    private fun Intent.usbDeviceName(): String? = try {
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
        device?.deviceName?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }

    @Synchronized
    private fun onPermissionResult(intent: Intent?): Boolean {
        if (intent?.action == ACTION) {
            val activePending = pendingName ?: return false
            val broadcastDeviceName = intent.usbDeviceName() ?: return false
            if (broadcastDeviceName != activePending) return false
            val device = manager?.deviceList?.get(activePending)
            if (device != null && manager?.hasPermission(device) != true) {
                deniedNames.add(activePending)
            } else {
                deniedNames.remove(activePending)
            }
            clearPendingLocked()
            refresh()
            return true
        }
        refresh()
        return true
    }

    @Synchronized
    fun refresh(fromForegroundResume: Boolean = false) {
        val nowUptimeMs = uptimeMillis()
        clearExpiredPendingLocked(nowUptimeMs, fromForegroundResume)
        val connected = manager?.deviceList?.values.orEmpty()
            .filter { UsbDeviceFilter.isSupported(it) || UsbUartProtocol.isSerialDevice(it) }
            .sortedBy { it.deviceName }
        val names = connected.map { it.deviceName }.toSet()
        deniedNames.retainAll(names)
        val activePending = pendingName
        if (activePending != null) {
            val pendingDevice = connected.firstOrNull { it.deviceName == activePending }
            if (pendingDevice == null || manager?.hasPermission(pendingDevice) == true) {
                clearPendingLocked()
            }
        }
        _devices.value = connected.map { device ->
            val granted = manager?.hasPermission(device) == true
            if (granted) deniedNames.remove(device.deviceName)
            val rawProductName = try {
                device.productName?.trim()?.takeIf { it.isNotEmpty() }
            } catch (_: Throwable) {
                null
            }
            UsbAccessState(
                deviceName = device.deviceName,
                labelText = rawProductName?.let(UiText::Dynamic) ?: UiText.Resource(R.string.msg_usb_ir_device),
                granted = granted,
                pending = device.deviceName == pendingName,
                denied = !granted && device.deviceName in deniedNames,
                transmitterType = when {
                    UsbDeviceFilter.isTiqiaa(device) -> TransmitterType.USB_TIQIAA
                    UsbDeviceFilter.isElkSmart(device) -> TransmitterType.USB_ELKSMART
                    else -> TransmitterType.USB_SERIAL
                },
                productName = rawProductName ?: ""
            )
        }
    }

    fun request(deviceName: String) {
        val alreadyGranted = synchronized(this) {
            val usb = manager ?: return
            val nowUptimeMs = uptimeMillis()
            clearExpiredPendingLocked(nowUptimeMs, fromForegroundResume = false)
            if (pendingName != null) return
            val device = usb.deviceList[deviceName] ?: run { refresh(); return }
            if (usb.hasPermission(device)) {
                deniedNames.remove(deviceName)
                refresh()
                true
            } else {
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val reply = PendingIntent.getBroadcast(
                    context,
                    device.deviceId,
                    Intent(ACTION).setPackage(context.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable
                )
                pendingName = deviceName
                pendingSinceUptimeMs = nowUptimeMs
                foregroundResumeSinceUptimeMs = 0L
                deniedNames.remove(deviceName)
                schedulePendingCheckLocked(pendingTimeoutMs)
                refresh()
                try {
                    usb.requestPermission(device, reply)
                } catch (_: Exception) {
                    clearPendingLocked()
                    deniedNames.add(deviceName)
                    refresh()
                }
                false
            }
        }
        if (alreadyGranted) onChanged()
    }

    fun close() {
        synchronized(this) {
            closed = true
            mainHandler.removeCallbacks(pendingExpiryCheck)
        }
        UsbDeviceReceiver.removeListener(deviceEventListener)
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Receiver was already unregistered.
        }
    }
}
