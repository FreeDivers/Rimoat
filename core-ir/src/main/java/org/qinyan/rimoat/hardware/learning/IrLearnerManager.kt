package org.qinyan.rimoat.hardware.learning

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.core.content.ContextCompat
import org.qinyan.rimoat.data.SerialIrSettingsStore
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.HardwareEnvironment
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.serial.SerialDeviceOption
import org.qinyan.rimoat.hardware.serial.SerialIrModule
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.hardware.serial.SerialPortCoordinator
import org.qinyan.rimoat.hardware.serial.UsbUartProtocol
import org.qinyan.rimoat.hardware.serial.selectSerialDevice
import org.qinyan.rimoat.hardware.serial.serialPermissionCandidates
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** High-level receiver availability snapshot reported by [IrLearnerManager]. */
sealed interface LearnerHardwareState {
    data object Checking : LearnerHardwareState
    data class Ready(
        val type: LearnerType,
        val deviceName: String? = null
    ) : LearnerHardwareState
    data class AwaitingUsbPermission(
        val type: LearnerType,
        val deviceName: String
    ) : LearnerHardwareState
    data object Simulated : LearnerHardwareState
    data object Unavailable : LearnerHardwareState
}

/**
 * Unified IR learning scheduler and façade.
 *
 * Coordinates dynamic backend selection across supported USB receivers
 * (dedicated IR dongles and configured USB serial IR modules),
 * built-in OEM IR learning hardware, and Mock simulation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IrLearnerManager internal constructor(
    private val context: Context?,
    private val scope: CoroutineScope,
    private val builtInLearnerProvider: ((Context?) -> IrLearner?)?,
    private val serialSettingsProvider: (() -> SerialIrSettings)?,
    private val serialLearnerFactory: (suspend (UsbManager, UsbDevice, SerialIrSettings) -> IrLearner?)?,
    private val ownsScope: Boolean = false
) {
    constructor(
        context: Context? = null,
        scope: CoroutineScope? = null,
        builtInLearnerProvider: ((Context?) -> IrLearner?)? = null
    ) : this(
        context = context,
        scope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default),
        builtInLearnerProvider = builtInLearnerProvider,
        serialSettingsProvider = null,
        serialLearnerFactory = null,
        ownsScope = scope == null
    )

    private data class ResolvedLearnerSnapshot(
        val learner: IrLearner,
        val probed: Boolean
    )

    private data class PendingUsbPermission(
        val type: LearnerType,
        val deviceName: String
    )

    private data class DedicatedLearnerBindingKey(
        val deviceName: String,
        val deviceId: Int,
        val vendorId: Int,
        val productId: Int,
        val type: LearnerType
    )

    private data class SerialLearnerBindingKey(
        val deviceName: String,
        val deviceId: Int,
        val module: SerialIrModule,
        val portIndex: Int,
        val baudRate: Int,
        val moduleAddress: Int
    )

    companion object {
        private const val TAG = "IrLearnerManager"
        const val ACTION_USB_PERMISSION = "org.qinyan.rimoat.USB_PERMISSION"
        private val usbCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun dispatchUsbClose(block: () -> Unit) {
            usbCloseScope.launch {
                try {
                    block()
                } catch (_: Throwable) {
                }
            }
        }

        private fun logI(tag: String, msg: String) {
            try { Log.i(tag, msg) } catch (_: Throwable) {}
        }
        private fun logD(tag: String, msg: String) {
            try { Log.d(tag, msg) } catch (_: Throwable) {}
        }
        private fun logW(tag: String, msg: String) {
            try { Log.w(tag, msg) } catch (_: Throwable) {}
        }
    }

    private val appContext: Context? = try { context?.applicationContext } catch (_: Throwable) { null }
    private val usbManager: UsbManager? by lazy {
        try {
            appContext?.getSystemService(Context.USB_SERVICE) as? UsbManager
        } catch (e: Exception) {
            logW(TAG, "UsbManager service acquisition failed: ${e.message}")
            null
        }
    }

    private val _receiveConfirmed = MutableStateFlow(false)
    val receiveConfirmed = _receiveConfirmed.asStateFlow()

    val mockLearner = MockIrLearner()
    val noHardwareLearner = NoHardwareLearner()
    private val builtInLearner: IrLearner? by lazy {
        if (builtInLearnerProvider != null) {
            builtInLearnerProvider.invoke(appContext)
        } else {
            val app = appContext ?: return@lazy null
            if (HuaweiIrLearner.isSupported(app)) {
                HuaweiIrLearner.open(app)
            } else {
                null
            }
        }
    }

    private val _usbLearner = MutableStateFlow<IrLearner?>(null)
    private val _pendingUsbPermission = MutableStateFlow<PendingUsbPermission?>(null)
    private var lastDedicatedBindingKey: DedicatedLearnerBindingKey? = null
    private var lastSerialBindingKey: SerialLearnerBindingKey? = null
    private val _forceMockMode = MutableStateFlow(false)
    val forceMockMode: StateFlow<Boolean> = _forceMockMode.asStateFlow()

    private val closed = AtomicBoolean(false)
    private val learningMutex = Mutex()
    @Volatile private var learningJob: kotlinx.coroutines.Job? = null
    private val _runningLearner = MutableStateFlow<IrLearner?>(null)
    private val deferInitialUsbScan: Boolean = try {
        val main = android.os.Looper.getMainLooper()
        main != null && android.os.Looper.myLooper() == main
    } catch (_: Throwable) {
        false
    }
    @Volatile
    private var initialUsbScanDone: Boolean = !deferInitialUsbScan
    private val _usbScanComplete = MutableStateFlow(!deferInitialUsbScan)

    private val usbDeviceEventListener: () -> Unit = {
        scope.launch(Dispatchers.IO) { scanUsbDevices() }
    }
    private val serialSettingsListener: () -> Unit = {
        scope.launch(Dispatchers.IO) { scanUsbDevices() }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            logD(TAG, "USB broadcast received: $action")
            when (action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                ACTION_USB_PERMISSION -> {
                    scope.launch(Dispatchers.IO) { scanUsbDevices() }
                }
            }
        }
    }

    init {
        UsbDeviceReceiver.addListener(usbDeviceEventListener)
        SerialPortCoordinator.addSettingsListener(serialSettingsListener)
        registerUsbReceiver()
        if (deferInitialUsbScan) {
            scope.launch(Dispatchers.IO) { scanUsbDevices() }
        } else {
            scanUsbDevices()
        }
    }

    private fun registerUsbReceiver() {
        val app = appContext ?: return
        try {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
            ContextCompat.registerReceiver(app, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (t: Throwable) {
            logW(TAG, "Failed to register USB receiver: ${t.message}")
        }
    }

    private fun closeLearner(learner: IrLearner?) {
        when (learner) {
            is LazyUsbLearner -> learner.markDisconnected()
            is AutoCloseable -> dispatchUsbClose {
                try {
                    learner.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun unregisterReceiver() {
        UsbDeviceReceiver.removeListener(usbDeviceEventListener)
        SerialPortCoordinator.removeSettingsListener(serialSettingsListener)
        try {
            appContext?.unregisterReceiver(usbReceiver)
        } catch (_: Throwable) {
        }
        val oldLearner = synchronized(this) {
            closed.set(true)
            lastDedicatedBindingKey = null
            lastSerialBindingKey = null
            _pendingUsbPermission.value = null
            _usbLearner.value.also {
                _usbLearner.value = null
            }
        }
        closeLearner(oldLearner)
        cancel()
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun readSerialSettings(): SerialIrSettings = runCatching {
        serialSettingsProvider?.invoke()
            ?: appContext?.filesDir?.let { SerialIrSettingsStore(File(it, "serial_ir.json")).read() }
            ?: SerialIrSettings()
    }.getOrDefault(SerialIrSettings())

    /**
     * Scans attached USB devices and attaches compatible IR learners (dedicated dongles
     * and configured learn-capable USB serial modules).
     */
    @Synchronized
    fun scanUsbDevices() {
        if (closed.get()) return
        val manager = usbManager
        if (manager == null) {
            _pendingUsbPermission.value = null
            initialUsbScanDone = true
            _usbScanComplete.value = true
            return
        }
        try {
            val devices = manager.deviceList.values
            var matchedLearner: IrLearner? = null
            var matchedDedicatedBinding: DedicatedLearnerBindingKey? = null
            var matchedSerialBinding: SerialLearnerBindingKey? = null
            var awaitingPermission: PendingUsbPermission? = null

            for (dev in devices) {
                if (!UsbDeviceFilter.isSupported(dev)) continue
                val learnerType = if (UsbDeviceFilter.isTiqiaa(dev)) {
                    LearnerType.USB_TIQIAA
                } else {
                    LearnerType.USB_ELKSMART
                }
                if (!manager.hasPermission(dev)) {
                    if (awaitingPermission == null) {
                        awaitingPermission = PendingUsbPermission(learnerType, dev.deviceName)
                    }
                    continue
                }
                val bindingKey = DedicatedLearnerBindingKey(
                    deviceName = dev.deviceName,
                    deviceId = dev.deviceId,
                    vendorId = dev.vendorId,
                    productId = dev.productId,
                    type = learnerType
                )
                val existing = _usbLearner.value as? LazyUsbLearner
                matchedLearner = if (
                    existing?.deviceName == dev.deviceName &&
                    existing.type == learnerType &&
                    lastDedicatedBindingKey == bindingKey
                ) {
                    existing
                } else {
                    LazyUsbLearner(dev.deviceName, learnerType) {
                        if (UsbDeviceFilter.isTiqiaa(dev)) TiqiaaUsbLearner.open(manager, dev)
                        else ElkSmartUsbLearner.open(manager, dev)
                    }
                }
                matchedDedicatedBinding = bindingKey
                break
            }

            if (matchedLearner == null) {
                val serialSettings = readSerialSettings()
                if (serialSettings.isLearnCapableConfigured) {
                    val serialDevices = devices.mapNotNull { dev ->
                        val driver = UsbUartProtocol.probe(dev) ?: return@mapNotNull null
                        val granted = manager.hasPermission(dev)
                        val serial = if (granted) runCatching { dev.serialNumber }.getOrNull() else null
                        val productName = runCatching {
                            dev.productName?.trim()?.takeIf { it.isNotEmpty() }
                        }.getOrNull()
                        SerialDeviceOption(
                            deviceName = dev.deviceName,
                            label = productName ?: driver.javaClass.simpleName,
                            vendorId = dev.vendorId,
                            productId = dev.productId,
                            portCount = driver.ports.size,
                            granted = granted,
                            serialNumber = serial
                        )
                    }.sortedBy { it.deviceName }

                    val selected = selectSerialDevice(
                        settings = serialSettings,
                        devices = serialDevices,
                        selectedPath = SerialPortCoordinator.selectedPath()
                    )
                    if (selected != null && selected.granted) {
                        val dev = devices.firstOrNull { it.deviceName == selected.deviceName }
                        if (dev != null) {
                            val bindingKey = SerialLearnerBindingKey(
                                deviceName = dev.deviceName,
                                deviceId = dev.deviceId,
                                module = serialSettings.module,
                                portIndex = serialSettings.portIndex,
                                baudRate = serialSettings.baudRate,
                                moduleAddress = serialSettings.moduleAddress
                            )
                            val existing = _usbLearner.value as? LazyUsbLearner
                            matchedLearner = if (
                                existing?.deviceName == dev.deviceName &&
                                existing.type == LearnerType.USB_SERIAL &&
                                lastSerialBindingKey == bindingKey
                            ) {
                                existing
                            } else {
                                LazyUsbLearner(dev.deviceName, LearnerType.USB_SERIAL) {
                                    serialLearnerFactory?.invoke(manager, dev, serialSettings)
                                        ?: UsbSerialIrLearner.open(manager, dev, serialSettings)
                                }
                            }
                            matchedSerialBinding = bindingKey
                        }
                    } else if (awaitingPermission == null) {
                        val pendingSerial = selected?.takeIf { !it.granted }
                            ?: serialPermissionCandidates(serialSettings, serialDevices).firstOrNull()
                        if (pendingSerial != null) {
                            awaitingPermission = PendingUsbPermission(LearnerType.USB_SERIAL, pendingSerial.deviceName)
                        }
                    }
                }
            }

            lastDedicatedBindingKey = matchedDedicatedBinding
            lastSerialBindingKey = matchedSerialBinding
            _pendingUsbPermission.value = if (matchedLearner == null) awaitingPermission else null

            val oldLearner = _usbLearner.value
            if (oldLearner != matchedLearner) {
                closeLearner(oldLearner)
                _receiveConfirmed.value = false
                _usbLearner.value = matchedLearner
            }
        } catch (t: Throwable) {
            logW(TAG, "Error scanning USB devices: ${t.message}")
        } finally {
            initialUsbScanDone = true
            _usbScanComplete.value = true
        }
    }

    fun setForceMockMode(forced: Boolean) {
        if (_forceMockMode.value != forced) cancel()
        _forceMockMode.value = forced
    }

    private fun resolveLearner(): IrLearner {
        if (_forceMockMode.value) return mockLearner
        val usb = _usbLearner.value
        if (usb?.isAvailable?.value == true) return usb
        val builtIn = builtInLearner
        if (builtIn?.isAvailable?.value == true) return builtIn
        return if (isEmulatorOrTestEnvironment()) mockLearner else noHardwareLearner
    }

    private fun isEmulatorOrTestEnvironment(): Boolean {
        if (context == null) return true // TestScope or JVM tests without Context
        return HardwareEnvironment.isEmulator()
    }

    private val initialLearnerSnapshot: ResolvedLearnerSnapshot =
        if (!deferInitialUsbScan && builtInLearnerProvider != null) {
            ResolvedLearnerSnapshot(resolveLearner(), probed = true)
        } else {
            ResolvedLearnerSnapshot(
                learner = if (isEmulatorOrTestEnvironment()) mockLearner else noHardwareLearner,
                probed = context == null && builtInLearnerProvider == null
            )
        }

    private val resolvedSnapshot: StateFlow<ResolvedLearnerSnapshot> = combine(
        _forceMockMode,
        _usbLearner.flatMapLatest { usb -> usb?.isAvailable ?: flowOf(false) },
        flow { emit(withContext(Dispatchers.IO) { builtInLearner }) }
            .flatMapLatest { learner -> learner?.isAvailable ?: flowOf(false) }
    ) { _, _, _ ->
        withContext(Dispatchers.IO) {
            ResolvedLearnerSnapshot(learner = resolveLearner(), probed = true)
        }
    }.stateIn(scope, SharingStarted.Eagerly, initialLearnerSnapshot)

    /**
     * Dynamically resolved active IR learner:
     * 1. If forceMockMode is enabled -> MockIrLearner
     * 2. If a supported USB IR learner (or configured serial IR receiver) is attached -> use that learner
     * 3. If a compatible built-in IR learning service is available -> use that service
     * 4. If running in Emulator or test environment -> MockIrLearner
     * 5. Physical device with no hardware attached -> NoHardwareLearner
     */
    val activeLearner: StateFlow<IrLearner> = resolvedSnapshot.flatMapLatest { snapshot ->
        flowOf(snapshot.learner)
    }.stateIn(scope, SharingStarted.Eagerly, resolvedSnapshot.value.learner)

    val learnerType: StateFlow<LearnerType> = activeLearner.flatMapLatest { learner ->
        MutableStateFlow(learner.type)
    }.stateIn(scope, SharingStarted.Eagerly, activeLearner.value.type)

    val isAvailable: StateFlow<Boolean> = activeLearner.flatMapLatest { learner ->
        learner.isAvailable
    }.stateIn(scope, SharingStarted.Eagerly, activeLearner.value.isAvailable.value)

    val isInitialCheckComplete: StateFlow<Boolean> = combine(
        _usbScanComplete,
        resolvedSnapshot
    ) { usbDone, snapshot ->
        usbDone && snapshot.probed
    }.stateIn(scope, SharingStarted.Eagerly, _usbScanComplete.value && resolvedSnapshot.value.probed)

    private fun resolveHardwareState(
        checkComplete: Boolean,
        forceMock: Boolean,
        active: IrLearner,
        available: Boolean,
        pendingPermission: PendingUsbPermission?
    ): LearnerHardwareState = when {
        !checkComplete -> LearnerHardwareState.Checking
        forceMock -> LearnerHardwareState.Simulated
        available && active.type.isPhysical -> LearnerHardwareState.Ready(
            type = active.type,
            deviceName = (active as? LazyUsbLearner)?.deviceName
        )
        pendingPermission != null -> LearnerHardwareState.AwaitingUsbPermission(
            type = pendingPermission.type,
            deviceName = pendingPermission.deviceName
        )
        active.type == LearnerType.MOCK && available -> LearnerHardwareState.Simulated
        else -> LearnerHardwareState.Unavailable
    }

    val hardwareState: StateFlow<LearnerHardwareState> = combine(
        isInitialCheckComplete,
        _forceMockMode,
        activeLearner,
        isAvailable,
        _pendingUsbPermission
    ) { checkComplete, forceMock, active, available, pendingPermission ->
        resolveHardwareState(checkComplete, forceMock, active, available, pendingPermission)
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        resolveHardwareState(
            checkComplete = isInitialCheckComplete.value,
            forceMock = _forceMockMode.value,
            active = activeLearner.value,
            available = isAvailable.value,
            pendingPermission = _pendingUsbPermission.value
        )
    )

    val state: StateFlow<LearningState> = combine(
        activeLearner,
        _runningLearner
    ) { active, running ->
        running ?: active
    }.distinctUntilChanged().flatMapLatest { learner ->
        learner.state
    }.stateIn(scope, SharingStarted.Eagerly, activeLearner.value.state.value)

    init {
        scope.launch {
            activeLearner.collect { newActive ->
                val running = _runningLearner.value
                if (running != null && running !== withContext(Dispatchers.IO) { resolveLearner() }) {
                    logI(TAG, "Active learner changed from ${running.type} to ${newActive.type} during active learning; cancelling running session")
                    running.cancel()
                }
            }
        }
    }

    /**
     * Initiates learning using the active learner backend under mutex mutual exclusion.
     */
    suspend fun startLearning(timeoutSeconds: Int = 30): Result<IrSignal.Raw> = withContext(Dispatchers.IO) {
        learningMutex.withLock {
            if (!initialUsbScanDone) scanUsbDevices()
            val learner = resolveLearner()
            _runningLearner.value = learner
            learningJob = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
            try {
                logI(TAG, "Starting learning session via backend: ${learner.type}")
                // The selected receiver owns this capture even if the active receiver changes.
                val rawResult = learner.startLearning(timeoutSeconds).map { signal ->
                    when {
                        signal.isDemo -> signal
                        learner.type == LearnerType.MOCK -> signal.copy(captureSource = CaptureSource.DEMO)
                        signal.captureSource == null -> signal.copy(captureSource = CaptureSource.HARDWARE)
                        else -> signal
                    }
                }
                val result = if (rawResult.isFailure && learner.state.value is LearningState.Timeout &&
                    rawResult.exceptionOrNull() !is LearningTimeoutException
                ) {
                    Result.failure(LearningTimeoutException())
                } else {
                    rawResult
                }
                result.also {
                    if (it.isSuccess && learner.type in setOf(
                            LearnerType.USB_TIQIAA,
                            LearnerType.USB_ELKSMART,
                            LearnerType.USB_SERIAL
                        ) && _usbLearner.value === learner
                    ) {
                        _receiveConfirmed.value = true
                    }
                }
            } finally {
                learningJob = null
                _runningLearner.value = null
            }
        }
    }

    /**
     * Cancels any active learning session on the current learner backend.
     */
    fun cancel() {
        val running = _runningLearner.value
        running?.cancel()
        learningJob?.cancel()
        if (activeLearner.value !== running) activeLearner.value.cancel()
    }
}
