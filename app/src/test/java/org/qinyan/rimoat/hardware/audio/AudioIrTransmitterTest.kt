package org.qinyan.rimoat.hardware.audio

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioProfile
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitFailureReason
import org.qinyan.rimoat.hardware.TransmitRouteException
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingProgressStore
import org.qinyan.rimoat.ui.viewmodel.PairingTestSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.AudioProfileBuilder
import org.robolectric.shadows.ShadowAudioTrack
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@Implements(AudioTrack::class)
class FakeAudioTrackShadow : ShadowAudioTrack() {
    @RealObject private lateinit var track: AudioTrack
    private var preferred: AudioDeviceInfo? = null

    @Implementation
    override fun addOnRoutingChangedListener(listener: AudioRouting.OnRoutingChangedListener, handler: Handler?) {
        deliverRouteChange = { listener.onRoutingChanged(track) }
    }

    @Implementation
    fun setPreferredDevice(device: AudioDeviceInfo): Boolean {
        preferred = device
        return true
    }

    @Implementation
    override fun getRoutedDevice(): AudioDeviceInfo? = routeOverride ?: preferred

    @Implementation
    fun getBufferSizeInFrames() = 256

    @Implementation
    fun write(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        writeCount.incrementAndGet()
        onWrite?.invoke()
        return sizeInShorts
    }

    @Implementation
    override fun play() {
        lastSampleRate = track.sampleRate
        playCount.incrementAndGet()
    }

    @Implementation
    fun stop() {
        stopCount.incrementAndGet()
    }

    @Implementation
    fun release() {
        releaseCount.incrementAndGet()
    }

