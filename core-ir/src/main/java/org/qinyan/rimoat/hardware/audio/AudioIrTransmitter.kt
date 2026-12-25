package org.qinyan.rimoat.hardware.audio

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitter
import org.qinyan.rimoat.hardware.TransmitFailureReason
import org.qinyan.rimoat.hardware.TransmitRouteException
import org.qinyan.rimoat.hardware.TransmitterType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Identity is scoped to one uninterrupted connection, even if Android reuses the port ID. */
class AudioConnection @androidx.annotation.VisibleForTesting constructor(val device: AudioDeviceInfo)

data class AudioOutputState(
    val connection: AudioConnection? = null,
    val multiple: Boolean = false,
    val confirmed: Boolean = false
)

private fun AudioDeviceInfo.isWiredOutput(): Boolean = when (type) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> true
    else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && type == AudioDeviceInfo.TYPE_USB_HEADSET
}

private fun AudioDeviceInfo.matches(other: AudioDeviceInfo): Boolean =
    id == other.id && type == other.type && (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || address == other.address)

/**
 * IR transmitter for 3.5mm headphone jack accessories.
 *
 * Drives anti-parallel infrared diodes plugged into the audio jack using ultrasonic differential PCM.
 */
class AudioIrTransmitter(
    private val context: Context,
    refreshImmediately: Boolean = true
) : IrTransmitter {
    private val TAG = "AudioIrTransmitter"
    private val audioManager by lazy { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }

    override val type: TransmitterType = TransmitterType.AUDIO

    private val _isReady = MutableStateFlow(false)
    override val isReady: StateFlow<Boolean> = _isReady.asStateFlow()
    private val _output = MutableStateFlow(AudioOutputState())
    val output = _output.asStateFlow()
    @androidx.annotation.VisibleForTesting
    val confirmedConnection: AudioConnection?
        get() = output.value.takeIf { it.confirmed }?.connection
    private var callback: AudioDeviceCallback? = null
    private var released = false

    init {
        if (refreshImmediately) refreshState()
    }

    @Synchronized
    @androidx.annotation.VisibleForTesting
    fun watchOutputs(scope: CoroutineScope) {
        val manager = audioManager ?: return
        if (released || callback != null) return
        val observer = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (addedDevices.any { it.isWiredOutput() }) scope.launch(Dispatchers.IO) { refreshState() }
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                val current = output.value.connection
                if (current != null && removedDevices.any { it.matches(current.device) }) invalidate(current)
                if (removedDevices.any { it.isWiredOutput() }) scope.launch(Dispatchers.IO) { refreshState() }
            }
        }
        manager.registerAudioDeviceCallback(observer, null)
        callback = observer
    }

    @Synchronized
    @androidx.annotation.VisibleForTesting
    fun release() {
        released = true
        invalidate()
        callback?.let { runCatching { audioManager?.unregisterAudioDeviceCallback(it) } }
        callback = null
    }

    @Synchronized
    @androidx.annotation.VisibleForTesting
    fun invalidate(expected: AudioConnection? = null) {
        if (expected != null && expected !== output.value.connection) return
        updateOutput(AudioOutputState())
    }

    @Synchronized
    @androidx.annotation.VisibleForTesting
    fun clearConfirmation() {
        val current = confirmedConnection ?: return
        updateOutput(AudioOutputState(AudioConnection(current.device)))
    }

    @Synchronized
    fun refreshState() {
        if (released) return
        val devices = try {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.filter { it.isWiredOutput() }.orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        val device = devices.singleOrNull()
        if (device != null && output.value.connection?.device?.matches(device) == true) return
        updateOutput(AudioOutputState(device?.let(::AudioConnection), multiple = devices.size > 1))
    }

    private fun updateOutput(state: AudioOutputState) {
        _output.value = state
        _isReady.value = state.confirmed
    }

    @Synchronized
    @androidx.annotation.VisibleForTesting
    fun confirm(connection: AudioConnection): Boolean {
        refreshState()
        if (connection !== output.value.connection) return false
        updateOutput(AudioOutputState(connection, confirmed = true))
        return true
    }

    private fun invalidRoute(): TransmitRouteException {
        val current = output.value
        return TransmitRouteException(when {
            current.multiple -> TransmitFailureReason.AUDIO_MULTIPLE_OUTPUTS
            current.connection == null -> TransmitFailureReason.AUDIO_OUTPUT_MISSING
            current.confirmed -> TransmitFailureReason.TRANSMITTER_CHANGED
            else -> TransmitFailureReason.AUDIO_CONFIRMATION_REQUIRED
        })
    }

    private fun AudioTrack.routesTo(connection: AudioConnection): Boolean {
        val routed = if (Build.VERSION.SDK_INT >= 36) routedDevices.singleOrNull() else routedDevice
        return routed?.matches(connection.device) == true
    }

    @Synchronized
    private fun rejectRoute(connection: AudioConnection): Result<Unit> {
        if (confirmedConnection === connection) clearConfirmation()
        return Result.failure(TransmitRouteException(TransmitFailureReason.AUDIO_ROUTE_CHANGED))
    }

    companion object {
        const val MIN_DRIVE_VOLUME_PERCENT: Int = 80
    }

    private fun querySupportedSampleRates(device: AudioDeviceInfo): IntArray {
        val rates = LinkedHashSet<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                for (profile in device.audioProfiles) {
                    if (profile.format == AudioFormat.ENCODING_PCM_16BIT ||
                        profile.format == AudioFormat.ENCODING_DEFAULT
                    ) {
                        for (rate in profile.sampleRates) {
                            if (rate > 0) rates.add(rate)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        try {
            for (rate in device.sampleRates) {
                if (rate > 0) rates.add(rate)
            }
        } catch (_: Throwable) {
        }
        return rates.toIntArray()
    }

    private fun validateMediaVolume(am: AudioManager): Result<Unit> {
        val currentVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (currentVolume <= 0 || am.isStreamMute(AudioManager.STREAM_MUSIC)) {
            return Result.failure(IllegalStateException(AppStrings.get(R.string.msg_audio_volume_muted)))
        }
        val maxVolume = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (maxVolume > 0 && currentVolume.toLong() * 100L < maxVolume.toLong() * MIN_DRIVE_VOLUME_PERCENT.toLong()) {
            val currentPercent = ((currentVolume.toLong() * 100L) / maxVolume.toLong()).toInt().coerceIn(0, 100)
            return Result.failure(
                IllegalStateException(
                    AppStrings.get(R.string.msg_audio_volume_too_low, currentPercent, MIN_DRIVE_VOLUME_PERCENT)
                )
            )
        }
        return Result.success(Unit)
    }

    private class FocusHandle(
        private val am: AudioManager,
        private val request: AudioFocusRequest?,
        private val listener: AudioManager.OnAudioFocusChangeListener
    ) {
        fun abandon() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) {
                    am.abandonAudioFocusRequest(request)
                } else {
                    @Suppress("DEPRECATION")
                    am.abandonAudioFocus(listener)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun acquireTransientExclusiveFocus(
        am: AudioManager,
        attributes: AudioAttributes,
        onFocusLost: () -> Unit
    ): FocusHandle? {
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            ) {
                onFocusLost()
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(listener)
                .build()
            val granted = am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (granted) FocusHandle(am, request, listener) else null
        } else {
            @Suppress("DEPRECATION")
            val granted = am.requestAudioFocus(
                listener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (granted) FocusHandle(am, null, listener) else null
        }
    }

    override suspend fun transmit(signal: IrSignal): Result<Unit> = transmit(signal, confirmedConnection)

    @androidx.annotation.VisibleForTesting
    suspend fun transmit(signal: IrSignal, connection: AudioConnection?): Result<Unit> = withContext(Dispatchers.IO) {
        refreshState()
        val am = audioManager
        if (connection == null || confirmedConnection !== connection || am == null) {
            return@withContext Result.failure(invalidRoute())
        }
        validateMediaVolume(am).onFailure { return@withContext Result.failure(it) }
        val rawSignal = when (signal) {
            is IrSignal.Raw -> signal
            is IrSignal.Nec -> IrProtocolEncoder.encodeNec(signal)
        }

        val supportedRates = querySupportedSampleRates(connection.device)
        val sampleRate = AudioPcmBuilder.selectSampleRate(
            carrierHz = rawSignal.frequencyHz,
            supportedSampleRates = supportedRates
        )

        val pcm = try {
            AudioPcmBuilder.buildStereoPcm(
                carrierHz = rawSignal.frequencyHz,
                patternMicros = rawSignal.patternMicros,
                sampleRate = sampleRate
            )
        } catch (e: IllegalArgumentException) {
            return@withContext Result.failure(e)
        }

        if (pcm.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException(AppStrings.get(R.string.msg_audio_pcm_empty)))
        }

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        var track: AudioTrack? = null
        val routingLock = Any()
        var monitoring = true
        val focusLost = CompletableDeferred<Unit>()
        val focusHandle = acquireTransientExclusiveFocus(am, attributes) {
            if (focusLost.complete(Unit)) {
                synchronized(routingLock) {
                    if (monitoring) {
                        runCatching { track?.pause(); track?.flush() }
                    }
                }
            }
        } ?: return@withContext Result.failure(IllegalStateException(AppStrings.get(R.string.msg_audio_focus_denied)))

        val listener = AudioRouting.OnRoutingChangedListener { routing ->
            synchronized(routingLock) {
                // Android may deliver an already queued callback after the track is released.
                if (monitoring && routing is AudioTrack && !routing.routesTo(connection)) {
                    rejectRoute(connection)
                    runCatching { routing.pause(); routing.flush() }
                }
            }
        }

        try {
            val createdTrack = AudioTrack(
                attributes,
                format,
                maxOf(pcm.size * 2, AudioTrack.getMinBufferSize(format.sampleRate, format.channelMask, format.encoding)),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            synchronized(routingLock) { track = createdTrack }
            if (confirmedConnection !== connection || !createdTrack.setPreferredDevice(connection.device)) {
                return@withContext rejectRoute(connection)
            }

            // Android exposes the actual route only after play(). Start with an empty stream.
            createdTrack.addOnRoutingChangedListener(listener, null)
            createdTrack.play()
            refreshState()
            if (confirmedConnection !== connection || !createdTrack.routesTo(connection)) {
                return@withContext rejectRoute(connection)
            }
            if (focusLost.isCompleted) {
                Log.w(TAG, "Audio focus lost before IR write; aborting")
                return@withContext Result.failure(IllegalStateException(AppStrings.get(R.string.msg_audio_focus_denied)))
            }

            // Short signals need trailing silence to reach the streaming start threshold.
            val samples = if (pcm.size < createdTrack.bufferSizeInFrames * 2) pcm.copyOf(createdTrack.bufferSizeInFrames * 2) else pcm
            val written = createdTrack.write(samples, 0, samples.size)
            if (written != samples.size) {
                Log.w(TAG, "AudioTrack short write: $written/${samples.size}")
                return@withContext Result.failure(IllegalStateException(AppStrings.get(R.string.msg_audio_write_incomplete)))
            }

            val playbackMs = AudioPcmBuilder.calculatePlaybackDurationMs(samples.size, sampleRate) + 60L
            val interruptedByFocusLoss = withTimeoutOrNull(playbackMs) {
                focusLost.await()
                true
            } == true
            if (interruptedByFocusLoss || focusLost.isCompleted) {
                Log.w(TAG, "Audio focus lost during IR transmit; aborting")
                return@withContext Result.failure(IllegalStateException(AppStrings.get(R.string.msg_audio_focus_denied)))
            }
            refreshState()
            if (confirmedConnection !== connection || !createdTrack.routesTo(connection)) return@withContext rejectRoute(connection)

            Result.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            Log.e(TAG, "AudioTrack IR transmit error: ${e.message}", e)
            Result.failure(e)
        } finally {
            synchronized(routingLock) { monitoring = false }
            try { track?.removeOnRoutingChangedListener(listener) } catch (_: Exception) {}
            try { track?.pause(); track?.flush() } catch (_: Exception) {}
            try { track?.stop() } catch (_: Exception) {}
            try { track?.release() } catch (_: Exception) {}
            focusHandle.abandon()
        }
    }
}
