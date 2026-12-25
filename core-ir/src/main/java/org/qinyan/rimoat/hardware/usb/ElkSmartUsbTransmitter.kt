package org.qinyan.rimoat.hardware.usb

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import android.content.Context
import android.hardware.usb.UsbConstants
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
import java.io.IOException
import kotlin.math.abs

/**
 * USB IR transmitter for ElkSmart dongles with short-lived connection and firmware-subtype caching.
 */
class ElkSmartUsbTransmitter internal constructor(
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
        val inEp: UsbEndpoint,
        val subtype: ElkSmartProtocolFormatter.Subtype
    ) : BaseManagedUsbSession(deviceKey, connection, claimedInterface) {
        val channel: UsbBulkChannel = object : UsbBulkChannel {
            override fun read(buffer: ByteArray, timeoutMs: Int) =
                connection.bulkTransfer(inEp, buffer, buffer.size, timeoutMs)
            override fun write(data: ByteArray, timeoutMs: Int) =
                connection.bulkTransfer(outEp, data, data.size, timeoutMs)
        }
    }

    private val usbManager by lazy { context.getSystemService(Context.USB_SERVICE) as? UsbManager }
    override val type = TransmitterType.USB_ELKSMART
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
        val manager = usbManager ?: return null
        val candidates = (devicesSnapshot ?: manager.deviceList.values).filter { UsbDeviceFilter.isElkSmart(it) }
        return candidates.firstOrNull { manager.hasPermission(it) } ?: candidates.firstOrNull()
    }

    fun refreshState(devicesSnapshot: Collection<UsbDevice>? = null) {
        val authorizedDevice = runCatching {
            val manager = usbManager ?: return@runCatching null
            findDevice(devicesSnapshot)?.takeIf { manager.hasPermission(it) }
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

    private suspend fun openAndIdentifySession(
        usb: UsbManager,
        device: UsbDevice,
        deviceKey: UsbDeviceKey
    ): CachedSession {
        var lastError: Exception = IOException(AppStrings.get(R.string.msg_usb_endpoints_missing))
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            for (transferType in listOf(UsbConstants.USB_ENDPOINT_XFER_BULK, UsbConstants.USB_ENDPOINT_XFER_INT)) {
                for (pair in usbEndpointPairs(intf, transferType)) {
                    val out = pair.outEp
                    val input = pair.inEp
                    val connection = usb.openDevice(device)
                        ?: throw IOException(AppStrings.get(R.string.msg_elksmart_open_failed))
                    var claimed = false
                    var adopted = false
                    try {
                        claimed = connection.claimInterface(intf, true)
                        if (!claimed) {
                            lastError = IOException(AppStrings.get(R.string.msg_elksmart_claim_failed))
                            continue
                        }
                        val session = ElkSmartSession(object : UsbBulkChannel {
                            override fun read(buffer: ByteArray, timeoutMs: Int) =
                                connection.bulkTransfer(input, buffer, buffer.size, timeoutMs)
                            override fun write(data: ByteArray, timeoutMs: Int) =
                                connection.bulkTransfer(out, data, data.size, timeoutMs)
                        })
                        val subtype = try {
                            session.identify()
                        } catch (e: IOException) {
                            lastError = e
                            continue
                        }
                        adopted = true
                        return CachedSession(
                            deviceKey = deviceKey,
                            connection = connection,
                            claimedInterface = intf,
                            outEp = out,
                            inEp = input,
                            subtype = subtype
                        )
                    } finally {
                        if (!adopted) {
                            try { if (claimed) connection.releaseInterface(intf) }
                            catch (_: Throwable) {}
                            finally {
                                try { connection.close() } catch (_: Throwable) {}
                            }
                        }
                    }
                }
            }
        }
        throw lastError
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
                    error(AppStrings.get(R.string.msg_elksmart_missing))
                }
                if (!usb.hasPermission(device)) {
                    sessionCache.invalidate(device.deviceName)
                    error(AppStrings.get(R.string.msg_usb_permission_missing))
                }
                val raw = when (signal) {
                    is IrSignal.Raw -> signal.copy(patternMicros = signal.patternMicros.map(::abs).toIntArray())
                    is IrSignal.Nec -> {
                        require(signal.address in 0..65535 && signal.command in 0..255) {
                            AppStrings.get(R.string.msg_nec_parameters_range)
                        }
                        IrProtocolEncoder.encodeNec(signal)
                    }
                }
                // Pre-validate frequency, pulse positivity, total duration, and D552 dictionary size
                // before opening USB. D226 adds Huffman metadata overhead and can only be bounded after
                // session.identify() reports Subtype.D226 (rejecting here would falsely block valid D552 frames).
                ElkSmartProtocolFormatter.buildPayload(raw.frequencyHz, raw.patternMicros)

                val deviceKey = UsbDeviceKey.from(device)
                val versionBeforeOpen = sessionCache.invalidationVersion()
                val session = sessionCache.borrow(deviceKey) ?: openAndIdentifySession(usb, device, deviceKey).also {
                    sessionCache.markActive(it, versionBeforeOpen)
                }
                var succeeded = false
                try {
                    ElkSmartSession(session.channel).transmit(raw, session.subtype)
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
