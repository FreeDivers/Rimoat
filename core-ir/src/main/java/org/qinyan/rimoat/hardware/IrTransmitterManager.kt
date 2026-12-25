package org.qinyan.rimoat.hardware

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import androidx.annotation.StringRes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import org.qinyan.rimoat.hardware.audio.AudioConnection
import org.qinyan.rimoat.hardware.audio.AudioIrTransmitter
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextCarryable
import org.qinyan.rimoat.hardware.serial.UsbSerialTransmitter
import org.qinyan.rimoat.hardware.usb.ElkSmartUsbTransmitter
import org.qinyan.rimoat.hardware.usb.TiqiaaUsbTransmitter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TransmitFailureReason(@param:StringRes val labelRes: Int) {
    TRANSMITTER_CHANGED(R.string.msg_transmitter_changed),
    AUDIO_CONFIRMATION_REQUIRED(R.string.audio_ir_confirmation_required),
    AUDIO_OUTPUT_MISSING(R.string.msg_audio_output_missing),
    AUDIO_MULTIPLE_OUTPUTS(R.string.audio_ir_multiple_outputs),
    AUDIO_ROUTE_CHANGED(R.string.audio_ir_route_changed),
    NO_SIGNALS(R.string.msg_no_signals),
    USB_LEARNING_ACTIVE(R.string.msg_usb_learning_active),
    PERMISSION_DENIED(R.string.error_permission_denied),
    HARDWARE_ERROR(R.string.screen_hardware_error),
    UNKNOWN(R.string.control_unknown_error)
}

data class TransmitLog(
    val timestamp: Long = System.currentTimeMillis(),
    val transmitterType: TransmitterType,
    val signal: IrSignal,
    val isSuccess: Boolean,
    val errorMessage: String? = null,
    val ownerId: String? = null,
    val failureReason: TransmitFailureReason? = null
)

data class TransmissionReceipt(val simulated: Boolean)

@androidx.annotation.VisibleForTesting
class TransmitRouteException(val reason: TransmitFailureReason) : IllegalStateException(), UiTextCarryable {
    override val uiText = UiText.Resource(reason.labelRes)
    override val action = ErrorAction.OpenTransmitter
}

sealed interface ChannelChoice {
    data object Auto : ChannelChoice
    data object Demo : ChannelChoice
    data class Hardware(val type: TransmitterType) : ChannelChoice {
        init { require(type.isPhysical) }
    }
}

