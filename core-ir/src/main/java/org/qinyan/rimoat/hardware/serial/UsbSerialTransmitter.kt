package org.qinyan.rimoat.hardware.serial

import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiTextException
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import org.qinyan.rimoat.data.SerialIrSettingsStore
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitter
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbKeepAliveHolder
import org.qinyan.rimoat.hardware.UsbSessionAccess
import org.qinyan.rimoat.hardware.usb.IdleTimerScheduler
import org.qinyan.rimoat.hardware.usb.ManagedUsbSession
import org.qinyan.rimoat.hardware.usb.SharedDaemonIdleScheduler
import org.qinyan.rimoat.hardware.usb.UsbDeviceKey
import org.qinyan.rimoat.hardware.usb.UsbKeepAliveCache
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** UART initialization is delegated to the bridge driver; IR framing is explicitly configured. */
class UsbSerialTransmitter internal constructor(
    context: Context,
    private val scope: CoroutineScope,
    idleTimeoutMs: Long,
    nanoTime: () -> Long = System::nanoTime,
    scheduler: IdleTimerScheduler = SharedDaemonIdleScheduler,
    private val portOpener: SerialPortOpener = SerialPortOpener.default,
    private val sessionFactory: (SerialPortIo) -> SerialIrSession = ::SerialIrSession
) : IrTransmitter, UsbKeepAliveHolder {
    constructor(context: Context, scope: CoroutineScope) : this(
        context = context,
        scope = scope,
        idleTimeoutMs = UsbKeepAliveCache.DEFAULT_IDLE_TIMEOUT_MS
    )

    private data class SerialSessionConfigKey(
        val module: SerialIrModule,
        val portIndex: Int,
        val baudRate: Int
    )

    private class CachedSerialSession(
        override val deviceKey: UsbDeviceKey,
        val configKey: SerialSessionConfigKey,
        private val port: CloseableSerialPort,
        val irSession: SerialIrSession
    ) : ManagedUsbSession {
        override fun closeQuietly() {
            port.closeQuietly()
        }
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val store by lazy { SerialIrSettingsStore(File(context.filesDir, "serial_ir.json")) }
    private val mutex = Mutex()
    private val connections = SerialConnections()
    private val sessionCache = UsbKeepAliveCache<CachedSerialSession>(
        idleTimeoutMs = idleTimeoutMs,
        nanoTime = nanoTime,
        scheduler = scheduler
    )
    private var selectedPath: String? = null
    private var initialized = false
    private var loadFailed = false
    override val type = TransmitterType.USB_SERIAL
    private val _isReady = MutableStateFlow(false)
    override val isReady = _isReady.asStateFlow()
    private val _settings = MutableStateFlow(SerialIrSettings())
    val settings = _settings.asStateFlow()
    private val _devices = MutableStateFlow<List<SerialDeviceOption>>(emptyList())
    val devices = _devices.asStateFlow()
    private val _status = MutableStateFlow<SerialTransmitterStatus>(SerialTransmitterStatus.Loading)
    val status = _status.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    val loaded = _loaded.asStateFlow()

    init {
        UsbSessionAccess.registerKeepAliveHolder(this)
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                loadSettingsLocked()
                refreshLocked()
            }
        }
    }

    private fun loadSettingsLocked() {
        if (!initialized) {
            try { _settings.value = store.read() }
            catch (_: Exception) { loadFailed = true }
            initialized = true
            _loaded.value = true
        }
    }

    fun refreshState() {
        scope.launch(Dispatchers.IO) {
            mutex.withLock {
                loadSettingsLocked()
                refreshLocked()
            }
        }
    }

    /** Waits until serial settings have been read from disk and hardware state refreshed once. */
    suspend fun awaitRefresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadSettingsLocked()
            refreshLocked()
        }
    }

    fun onDeviceDetached(deviceName: String?) {
        connections.detached(deviceName)
        sessionCache.invalidate(deviceName)
    }

    fun closeCachedSession() {
        sessionCache.invalidate(null)
    }

    override fun releaseKeepAlive(deviceName: String?) {
        sessionCache.invalidate(deviceName)
    }

    internal fun hasCachedSession(): Boolean = sessionCache.hasCachedSession()

    private fun connectedDevices(): List<SerialDeviceOption> = connections.snapshot(
        usbManager?.deviceList?.values.orEmpty().mapNotNull { device ->
            val driver = UsbUartProtocol.probe(device) ?: return@mapNotNull null
            val granted = usbManager?.hasPermission(device) == true
            val serial = if (granted) runCatching { device.serialNumber }.getOrNull() else null
            val productName = runCatching { device.productName?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
            SerialDeviceOption(device.deviceName,
                "${productName ?: driver.javaClass.simpleName} (${device.vendorId.toString(16).padStart(4, '0')}:${device.productId.toString(16).padStart(4, '0')})",
                device.vendorId, device.productId, driver.ports.size, granted, serial)
        }.sortedBy { it.deviceName }
    )

    private fun refreshLocked() {
        try {
            val connected = connectedDevices()
            if (connected.none { it.deviceName == selectedPath }) selectedPath = null
            _devices.value = connected
            val config = _settings.value
            val selected = selectSerialDevice(config, connected, selectedPath)
            val ready = initialized && !loadFailed && selected?.granted == true
            _isReady.value = ready
            val activeDeviceKey = if (ready && selected != null) {
                usbManager?.deviceList?.get(selected.deviceName)?.let(UsbDeviceKey::from)
            } else {
                null
            }
            sessionCache.invalidateIfDeviceChanged(activeDeviceKey)
            _status.value = when {
                !initialized -> SerialTransmitterStatus.Loading
                loadFailed -> SerialTransmitterStatus.LoadFailed
                config.module == SerialIrModule.UNCONFIGURED -> SerialTransmitterStatus.Unconfigured
                config.vendorId == null -> SerialTransmitterStatus.ConnectToBind(config.module)
                selected == null && serialPermissionCandidates(config, connected).isNotEmpty() ->
                    SerialTransmitterStatus.PermissionNeeded
                selected == null -> SerialTransmitterStatus.MatchMissing
                !selected.granted -> SerialTransmitterStatus.PermissionNeeded
                else -> SerialTransmitterStatus.Ready(
                    module = config.module,
                    baudRate = config.baudRate,
                    portIndex = config.portIndex
                )
            }
        } catch (e: Exception) {
            try { android.util.Log.w("UsbSerialTransmitter", "Failed to refresh serial status: ${e.message}", e) } catch (_: Throwable) {}
            _devices.value = emptyList()
            _isReady.value = false
            sessionCache.invalidate(null)
            _status.value = SerialTransmitterStatus.Unavailable
        }
    }

    suspend fun saveSettings(config: SerialIrSettings, connectionId: String?): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                config.validate()
                val device = connectionId?.let { selectedSerialConnection(connectedDevices(), it) }
                require(device == null || config.portIndex < device.portCount) { AppStrings.get(R.string.msg_serial_port_unavailable) }
                val bound = when {
                    config.module == SerialIrModule.UNCONFIGURED -> config.copy(vendorId = null, productId = null, serialNumber = null)
                    device != null -> config.copy(vendorId = device.vendorId, productId = device.productId, serialNumber = device.serialNumber)
                    else -> config
                }
                store.write(bound)
                sessionCache.invalidate(null)
                selectedPath = device?.deviceName
                _settings.value = bound
                initialized = true
                _loaded.value = true
                loadFailed = false
                refreshLocked()
                SerialPortCoordinator.notifySettingsChanged(selectedPath)
                Result.success(Unit)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }
    }

    private fun validateSignalBeforeOpen(config: SerialIrSettings, signal: IrSignal) {
        config.validate()
        when (config.module) {
            SerialIrModule.YS_IRTM -> UsbUartProtocol.buildYsIrtmPacket(signal, config.moduleAddress)
            SerialIrModule.IR_TOY -> {
                val raw = when (signal) {
                    is IrSignal.Raw -> signal
                    is IrSignal.Nec -> {
                        require(signal.address in 0..65535 && signal.command in 0..255) {
                            AppStrings.get(R.string.msg_nec_parameters_invalid)
                        }
                        IrProtocolEncoder.encodeNec(signal)
                    }
                }
                IrToyProtocol.encode(raw)
            }
            SerialIrModule.UNCONFIGURED -> error(AppStrings.get(R.string.msg_configure_serial_first))
        }
    }

    private fun openManagedSession(
        usb: UsbManager,
        device: UsbDevice,
        config: SerialIrSettings,
        deviceKey: UsbDeviceKey,
        configKey: SerialSessionConfigKey
    ): CachedSerialSession {
        val port = portOpener.open(usb, device, config)
        return CachedSerialSession(
            deviceKey = deviceKey,
            configKey = configKey,
            port = port,
            irSession = sessionFactory(port.io)
        )
    }

    override suspend fun transmit(signal: IrSignal): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                refreshLocked()
                if (!_isReady.value) throw UiTextException(_status.value.toUiText())
                val config = _settings.value
                validateSignalBeforeOpen(config, signal)
                val selected = selectSerialDevice(config, _devices.value, selectedPath)
                    ?: error(AppStrings.get(R.string.msg_serial_disconnected))
                val usb = usbManager ?: run {
                    sessionCache.invalidate(null)
                    error(AppStrings.get(R.string.msg_usb_manager_unavailable))
                }
                val device = usb.deviceList[selected.deviceName] ?: run {
                    sessionCache.invalidate(selected.deviceName)
                    error(AppStrings.get(R.string.msg_usb_serial_unplugged))
                }
                if (!usb.hasPermission(device)) {
                    sessionCache.invalidate(device.deviceName)
                    error(AppStrings.get(R.string.msg_usb_serial_permission_missing))
                }
                val deviceKey = UsbDeviceKey.from(device)
                val configKey = SerialSessionConfigKey(config.module, config.portIndex, config.baudRate)
                SerialPortCoordinator.withTransmitLock {
                    val versionBeforeOpen = sessionCache.invalidationVersion()
                    val borrowed = sessionCache.borrow(deviceKey)
                    val session = if (borrowed != null && borrowed.configKey == configKey) {
                        borrowed
                    } else {
                        if (borrowed != null) {
                            sessionCache.release(borrowed, keepAlive = false)
                        }
                        openManagedSession(usb, device, config, deviceKey, configKey).also {
                            sessionCache.markActive(it, versionBeforeOpen)
                        }
                    }
                    var succeeded = false
                    try {
                        session.irSession.transmit(config, signal, keepAlive = true)
                        succeeded = true
                    } finally {
                        val stillPermitted = succeeded &&
                            !SerialPortCoordinator.isLearningActive() &&
                            runCatching { usb.hasPermission(device) }.getOrDefault(false)
                        sessionCache.release(session, keepAlive = stillPermitted)
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
            finally { refreshLocked() }
        }
    }
}
