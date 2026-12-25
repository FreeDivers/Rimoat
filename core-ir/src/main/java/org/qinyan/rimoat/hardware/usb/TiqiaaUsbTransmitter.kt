package org.qinyan.rimoat.hardware.usb

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitter
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbKeepAliveHolder
import org.qinyan.rimoat.hardware.UsbSessionAccess
import org.qinyan.rimoat.hardware.learning.UsbDeviceFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** USB transport validates complete writes and the matching device completion response. */
class TiqiaaUsbTransmitter internal constructor(
    context: Context,
    refreshImmediately: Boolean,
    idleTimeoutMs: Long,
    nanoTime: () -> Long = System::nanoTime
) : IrTransmitter, UsbKeepAliveHolder {
    constructor(
        context: Context,
        refreshImmediately: Boolean = true
    ) : this(context, refreshImmediately, UsbKeepAliveCache.DEFAULT_IDLE_TIMEOUT_MS)

    private class CachedSession(
        deviceKey: UsbDeviceKey,
        connection: UsbDeviceConnection,
        claimedInterface: UsbInterface,
        val outEp: UsbEndpoint,
        val inEp: UsbEndpoint
    ) : BaseManagedUsbSession(deviceKey, connection, claimedInterface) {
        val channel: UsbBulkChannel = object : UsbBulkChannel {
            override fun read(buffer: ByteArray, timeoutMs: Int) =
                connection.bulkTransfer(inEp, buffer, buffer.size, timeoutMs)
            override fun write(data: ByteArray, timeoutMs: Int) =
                connection.bulkTransfer(outEp, data, data.size, timeoutMs)
        }
    }

    private val usbManager by lazy { context.getSystemService(Context.USB_SERVICE) as? UsbManager }
    override val type = TransmitterType.USB_TIQIAA
    private val _isReady = MutableStateFlow(false)
    override val isReady = _isReady.asStateFlow()
    private val mutex = Mutex()
    private val sessionCache = UsbKeepAliveCache<CachedSession>(
        idleTimeoutMs = idleTimeoutMs,
        nanoTime = nanoTime
    )

    init {
        UsbSessionAccess.registerKeepAliveHolder(this)
        if (refreshImmediately) refreshState()
    }

    fun findDevice(devicesSnapshot: Collection<UsbDevice>? = null): UsbDevice? {
        val usb = usbManager ?: return null
        val devices = (devicesSnapshot ?: usb.deviceList.values).filter { UsbDeviceFilter.isTiqiaa(it) }
        return devices.firstOrNull { usb.hasPermission(it) } ?: devices.firstOrNull()
    }

    fun refreshState(devicesSnapshot: Collection<UsbDevice>? = null) {
        val authorizedDevice = runCatching {
            val usb = usbManager ?: return@runCatching null
            findDevice(devicesSnapshot)?.takeIf { usb.hasPermission(it) }
        }.getOrNull()
        _isReady.value = authorizedDevice != null
        sessionCache.invalidateIfDeviceChanged(authorizedDevice?.let(UsbDeviceKey::from))
    }

    fun onDeviceDetached(deviceName: String?) {
        sessionCache.invalidate(deviceName)
    }

    fun closeCachedSession() {
        sessionCache.invalidate(null)
    }

    override fun releaseKeepAlive(deviceName: String?) {
        sessionCache.invalidate(deviceName)
    }

    internal fun hasCachedSession(): Boolean = sessionCache.hasCachedSession()

    private fun openSession(usb: UsbManager, device: UsbDevice, deviceKey: UsbDeviceKey): CachedSession {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            val pair = usbEndpointPairs(intf).firstOrNull() ?: continue
            val connection = usb.openDevice(device) ?: error(AppStrings.get(R.string.msg_tview_open_failed))
            val claimed = try {
                connection.claimInterface(intf, true)
            } catch (t: Throwable) {
                try { connection.close() } catch (_: Throwable) {}
                throw t
            }
            if (!claimed) {
                try { connection.close() } catch (_: Throwable) {}
                continue
            }
            return CachedSession(
                deviceKey = deviceKey,
                connection = connection,
                claimedInterface = intf,
                outEp = pair.outEp,
                inEp = pair.inEp
            )
        }
        error(AppStrings.get(R.string.msg_tview_claim_failed))
    }

    override suspend fun transmit(signal: IrSignal): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val usb = usbManager ?: run {
                    sessionCache.invalidate(null)
                    error(AppStrings.get(R.string.msg_usb_manager_unavailable))
                }
                val device = findDevice() ?: run {
                    sessionCache.invalidate(null)
                    error(AppStrings.get(R.string.msg_tiqiaa_missing))
                }
                if (!usb.hasPermission(device)) {
                    sessionCache.invalidate(device.deviceName)
                    error(AppStrings.get(R.string.msg_usb_permission_missing))
                }
                val raw = when (signal) {
                    is IrSignal.Raw -> signal
                    is IrSignal.Nec -> {
                        require(signal.address in 0..65535 && signal.command in 0..255) { AppStrings.get(R.string.msg_nec_parameters_range) }
                        IrProtocolEncoder.encodeNec(signal)
                    }
                }
                // Validate input before opening a hardware connection.
                TiqiaaProtocolFormatter.buildTransmissionPayload(raw.frequencyHz, raw.patternMicros, 1)

                val deviceKey = UsbDeviceKey.from(device)
                val versionBeforeOpen = sessionCache.invalidationVersion()
                val session = sessionCache.borrow(deviceKey) ?: openSession(usb, device, deviceKey).also {
                    sessionCache.markActive(it, versionBeforeOpen)
                }
                var succeeded = false
                try {
                    TiqiaaSession(session.channel).transmit(raw)
                    succeeded = true
                    Result.success(Unit)
                } finally {
                    val stillPermitted = succeeded && runCatching { usb.hasPermission(device) }.getOrDefault(false)
                    sessionCache.release(session, keepAlive = stillPermitted)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
            finally { refreshState() }
        }
    }
}