/**
 * Unified IR hardware manager coordinating built-in, USB dongles,
 * 3.5mm audio jack PCM, and Mock transmitters.
 * Ensures the UI layer remains decoupled from hardware details.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IrTransmitterManager private constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val ownsScope: Boolean,
    private val onTransmissionConfirmed: (Context) -> Unit
) {
    constructor(
        context: Context,
        scope: CoroutineScope? = null,
        onTransmissionConfirmed: (Context) -> Unit = {}
    ) : this(
        context = context,
        scope = scope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ownsScope = scope == null,
        onTransmissionConfirmed = onTransmissionConfirmed
    )

    companion object {
        private val usbCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private fun dispatchUsbClose(block: () -> Unit) {
            usbCloseScope.launch {
                try {
                    block()
                } catch (_: Throwable) {
                }
            }
        }
    }
    private val appContext: Context = try { context.applicationContext ?: context } catch (_: Throwable) { context }
    private val deferInitialHardwareCheck: Boolean = try {
        val main = android.os.Looper.getMainLooper()
        main != null && android.os.Looper.myLooper() == main
    } catch (_: Throwable) {
        false
    }
    @Volatile
    private var initialHardwareChecked: Boolean = !deferInitialHardwareCheck
    private val _isInitialCheckComplete = MutableStateFlow(!deferInitialHardwareCheck)
    val isInitialCheckComplete: StateFlow<Boolean> = _isInitialCheckComplete.asStateFlow()

    val builtInTransmitter: BuiltInIrTransmitter = BuiltInIrTransmitter(appContext, refreshImmediately = !deferInitialHardwareCheck)
    val tiqiaaTransmitter: TiqiaaUsbTransmitter = TiqiaaUsbTransmitter(appContext, refreshImmediately = !deferInitialHardwareCheck)
    val elkSmartTransmitter: ElkSmartUsbTransmitter = ElkSmartUsbTransmitter(appContext, refreshImmediately = !deferInitialHardwareCheck)
    val usbSerialTransmitter: UsbSerialTransmitter = UsbSerialTransmitter(appContext, scope)
    val audioTransmitter: AudioIrTransmitter = AudioIrTransmitter(appContext, refreshImmediately = !deferInitialHardwareCheck)
    val mockTransmitter: MockIrTransmitter = MockIrTransmitter()

    val serialSettings get() = usbSerialTransmitter.settings
    val serialDevices get() = usbSerialTransmitter.devices
    val serialStatus get() = usbSerialTransmitter.status
    val serialSettingsLoaded get() = usbSerialTransmitter.loaded
    suspend fun saveSerialSettings(settings: org.qinyan.rimoat.hardware.serial.SerialIrSettings, connectionId: String?) =
        usbSerialTransmitter.saveSettings(settings, connectionId)

    private val usbPermissionsLazy = lazy {
        val controller = UsbPermissionController(
            context = appContext,
            refreshImmediately = !deferInitialHardwareCheck
        ) { scope.launch(Dispatchers.IO) { refreshHardware() } }
        if (deferInitialHardwareCheck) {
            scope.launch(Dispatchers.IO) { controller.refresh() }
        }
        controller
    }
    private val usbPermissions get() = usbPermissionsLazy.value
    val usbDevices get() = usbPermissions.devices
    fun requestUsbPermission(deviceName: String) = usbPermissions.request(deviceName)

    private val preferences = appContext.getSharedPreferences("rimoat_transmitter", Context.MODE_PRIVATE)
    private val _forceMockMode = MutableStateFlow(preferences?.getBoolean("force_mock", false) ?: false)
    val forceMockMode: StateFlow<Boolean> = _forceMockMode.asStateFlow()

    private val _selectedTransmitterType = MutableStateFlow(
        preferences?.getString("selected_type", null)?.let { name -> TransmitterType.entries.firstOrNull { it.name == name } })
    val selectedTransmitterType: StateFlow<TransmitterType?> = _selectedTransmitterType.asStateFlow()

    private val _channelChoice = MutableStateFlow(
        choiceFor(_forceMockMode.value, _selectedTransmitterType.value)
    )
    val channelChoice: StateFlow<ChannelChoice> = _channelChoice.asStateFlow()

    private val _lastTransmitLog = MutableStateFlow<TransmitLog?>(null)
    val lastTransmitLog: StateFlow<TransmitLog?> = _lastTransmitLog.asStateFlow()

    // Dynamic receivers
    private var usbReceiver: BroadcastReceiver? = null
    private var audioReceiver: BroadcastReceiver? = null
    private val hardwareRefreshMutex = Mutex()

    init {
        registerReceivers()
        scope.launch(Dispatchers.IO) {
            try { audioTransmitter.watchOutputs(scope) }
            catch (e: Exception) { Log.w("IrTransmitterManager", "Audio device callback unavailable", e) }
        }
        if (deferInitialHardwareCheck) {
            scope.launch(Dispatchers.IO) { awaitInitialHardwareCheck() }
        }
    }

    private fun registerReceivers() {
        try {
            val usbFilter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            val uReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val isDetached = intent?.action == UsbManager.ACTION_USB_DEVICE_DETACHED
                    val deviceName = if (isDetached) intent.usbDeviceName() else null
                    if (isDetached && !scope.isActive) {
                        dispatchUsbClose { closeDetachedSessions(deviceName) }
                        return
                    }
                    scope.launch(Dispatchers.IO) {
                        if (isDetached) closeDetachedSessions(deviceName)
                        refreshHardware()
                    }
                }
            }
            ContextCompat.registerReceiver(appContext, uReceiver, usbFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            usbReceiver = uReceiver
        } catch (e: Exception) {
            Log.w("IrTransmitterManager", "Failed to register USB receiver", e)
        }

        try {
            val audioFilter = IntentFilter(Intent.ACTION_HEADSET_PLUG)
            val aReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val state = intent?.getIntExtra("state", -1) ?: -1
                    if (state == 0) audioTransmitter.invalidate()
                    scope.launch(Dispatchers.IO) { audioTransmitter.refreshState() }
                }
            }
            ContextCompat.registerReceiver(appContext, aReceiver, audioFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            audioReceiver = aReceiver
        } catch (e: Exception) {
            Log.w("IrTransmitterManager", "Failed to register audio receiver", e)
        }
    }

    suspend fun refreshHardware(fromForegroundResume: Boolean = false) = withContext(Dispatchers.IO) {
        hardwareRefreshMutex.withLock {
            refreshHardwareLocked(fromForegroundResume)
        }
    }

    private suspend fun refreshHardwareLocked(fromForegroundResume: Boolean = false) {
        val sharedUsbDevices = try {
            (appContext.getSystemService(Context.USB_SERVICE) as? UsbManager)?.deviceList?.values
        } catch (_: Throwable) {
            null
        }
        try { tiqiaaTransmitter.refreshState(sharedUsbDevices) } catch (_: Throwable) {}
        try { elkSmartTransmitter.refreshState(sharedUsbDevices) } catch (_: Throwable) {}
        try {
            usbSerialTransmitter.awaitRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {}
        try {
            if (usbPermissionsLazy.isInitialized()) {
                usbPermissionsLazy.value.refresh(fromForegroundResume = fromForegroundResume)
            }
        } catch (_: Throwable) {}
        try { audioTransmitter.refreshState() } catch (_: Throwable) {}
        try { builtInTransmitter.checkHardwareAvailability() } catch (_: Throwable) {}
        initialHardwareChecked = true
        _isInitialCheckComplete.value = true
    }

    @Synchronized
    fun setForceMockMode(forced: Boolean) {
        applyChannelChoice(forced, _selectedTransmitterType.value)
    }

    @Synchronized
    fun selectTransmitterType(type: TransmitterType?) {
        applyChannelChoice(_forceMockMode.value, type)
    }

    @Synchronized
    fun setChannelChoice(choice: ChannelChoice) {
        applyChannelChoice(choice == ChannelChoice.Demo, (choice as? ChannelChoice.Hardware)?.type)
    }

    suspend fun confirmAudioAccessory(connection: AudioConnection): Boolean = withContext(Dispatchers.IO) {
        synchronized(this@IrTransmitterManager) {
            if (!audioTransmitter.confirm(connection)) return@synchronized false
            applyChannelChoice(false, TransmitterType.AUDIO)
            true
        }
    }

    private fun choiceFor(forced: Boolean, type: TransmitterType?): ChannelChoice = when {
        forced -> ChannelChoice.Demo
        type == null -> ChannelChoice.Auto
        type.isPhysical -> ChannelChoice.Hardware(type)
        else -> ChannelChoice.Demo
    }

    private fun applyChannelChoice(forced: Boolean, type: TransmitterType?) {
        if (forced || type != TransmitterType.AUDIO) audioTransmitter.clearConfirmation()
        preferences?.edit()?.putBoolean("force_mock", forced)?.putString("selected_type", type?.name)?.apply()
        // Routing and channel pickers observe one complete choice. The legacy fields
        // retain manual selection when callers temporarily enable simulation.
        _channelChoice.value = choiceFor(forced, type)
        _forceMockMode.value = forced
        _selectedTransmitterType.value = type
    }

    val availableTransmitters: StateFlow<List<IrTransmitter>> = combine(
        listOf(
            builtInTransmitter.isReady,
            tiqiaaTransmitter.isReady,
            elkSmartTransmitter.isReady,
            usbSerialTransmitter.isReady,
            audioTransmitter.isReady
        )
    ) {
        val list = mutableListOf<IrTransmitter>()
        if (tiqiaaTransmitter.isReady.value) list.add(tiqiaaTransmitter)
        if (elkSmartTransmitter.isReady.value) list.add(elkSmartTransmitter)
        if (usbSerialTransmitter.isReady.value) list.add(usbSerialTransmitter)
        if (audioTransmitter.isReady.value) list.add(audioTransmitter)
        if (builtInTransmitter.isReady.value) list.add(builtInTransmitter)
        list.add(mockTransmitter)
        list
    }.stateIn(scope, SharingStarted.Eagerly, listOf(mockTransmitter))

    /**
     * Active transmitter resolved dynamically:
     * 1. If forceMockMode is enabled -> MockIrTransmitter
     * 2. If user selected a specific transmitter type -> use that transmitter
     * 3. Priority Auto-resolution:
     *    - Supported USB dongles, then serial IR modules
     *    - Native BuiltIn IR
     *    - Fallback -> MockIrTransmitter
     * Audio is manual-only. A saved preference identifies a channel, never an accessory.
     */
    private fun resolveActiveTransmitter(): IrTransmitter {
        val choice = _channelChoice.value
        val manualType = (choice as? ChannelChoice.Hardware)?.type
        val tiqiaaReady = tiqiaaTransmitter.isReady.value
        val elkSmartReady = elkSmartTransmitter.isReady.value
        val serialReady = usbSerialTransmitter.isReady.value
        val builtInReady = builtInTransmitter.isReady.value

        if (choice == ChannelChoice.Demo) return mockTransmitter
        if (manualType != null) return when (manualType) {
            TransmitterType.USB_TIQIAA -> tiqiaaTransmitter
            TransmitterType.USB_ELKSMART -> elkSmartTransmitter
            TransmitterType.USB_SERIAL -> usbSerialTransmitter
            TransmitterType.USB -> if (elkSmartReady) elkSmartTransmitter else tiqiaaTransmitter
            TransmitterType.AUDIO -> audioTransmitter
            TransmitterType.BUILT_IN -> builtInTransmitter
            TransmitterType.MOCK, TransmitterType.NONE -> mockTransmitter
        }
        return when {
            tiqiaaReady -> tiqiaaTransmitter
            elkSmartReady -> elkSmartTransmitter
            serialReady -> usbSerialTransmitter
            builtInReady -> builtInTransmitter
            else -> mockTransmitter
        }
    }

    val activeTransmitter: StateFlow<IrTransmitter> = combine(
        _channelChoice,
        combine(
            tiqiaaTransmitter.isReady,
            elkSmartTransmitter.isReady,
            usbSerialTransmitter.isReady,
            audioTransmitter.isReady
        ) { t, e, s, a -> listOf(t, e, s, a) },
        builtInTransmitter.isReady
    ) { _, _, _ ->
        resolveActiveTransmitter()
    }.stateIn(
        scope,
        SharingStarted.Eagerly,
        resolveActiveTransmitter()
    )

    val transmitterType: StateFlow<TransmitterType> = combine(
        activeTransmitter,
        _forceMockMode
    ) { active, _ ->
        active.type
    }.stateIn(scope, SharingStarted.Eagerly, activeTransmitter.value.type)

    val isReady: StateFlow<Boolean> = activeTransmitter.flatMapLatest { active ->
        active.isReady
    }.stateIn(scope, SharingStarted.Eagerly, activeTransmitter.value.isReady.value)

    private val transmitMutex = Mutex()

    suspend fun awaitInitialHardwareCheck() {
        if (initialHardwareChecked) return
        withContext(Dispatchers.IO) {
            hardwareRefreshMutex.withLock {
                if (!initialHardwareChecked) refreshHardwareLocked()
            }
        }
    }

    fun currentTransmitterType(): TransmitterType = resolveActiveTransmitter().type

    suspend fun currentTransmitterTypeAfterCheck(): TransmitterType {
        awaitInitialHardwareCheck()
        return resolveActiveTransmitter().type
    }

    suspend fun transmit(signal: IrSignal, ownerId: String? = null): Result<Unit> = transmitSequence(listOf(signal), ownerId)

    suspend fun transmitSequence(signals: List<IrSignal>, ownerId: String? = null): Result<Unit> =
        transmitWithReceipt(signals, ownerId).map { Unit }

    /** Receipt describes the route held for this entire transaction, including automatic fallback. */
    suspend fun transmitWithReceipt(
        signals: List<IrSignal>, ownerId: String? = null, expectedType: TransmitterType? = null,
        beforeTransmission: suspend () -> Unit = {}
    ): Result<TransmissionReceipt> {
        // A later confirmation must not authorize a send already queued behind another command.
        val requested = _channelChoice.value
        return transmitOnRoute(signals, ownerId, expectedType, requested, audioTransmitter.confirmedConnection, beforeTransmission)
    }

    private suspend fun transmitOnRoute(
        signals: List<IrSignal>,
        ownerId: String?,
        expectedType: TransmitterType?,
        requested: ChannelChoice,
        connection: AudioConnection?,
        beforeTransmission: suspend () -> Unit
    ): Result<TransmissionReceipt> = withContext(Dispatchers.IO) {
        transmitMutex.withLock {
            awaitInitialHardwareCheck()
            // Read the source settings synchronously here. The derived StateFlow
            // may still be waiting for its dispatcher after a user changes the
            // channel; a send must never use the previous route in that window.
            val transmitter = resolveActiveTransmitter()
            if (requested != _channelChoice.value || (expectedType != null && transmitter.type != expectedType)) {
                val error = TransmitRouteException(TransmitFailureReason.TRANSMITTER_CHANGED)
                signals.firstOrNull()?.let { _lastTransmitLog.value = TransmitLog(
                    transmitterType = transmitter.type, signal = it, isSuccess = false,
                    errorMessage = error.message, ownerId = ownerId,
                    failureReason = TransmitFailureReason.TRANSMITTER_CHANGED) }
                return@withLock Result.failure(error)
            }
            if (signals.isEmpty()) return@withLock Result.failure(IllegalArgumentException(AppStrings.get(R.string.msg_no_signals)))
            val usesUsb = transmitter.type in setOf(TransmitterType.USB, TransmitterType.USB_TIQIAA,
                TransmitterType.USB_ELKSMART, TransmitterType.USB_SERIAL)
            if (usesUsb) UsbSessionAccess.awaitCancelledLearning()
            if (usesUsb && !UsbSessionAccess.mutex.tryLock()) {
                val error = IllegalStateException(AppStrings.get(R.string.msg_usb_learning_active))
                signals.firstOrNull()?.let { _lastTransmitLog.value = TransmitLog(
                    transmitterType = transmitter.type, signal = it, isSuccess = false,
                    errorMessage = error.message, ownerId = ownerId,
                    failureReason = TransmitFailureReason.USB_LEARNING_ACTIVE) }
                return@withLock Result.failure(error)
            }
            try {
                // Run only after waiting for the global/USB locks, before any physical frame.
                beforeTransmission()
                for ((index, signal) in signals.withIndex()) {
                    val result = transmitOne(transmitter, signal, ownerId, connection)
                    if (result.isFailure) return@withLock Result.failure(result.exceptionOrNull()!!)
                    if (index < signals.lastIndex) delay(100)
                }
                if (transmitter.type != TransmitterType.MOCK) {
                    // Confirm one completed hardware transaction, never simulation or appliance reception.
                    onTransmissionConfirmed(appContext)
                }
                Result.success(TransmissionReceipt(transmitter.type == TransmitterType.MOCK))
            } finally {
                if (usesUsb) UsbSessionAccess.mutex.unlock()
            }
        }
    }

    private suspend fun transmitOne(
        transmitter: IrTransmitter, signal: IrSignal, ownerId: String?, connection: AudioConnection?
    ): Result<Unit> {
        try {
            val patternHash = (signal as? IrSignal.Raw)?.patternMicros?.contentHashCode()
            android.util.Log.d("IrTransmitterManager", "Routing signal to ${transmitter.type}: $signal, patternHash=$patternHash")
        } catch (_: Throwable) {}

        val result = try {
            when {
                resolveActiveTransmitter() !== transmitter ->
                    Result.failure(TransmitRouteException(TransmitFailureReason.TRANSMITTER_CHANGED))
                transmitter === audioTransmitter -> audioTransmitter.transmit(signal, connection)
                else -> transmitter.transmit(signal)
            }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }

        try {
            android.util.Log.d("IrTransmitterManager", "Transmit completed via ${transmitter.type}: success=${result.isSuccess}, error=${result.exceptionOrNull()?.message}")
        } catch (_: Throwable) {}

        _lastTransmitLog.value = TransmitLog(
            timestamp = System.currentTimeMillis(),
            transmitterType = transmitter.type,
            signal = signal,
            isSuccess = result.isSuccess,
            errorMessage = result.exceptionOrNull()?.message,
            ownerId = ownerId,
            failureReason = result.exceptionOrNull()?.let { error ->
                when (error) {
                    is TransmitRouteException -> error.reason
                    is SecurityException -> TransmitFailureReason.PERMISSION_DENIED
                    else -> TransmitFailureReason.HARDWARE_ERROR
                }
            }
        )


        return result
    }

    private fun Intent.usbDeviceName(): String? = try {
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
        device?.deviceName
    } catch (_: Throwable) {
        null
    }

    private fun closeDetachedSessions(deviceName: String?) {
        try { usbSerialTransmitter.onDeviceDetached(deviceName) } catch (_: Throwable) {}
        try { tiqiaaTransmitter.onDeviceDetached(deviceName) } catch (_: Throwable) {}
        try { elkSmartTransmitter.onDeviceDetached(deviceName) } catch (_: Throwable) {}
    }

    fun release() {
        val uReceiver: BroadcastReceiver?
        val aReceiver: BroadcastReceiver?
        synchronized(this) {
            uReceiver = usbReceiver
            aReceiver = audioReceiver
            usbReceiver = null
            audioReceiver = null
        }
        try {
            uReceiver?.let { appContext.unregisterReceiver(it) }
        } catch (_: Throwable) {}
        try {
            aReceiver?.let { appContext.unregisterReceiver(it) }
        } catch (_: Throwable) {}
        if (usbPermissionsLazy.isInitialized()) {
            try { usbPermissionsLazy.value.close() } catch (_: Exception) {}
        }
        audioTransmitter.release()
        dispatchUsbClose {
            try { tiqiaaTransmitter.closeCachedSession() } catch (_: Throwable) {}
            try { elkSmartTransmitter.closeCachedSession() } catch (_: Throwable) {}
            try { usbSerialTransmitter.closeCachedSession() } catch (_: Throwable) {}
        }
        if (ownsScope) {
            scope.cancel()
        }
    }
}