    companion object {
        var deliverRouteChange: (() -> Unit)? = null
        var onWrite: (() -> Unit)? = null
        var routeOverride: AudioDeviceInfo? = null
        var lastSampleRate: Int = 0
        val writeCount = AtomicInteger(0)
        val playCount = AtomicInteger(0)
        val stopCount = AtomicInteger(0)
        val releaseCount = AtomicInteger(0)

        fun resetCounts() {
            deliverRouteChange = null
            onWrite = null
            routeOverride = null
            lastSampleRate = 0
            writeCount.set(0)
            playCount.set(0)
            stopCount.set(0)
            releaseCount.set(0)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [FakeAudioTrackShadow::class])
class AudioIrTransmitterTest {
    private lateinit var app: Application
    private lateinit var audioManager: AudioManager
    private lateinit var tempDir: File

    private fun setOutputDeviceTypes(vararg types: Int) {
        val devices = types.map { type ->
            AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        }
        shadowOf(audioManager).setOutputDevices(devices)
    }

    @Before
    fun setup() {
        FakeAudioTrackShadow.resetCounts()
        app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        setOutputDeviceTypes(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        shadowOf(audioManager).setStreamMaxVolume(15)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 15, 0)
        shadowOf(audioManager).setIsStreamMute(AudioManager.STREAM_MUSIC, false)
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        tempDir = File(app.cacheDir, "audio-ir-test-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        FakeAudioTrackShadow.resetCounts()
        tempDir.deleteRecursively()
    }

    private fun sampleSignal() = IrSignal.Raw(38000, intArrayOf(1000, 1000))

    private fun confirmedTransmitter(): AudioIrTransmitter = AudioIrTransmitter(app).also {
        assertTrue(it.confirm(requireNotNull(it.output.value.connection)))
    }

    @Test
    fun detectsWiredAndUsbHeadsetOutputDevicesWithoutWritingAudio() = runBlocking {
        val transmitter = AudioIrTransmitter(app, refreshImmediately = false)

        setOutputDeviceTypes(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        transmitter.refreshState()
        assertFalse("Speaker and Bluetooth should not mark audio IR ready", transmitter.isReady.value)

        assertNull(transmitter.output.value.connection)
        for (type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)) {
            setOutputDeviceTypes(type)
            transmitter.refreshState()
            assertNotNull(transmitter.output.value.connection)
            assertFalse(transmitter.isReady.value)
            assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        }
        assertNull(shadowOf(audioManager).lastAudioFocusRequest)
        assertEquals(0, FakeAudioTrackShadow.writeCount.get())
        assertEquals(0, FakeAudioTrackShadow.playCount.get())

        setOutputDeviceTypes()
        transmitter.refreshState()
        assertFalse("Empty output device list should mark audio IR not ready", transmitter.isReady.value)
        assertNull(transmitter.output.value.connection)
    }

    @Test
    fun changingDevicesAndReconnectingInvalidatesEvenPreviouslyConfirmedOutput() = runBlocking {
        val transmitter = confirmedTransmitter()
        val original = requireNotNull(transmitter.output.value.connection)
        setOutputDeviceTypes(AudioDeviceInfo.TYPE_USB_HEADSET)
        assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        assertFalse(transmitter.confirm(original))
        val usb = requireNotNull(transmitter.output.value.connection)
        assertTrue(transmitter.confirm(usb))
        setOutputDeviceTypes()
        assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        setOutputDeviceTypes(AudioDeviceInfo.TYPE_USB_HEADSET)
        assertFalse(transmitter.confirm(usb))
        assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        assertEquals(0, FakeAudioTrackShadow.writeCount.get())
        assertTrue(transmitter.confirm(requireNotNull(transmitter.output.value.connection)))
        transmitter.transmit(sampleSignal()).getOrThrow()
        assertEquals(1, FakeAudioTrackShadow.writeCount.get())
    }

    @Test
    fun removalCallbackRevokesConfirmationEvenIfAndroidReusesTheSamePort() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val transmitter = confirmedTransmitter()
        try {
            transmitter.watchOutputs(scope)
            val previous = requireNotNull(transmitter.output.value.connection)
            val headset = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).single()
            shadowOf(audioManager).removeOutputDevice(headset, true)
            shadowOf(audioManager).addOutputDevice(headset, true)
            withTimeout(5_000) {
                transmitter.output.first { it.connection != null && it.connection !== previous }
            }
            assertFalse(transmitter.isReady.value)
            assertFalse(transmitter.confirm(previous))
            assertTrue(transmitter.transmit(sampleSignal()).isFailure)
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
        } finally {
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun ambiguousOutputsOrWrongSystemRouteNeverReceiveIrPcm() = runBlocking {
        val transmitter = confirmedTransmitter()
        setOutputDeviceTypes(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET)
        assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        assertTrue(transmitter.output.value.multiple)
        assertFalse(transmitter.isReady.value)
        setOutputDeviceTypes(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        transmitter.refreshState()
        assertTrue(transmitter.confirm(requireNotNull(transmitter.output.value.connection)))
        FakeAudioTrackShadow.routeOverride = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        val failure = transmitter.transmit(sampleSignal()).exceptionOrNull()
        assertEquals(TransmitFailureReason.AUDIO_ROUTE_CHANGED, (failure as TransmitRouteException).reason)
        assertFalse(transmitter.isReady.value)
        assertEquals(0, FakeAudioTrackShadow.writeCount.get())
    }

    @Test
    fun onlyRouteChangesDuringPlaybackInvalidateConfirmation() = runBlocking {
        val transmitter = confirmedTransmitter()
        val speaker = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).build()
        fun briefReroute() {
            FakeAudioTrackShadow.routeOverride = speaker
            requireNotNull(FakeAudioTrackShadow.deliverRouteChange).invoke()
            FakeAudioTrackShadow.routeOverride = null
        }
        transmitter.transmit(sampleSignal()).getOrThrow()
        briefReroute()
        assertTrue(transmitter.isReady.value)
        FakeAudioTrackShadow.onWrite = ::briefReroute
        val interrupted = transmitter.transmit(sampleSignal()).exceptionOrNull()
        assertEquals(TransmitFailureReason.AUDIO_ROUTE_CHANGED, (interrupted as TransmitRouteException).reason)
        assertFalse(transmitter.isReady.value)
        assertTrue(transmitter.transmit(sampleSignal()).isFailure)
        assertEquals(2, FakeAudioTrackShadow.writeCount.get())
    }

    @Test
    fun rejectsTransmissionWhenMediaVolumeIsZero() = runBlocking {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected failure when STREAM_MUSIC volume is 0", result.isFailure)
        assertEquals(app.getString(org.qinyan.rimoat.i18n.R.string.msg_audio_volume_muted), result.exceptionOrNull()?.message)
        assertEquals("AudioTrack must not play when volume is 0", 0, FakeAudioTrackShadow.playCount.get())
        assertNull(shadowOf(audioManager).lastAudioFocusRequest)
    }

    @Test
    fun rejectsTransmissionWhenMediaStreamIsMuted() = runBlocking {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
        shadowOf(audioManager).setIsStreamMute(AudioManager.STREAM_MUSIC, true)
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected failure when STREAM_MUSIC is muted", result.isFailure)
        assertEquals(app.getString(org.qinyan.rimoat.i18n.R.string.msg_audio_volume_muted), result.exceptionOrNull()?.message)
        assertEquals("AudioTrack must not play when media stream is muted", 0, FakeAudioTrackShadow.playCount.get())
        assertNull(shadowOf(audioManager).lastAudioFocusRequest)
    }

    @Test
    fun rejectsTransmissionWhenMediaVolumeIsBelowDriveThreshold() = runBlocking {
        shadowOf(audioManager).setStreamMaxVolume(15)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 11, 0) // 73% < 80%
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected failure when STREAM_MUSIC volume is below 80%", result.isFailure)
        assertEquals(
            app.getString(org.qinyan.rimoat.i18n.R.string.msg_audio_volume_too_low, 73, AudioIrTransmitter.MIN_DRIVE_VOLUME_PERCENT),
            result.exceptionOrNull()?.message
        )
        assertEquals("AudioTrack must not play at low volume", 0, FakeAudioTrackShadow.playCount.get())
        assertNull(shadowOf(audioManager).lastAudioFocusRequest)

        // Exact 80% threshold (12/15) must succeed.
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 12, 0)
        transmitter.transmit(sampleSignal()).getOrThrow()
        assertEquals(1, FakeAudioTrackShadow.writeCount.get())
    }

    @Test
    fun handlesNonPositiveMaxVolumeDefensivelyWithoutCrashing() = runBlocking {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
        shadowOf(audioManager).setStreamMaxVolume(0)
        assertEquals(5, audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(0, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())
        assertTrue("Non-positive maxVolume must not cause division error or false low-volume failure", result.isSuccess)
        assertEquals(1, FakeAudioTrackShadow.writeCount.get())
    }

    @Test
    fun upgradesSampleRateForHighFrequencyCarrierWhenDeviceSupports96k() = runBlocking {
        val profile96k = AudioProfileBuilder.newBuilder()
            .setFormat(AudioFormat.ENCODING_PCM_16BIT)
            .setSamplingRates(intArrayOf(48_000, 96_000))
            .setChannelMasks(intArrayOf(AudioFormat.CHANNEL_OUT_STEREO))
            .setChannelIndexMasks(intArrayOf())
            .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
            .build()
        val dac = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_USB_HEADSET)
            .setProfiles(listOf(profile96k))
            .build()
        shadowOf(audioManager).setOutputDevices(listOf(dac))

        val transmitter = confirmedTransmitter()

        // 56 kHz carrier upgrades AudioTrack sample rate to 96 kHz.
        transmitter.transmit(IrSignal.Raw(56_000, intArrayOf(1000, 1000))).getOrThrow()
        assertEquals(96_000, FakeAudioTrackShadow.lastSampleRate)

        // Standard 38 kHz carrier stays on 48 kHz.
        transmitter.transmit(IrSignal.Raw(38_000, intArrayOf(1000, 1000))).getOrThrow()
        assertEquals(48_000, FakeAudioTrackShadow.lastSampleRate)

        // 48 kHz-only device rejects 56 kHz carrier cleanly.
        val profile48k = AudioProfileBuilder.newBuilder()
            .setFormat(AudioFormat.ENCODING_PCM_16BIT)
            .setSamplingRates(intArrayOf(48_000))
            .setChannelMasks(intArrayOf(AudioFormat.CHANNEL_OUT_STEREO))
            .setChannelIndexMasks(intArrayOf())
            .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
            .build()
        val jack48k = AudioDeviceInfoBuilder.newBuilder()
            .setType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            .setProfiles(listOf(profile48k))
            .build()
        shadowOf(audioManager).setOutputDevices(listOf(jack48k))
        transmitter.refreshState()
        assertTrue(transmitter.confirm(requireNotNull(transmitter.output.value.connection)))
        val rejected = transmitter.transmit(IrSignal.Raw(56_000, intArrayOf(1000, 1000)))
        assertTrue(rejected.isFailure)
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun requestsTransientExclusiveAudioFocusAndAbandonsAfterPlayback() = runBlocking {
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected success with audible volume and granted focus: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(1, FakeAudioTrackShadow.writeCount.get())
        assertEquals(1, FakeAudioTrackShadow.playCount.get())
        val shadow = shadowOf(audioManager)
        val requested = shadow.lastAudioFocusRequest
        assertNotNull("Expected audio focus request during playback", requested)
        val focusRequest = requested!!.audioFocusRequest
        assertNotNull("Expected AudioFocusRequest on API 26+", focusRequest)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, focusRequest.focusGain)
        assertEquals(focusRequest, shadow.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun failsWhenAudioFocusIsDenied() = runBlocking {
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected failure when audio focus request is denied", result.isFailure)
        assertEquals(app.getString(org.qinyan.rimoat.i18n.R.string.msg_audio_focus_denied), result.exceptionOrNull()?.message)
        assertEquals("AudioTrack must not play when audio focus is denied", 0, FakeAudioTrackShadow.playCount.get())
        assertNotNull(shadowOf(audioManager).lastAudioFocusRequest)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.N], shadows = [FakeAudioTrackShadow::class])
    fun requestsAndAbandonsLegacyAudioFocusOnApi24() = runBlocking {
        val transmitter = confirmedTransmitter()

        val result = transmitter.transmit(sampleSignal())

        assertTrue("Expected success on API 24: ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(1, FakeAudioTrackShadow.playCount.get())
        val shadow = shadowOf(audioManager)
        val requested = shadow.lastAudioFocusRequest
        assertNotNull("Expected legacy audio focus request on API 24", requested)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, requested!!.durationHint)
        assertEquals(AudioManager.STREAM_MUSIC, requested.streamType)
        assertEquals(requested.listener, shadow.lastAbandonedAudioFocusListener)
    }

    @Test
    fun pairingCanOnlyConfirmAnExplicitlyAuthorizedAudioSend() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = IrTransmitterManager(app, scope)
        try {
            manager.refreshHardware()
            manager.mockTransmitter.simulateDelayMs = 0
            val key = RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560))
            val state = MutableStateFlow(AddRemoteUiState(
                step = AddRemoteStep.WIZARD,
                remotes = listOf(IrRemoteModel("tv", 1, "TV", 1, "A", "A", 1, "Model", 1))
            ))
            val pairing = PairingTestSession(
                scope, state, manager, IrDatabaseRepository(app), PairingProgressStore(SavedStateHandle())
            ) { signals, owner -> manager.transmitWithReceipt(signals, owner) }
            suspend fun tryButton(): AddRemoteUiState {
                pairing.testSignal(key)
                return withTimeout(5_000) { state.first { !it.isSendingTest } }
            }

            val simulated = tryButton()
            assertTrue(simulated.observations.getValue(key.id).simulated)
            assertFalse(simulated.canConfirmTest)
            assertNull(simulated.testedButton)
            manager.selectTransmitterType(TransmitterType.AUDIO)
            val blocked = tryButton()
            assertFalse(blocked.canConfirmTest)
            assertNull(blocked.testedButton)
            pairing.confirmTest(true)
            assertTrue(state.value.verifiedFunctions.isEmpty())
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            assertTrue(manager.confirmAudioAccessory(requireNotNull(manager.audioTransmitter.output.value.connection)))
            assertFalse(state.value.canConfirmTest)
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            val sent = tryButton()
            assertTrue(sent.canConfirmTest)
            assertEquals(key, sent.testedButton)
            assertEquals(1, FakeAudioTrackShadow.writeCount.get())
        } finally {
            manager.release()
            scope.cancel()
        }
    }

    @Test
    fun unconfirmedAndMutedAudioDoNotRecordSuccessOrCommitAcState() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val manager = IrTransmitterManager(app, scope)
        try {
            manager.refreshHardware()
            manager.selectTransmitterType(TransmitterType.AUDIO)
            val initialSettings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL)
            var currentProfile = RemoteProfile(
                id = "ac-audio",
                name = "Test AC",
                category = DeviceCategory.AC,
                acProtocolId = 27,
                acSettings = initialSettings
            )
            var committedCount = 0
            val journal = RemoteCommandJournal(File(tempDir, "journal.json"))
            val encoder = object : AcSignalEncoder {
                override suspend fun supportsAction(protocol: Int, settings: AcSettings, action: AcAction) = true
                override suspend fun protocolFor(sourceRemoteId: String) = 27
                override suspend fun supportedModes(protocol: Int) = AcMode.entries.toList()
                override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction) = listOf(sampleSignal())
            }
            val executor = RemoteCommandExecutor(
                readProfile = { currentProfile },
                commitSettings = { _, next ->
                    committedCount++
                    currentProfile = currentProfile.copy(acSettings = next)
                },
                encoder = encoder,
                route = { manager.currentTransmitterType() },
                transmit = { signals, owner, expectedType, beforeTransmission ->
                    manager.transmitWithReceipt(signals, owner, expectedType, beforeTransmission).getOrThrow()
                },
                journal = journal
            )

            suspend fun changeTemperature() = runCatching {
                executor.changeAc("ac-audio") { state, _ ->
                    state.copy(temperature = state.temperature + 1) to AcAction.TEMP_UP
                }
            }

            assertTrue(changeTemperature().isFailure)
            assertEquals(TransmitFailureReason.AUDIO_CONFIRMATION_REQUIRED, manager.lastTransmitLog.value?.failureReason)
            assertTrue(journal.records.value.isEmpty())
            assertEquals(0, committedCount)
            assertEquals(initialSettings, currentProfile.acSettings)
            assertTrue(manager.confirmAudioAccessory(requireNotNull(manager.audioTransmitter.output.value.connection)))
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            assertTrue("Command execution should fail when media volume is 0", changeTemperature().isFailure)
            assertEquals("AC settings must not be committed on rejected audio send", 0, committedCount)
            assertEquals(initialSettings, currentProfile.acSettings)
            assertTrue("Command journal must not record a rejected send", journal.records.value.isEmpty())
            val log = manager.lastTransmitLog.value
            assertNotNull(log)
            assertEquals(TransmitterType.AUDIO, log!!.transmitterType)
            assertFalse("Last transmit log must not be marked successful", log.isSuccess)
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 15, 0)
            manager.selectTransmitterType(null)
            manager.mockTransmitter.simulateDelayMs = 0
            assertTrue(changeTemperature().getOrThrow()!!.simulated)
            assertTrue(journal.records.value.getValue("ac-audio").simulated)
            assertEquals(27, journal.records.value.getValue("ac-audio").demoSettings?.temperature)
            assertEquals(initialSettings, currentProfile.acSettings)
            assertEquals(0, committedCount)
            assertEquals(0, FakeAudioTrackShadow.writeCount.get())
            assertTrue(manager.confirmAudioAccessory(requireNotNull(manager.audioTransmitter.output.value.connection)))
            assertFalse(changeTemperature().getOrThrow()!!.simulated)
            assertEquals(1, FakeAudioTrackShadow.writeCount.get())
            assertEquals(1, committedCount)
            assertEquals(27, currentProfile.acSettings.temperature)
            assertFalse(journal.records.value.getValue("ac-audio").simulated)
        } finally {
            manager.release()
            scope.cancel()
        }
    }
}
