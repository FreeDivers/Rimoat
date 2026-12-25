package org.qinyan.rimoat.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ac.AcProtocolEngine
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * Standard traceable test suite for AC Protocol 670 (`R_air_58_1`).
 *
 * Verifies:
 * 1. `INDEPENDENT_REFERENCE` timer boundary samples (`0..1440` minutes across shutdown `0x20` and
 *    startup `0x40` flags) through `AcTimerOptions`, `SkyworthTimer670.restoreHours`, and `AcSignalStore`.
 * 2. `BEHAVIOR_SNAPSHOT` offline store samples through `AcSignalStore` (`POWER_ON` dual-frame wake +
 *    thermal/non-thermal restore order, `POWER_OFF`, `16°C`/`30°C` temperature bounds, `MODE`/`FAN`).
 * 3. Rejection paths for protocol-unsupported actions (`SWING`, `ION`, `TEMPERATURE_DISPLAY`, `CLEAN`),
 *    unknown protocol IDs, temperature bounds, and out-of-range timer durations, alongside full
 *    pure-Kotlin support for Protocol 670's declared extended actions and non-legacy states.
 * 4. Deliberate mutated-field, checksum-collision, frame-order, and timing-tolerance counterexamples.
 * 5. `INTERNAL_CONSISTENCY` checks across `ac_index.json`, `ac_features.json`, `catalog_v1.db`,
 *    all 8,400 basic state combinations, defensive cache cloning, 20-byte `nativeState()` layout,
 *    and complete removal of legacy `.so` / `ac_states.db` dependencies.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AcProtocolStandardSamplesTest {

    @get:Rule
    val strings = AppStringsResourceRule()

    private lateinit var app: Context
    private val storesToClose = mutableListOf<AcSignalStore>()
    private val tempFilesToDelete = mutableListOf<File>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        runBlocking {
            storesToClose.forEach { it.closeDatabaseForTest() }
            storesToClose.clear()
        }
        app.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        tempFilesToDelete.forEach { it.delete() }
        tempFilesToDelete.clear()
    }

    private fun newStore(): AcSignalStore = AcSignalStore(app).also { storesToClose += it }

    private fun locateRepoRoot(): File =
        listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    private fun extractAssetToTempFile(assetName: String): File {
        val temp = Files.createTempFile("rimoat-asset-", "-$assetName").toFile()
        tempFilesToDelete += temp
        app.assets.open(assetName).use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        return temp
    }

    @Test
    fun sampleCatalogDeclaresDistinctIdsEvidenceTiersAndSelfConsistentPayloads() {
        val all = Protocol670StandardSamples.allSamples
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue(all.any { it.evidenceKind == AcSampleEvidenceKind.INDEPENDENT_REFERENCE })
        assertTrue(all.any { it.evidenceKind == AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT })

        for (sample in all) {
            assertTrue("${sample.id} basis must be documented", sample.evidenceBasis.isNotBlank())
            assertEquals(Protocol670FrameCodec.CARRIER_HZ, sample.expectedCarrierHz)
            for (frame in sample.expectedFrames) {
                val bytes = frame.expectedBytes
                assertEquals("${sample.id} sync byte", Protocol670FrameCodec.SYNC_HEADER, bytes[0])
                assertEquals("${sample.id} checksum byte", bytes.take(13).sum() and 0xFF, bytes[13])
                for ((field, expectedValue) in frame.keyFields) {
                    assertEquals("${sample.id} ${frame.role} $field", expectedValue, field.extract(bytes))
                }
            }
        }
    }

    @Test
    fun timerBoundaryIndependentReferenceSamplesMatchHourRestorationCodecAndStore(): Unit = runBlocking {
        val store = newStore()
        val nativeModes = listOf(
            Protocol670FrameCodec.MODE_AUTO,
            Protocol670FrameCodec.MODE_FAN,
            Protocol670FrameCodec.MODE_DRY,
            Protocol670FrameCodec.MODE_HEAT,
            Protocol670FrameCodec.MODE_COOL
        )
        for (sample in Protocol670StandardSamples.timerIndependentReferences) {
            assertEquals(AcSampleEvidenceKind.INDEPENDENT_REFERENCE, sample.evidenceKind)
            assertEquals(AcAction.TIMER, sample.action)
            assertTrue(
                "${sample.id} should be supported by AcTimerOptions",
                AcTimerOptions.supports(Protocol670FrameCodec.PROTOCOL_ID, sample.inputSettings)
            )
            assertTrue(
                "${sample.id} should be supported directly by AcSignalStore",
                store.supportsAction(Protocol670FrameCodec.PROTOCOL_ID, sample.inputSettings, AcAction.TIMER)
            )
            val storeFrames = store.encode(Protocol670FrameCodec.PROTOCOL_ID, sample.inputSettings, AcAction.TIMER)
            Protocol670FrameCodec.verifySample(sample, storeFrames, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, storeFrames, sample.receiverTolerance)

            val minutes = sample.inputSettings.timerMinutes
            val timerFlag = if (sample.inputSettings.powerOn) 0x20 else 0x40
            val modesToVerify = if (minutes == 0) listOf(Protocol670FrameCodec.MODE_AUTO) else nativeModes

            for (preRestorationMode in modesToVerify) {
                val nativePreFrame = SkyworthTimer670Fixture.frame(
                    minutes = minutes,
                    timerFlag = timerFlag,
                    mode = preRestorationMode
                )
                val restored = SkyworthTimer670.restoreHours(nativePreFrame, minutes)
                val raw = IrSignal.Raw(restored[0], restored.copyOfRange(1, restored.size))

                Protocol670FrameCodec.verifySample(sample, listOf(raw), sample.digitalTolerance)
                Protocol670FrameCodec.verifySample(sample, listOf(raw), sample.receiverTolerance)
            }
        }
    }

    @Test
    fun storeBehaviorSnapshotSamplesCoverPowerOrderTemperatureBoundsAndModes(): Unit = runBlocking {
        val store = newStore()
        for (sample in Protocol670StandardSamples.storeBehaviorSnapshots) {
            assertEquals(AcSampleEvidenceKind.BEHAVIOR_SNAPSHOT, sample.evidenceKind)
            assertTrue(
                "${sample.id} must be supported in offline store",
                store.supportsAction(Protocol670FrameCodec.PROTOCOL_ID, sample.inputSettings, sample.action)
            )
            val encoded = store.encode(Protocol670FrameCodec.PROTOCOL_ID, sample.inputSettings, sample.action)
            Protocol670FrameCodec.verifySample(sample, encoded, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, encoded, sample.receiverTolerance)
        }
    }

    @Test
    fun unsupportedActionsTemperatureLimitsInvalidTimersAreRejectedAndDeclaredExtendedActionsEncode(): Unit = runBlocking {
        val store = newStore()
        val protocol = Protocol670FrameCodec.PROTOCOL_ID
        val base = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)

        // 1. Actions absent from Protocol 670's capability declaration (including legacy-ordinal SWING = 835).
        val protocolUnsupported = listOf(
            AcAction.SWING,
            AcAction.ION,
            AcAction.TEMPERATURE_DISPLAY,
            AcAction.CLEAN
        )
        val available = store.availableActions(protocol)
        for (unsupported in protocolUnsupported) {
            assertFalse("$unsupported must not be exposed for protocol 670", unsupported in available)
            assertFalse(store.supportsAction(protocol, base, unsupported))
            assertEquals(
                AcUnavailableReason.MISSING_SIGNAL,
                store.unavailableReason(protocol, base, unsupported)
            )
            assertThrows(IllegalStateException::class.java) {
                runBlocking { store.encode(protocol, base, unsupported) }
            }
        }

        // 2. Unknown protocol IDs.
        val unknownProtocol = 999_999
        assertTrue(store.availableActions(unknownProtocol).isEmpty())
        assertEquals(
            AcUnavailableReason.CAPABILITY_UNAVAILABLE,
            store.unavailableReason(unknownProtocol, base, AcAction.POWER_ON)
        )
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.supportedModes(unknownProtocol) }
        }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.encode(unknownProtocol, base, AcAction.POWER_ON) }
        }

        // 3. Temperature boundary guards and out-of-range state validation.
        val atMin = base.copy(temperature = AC_TEMP_RANGE.first)
        assertEquals(AcUnavailableReason.TEMPERATURE_MINIMUM, store.unavailableReason(protocol, atMin, AcAction.TEMP_DOWN))
        assertNull(store.unavailableReason(protocol, atMin, AcAction.TEMP_UP))
        assertEquals(AC_TEMP_RANGE.first, atMin.apply(AcAction.TEMP_DOWN).temperature)

        val atMax = base.copy(temperature = AC_TEMP_RANGE.last)
        assertEquals(AcUnavailableReason.TEMPERATURE_MAXIMUM, store.unavailableReason(protocol, atMax, AcAction.TEMP_UP))
        assertNull(store.unavailableReason(protocol, atMax, AcAction.TEMP_DOWN))
        assertEquals(AC_TEMP_RANGE.last, atMax.apply(AcAction.TEMP_UP).temperature)

        for (invalidTemp in listOf(15, 31)) {
            assertThrows(IllegalArgumentException::class.java) {
                base.copy(temperature = invalidTemp).stateKey(AcAction.TEMP_UP)
            }
        }
        for (invalidNativeTemp in listOf(15, 31)) {
            assertThrows(IllegalArgumentException::class.java) {
                base.copy(temperature = invalidNativeTemp).nativeState()
            }
        }

        // 4. Out-of-range timer durations and malformed timer payloads.
        for (invalidMinutes in listOf(-1, 1441)) {
            assertFalse(AcTimerOptions.supports(protocol, base.copy(timerMinutes = invalidMinutes)))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.supportsAction(protocol, base.copy(timerMinutes = invalidMinutes), AcAction.TIMER) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                base.apply(AcAction.TIMER, invalidMinutes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                base.copy(timerMinutes = invalidMinutes).nativeState()
            }
            assertThrows(IllegalArgumentException::class.java) {
                SkyworthTimer670.restoreHours(SkyworthTimer670Fixture.frame(0), invalidMinutes)
            }
        }

        // 5. Pure-Kotlin encoding for Protocol 670's declared extended actions and non-legacy states.
        for (extended in Protocol670AcEncoder.EXTENDED_DECLARED_ACTIONS) {
            assertTrue("$extended must be available in pure Kotlin", extended in available)
            val target = if (extended == AcAction.TIMER) base.apply(AcAction.TIMER, minutes = 60) else base.apply(extended)
            assertNull(store.unavailableReason(protocol, base, extended))
            assertTrue(store.supportsAction(protocol, target, extended))
            val frame = store.encode(protocol, target, extended).single()
            val decoded = Protocol670FrameCodec.decode(frame, PulseTimingTolerance.EXACT_DIGITAL)
            assertEquals(Protocol670FrameCodec.SYNC_HEADER, decoded.field(FrameField670.SYNC_BYTE))
            assertEquals(decoded.computedChecksum, decoded.field(FrameField670.CHECKSUM_BYTE))
        }

        val nonLegacyState = base.copy(turboOn = true)
        assertFalse(nonLegacyState.isLegacyState())
        assertTrue(store.supportsAction(protocol, nonLegacyState, AcAction.TEMP_UP))
        val nonLegacyDecoded = Protocol670FrameCodec.decode(
            store.encode(protocol, nonLegacyState, AcAction.TEMP_UP).single(),
            PulseTimingTolerance.EXACT_DIGITAL
        )
        assertEquals(Protocol670FrameCodec.SYNC_HEADER, nonLegacyDecoded.field(FrameField670.SYNC_BYTE))
        assertEquals(nonLegacyDecoded.computedChecksum, nonLegacyDecoded.field(FrameField670.CHECKSUM_BYTE))
    }

    @Test
    fun intentionalMutatedFieldCounterexamplesAreCaughtByVerifier(): Unit = runBlocking {
        val store = newStore()
        val powerOnSample = Protocol670StandardSamples.storeBehaviorSnapshots.first {
            it.id == "P670-SNAP-POWER-ON-COOL-26"
        }
        val validFrames = store.encode(
            Protocol670FrameCodec.PROTOCOL_ID,
            powerOnSample.inputSettings,
            powerOnSample.action
        )
        Protocol670FrameCodec.verifySample(powerOnSample, validFrames)

        // Counterexample 1: Mutate restore frame temperature byte from 26°C (0x4A) to 25°C (0x49)
        // AND recompute a valid modulo-256 checksum so framing + checksum checks alone would pass.
        val mutatedTempBytes = Protocol670FrameCodec.decode(validFrames[1]).bytes.copyOf().apply {
            this[1] = 0x49
            this[13] = take(13).sum() and 0xFF
        }
        val mutatedTempFrame = Protocol670FrameCodec.encodeBytesToRaw(mutatedTempBytes)
        val tempError = assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(powerOnSample, listOf(validFrames[0], mutatedTempFrame))
        }
        assertTrue(
            "Failure message must pinpoint TEMPERATURE_BYTE: ${tempError.message}",
            tempError.message.orEmpty().contains(FrameField670.TEMPERATURE_BYTE.name)
        )

        // Counterexample 2: Two distinct valid timer frames (0h01m vs 1h00m) naturally share checksum 0x67;
        // feeding the 60-minute frame to the 1-minute sample must fail on the hour/minute fields.
        val oneMinSample = Protocol670StandardSamples.timerIndependentReferences.first {
            it.id == "P670-REF-TIMER-MIN-1M-SHUTDOWN"
        }
        val sixtyMinRestored = SkyworthTimer670.restoreHours(SkyworthTimer670Fixture.frame(60, 0x20), 60)
        val sixtyMinRaw = IrSignal.Raw(sixtyMinRestored[0], sixtyMinRestored.copyOfRange(1, sixtyMinRestored.size))
        assertEquals(0x67, Protocol670FrameCodec.decode(sixtyMinRaw).field(FrameField670.CHECKSUM_BYTE))
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(oneMinSample, listOf(sixtyMinRaw))
        }

        // Counterexample 3: Reversing the dual-frame order of POWER_ON ([restore, wake]) must fail.
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(powerOnSample, validFrames.asReversed())
        }

        // Counterexample 4: Corrupting checksum byte without altering payload bytes must fail.
        val badChecksumBytes = Protocol670FrameCodec.decode(validFrames[0]).bytes.copyOf().apply {
            this[13] = this[13] xor 0x01
        }
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(
                powerOnSample,
                listOf(Protocol670FrameCodec.encodeBytesToRaw(badChecksumBytes), validFrames[1])
            )
        }

        // Counterexample 5: Timing jitter within ±10% receiver tolerance passes receiver mode,
        // fails exact digital mode, and jitter beyond ±10% fails receiver mode as well.
        val jitterWithinReceiverWindow = validFrames[0].patternMicros.copyOf().apply {
            this[0] = 3047 + 200
            this[4] = 554 - 40
            this[5] = 1662 + 120
        }
        val capturedFrames = listOf(IrSignal.Raw(38_600, jitterWithinReceiverWindow), validFrames[1])
        Protocol670FrameCodec.verifySample(
            powerOnSample,
            capturedFrames,
            PulseTimingTolerance.RECEIVER_CAPTURE_10_PERCENT
        )
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(powerOnSample, capturedFrames, PulseTimingTolerance.EXACT_DIGITAL)
        }
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(
                powerOnSample,
                listOf(IrSignal.Raw(38_000, jitterWithinReceiverWindow), validFrames[1]),
                PulseTimingTolerance.EXACT_DIGITAL
            )
        }

        val excessiveJitter = validFrames[0].patternMicros.copyOf().apply {
            this[4] = 554 + 95
        }
        assertThrows(AssertionError::class.java) {
            Protocol670FrameCodec.verifySample(
                powerOnSample,
                listOf(IrSignal.Raw(38_000, excessiveJitter), validFrames[1]),
                PulseTimingTolerance.RECEIVER_CAPTURE_10_PERCENT
            )
        }
    }

    @Test
    fun internalConsistencyChecksCatalogCrossReferenceStateLayoutAndOfflineInvariants(): Unit = runBlocking {
        val store = newStore()
        val protocol = Protocol670FrameCodec.PROTOCOL_ID

        // 1. Index, mode list, feature declaration, and timer option consistency.
        assertEquals(protocol, store.protocolFor(Protocol670FrameCodec.SOURCE_REMOTE_ID))
        assertEquals(AcMode.entries, store.supportedModes(protocol))

        val featuresRoot = app.assets.open("ac_features.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
        val declaredKeys = featuresRoot.getValue("$protocol").jsonObject.getValue("keys").jsonArray
            .map { it.jsonPrimitive.int }
            .toSet()
        assertEquals(
            setOf(800, 804, 811, 812, 832, 833, 834, 870, 871, 872, 873, 874, 875, 876, 877, 879, 880, 882, 883),
            declaredKeys
        )
        assertEquals((0..1440).toList(), AcTimerOptions.forProtocol(protocol, powerOn = true))
        assertEquals((0..1440).toList(), AcTimerOptions.forProtocol(protocol, powerOn = false))

        // 2. Cross-asset agreement between all 8 catalog_v1.db pairing signals for R_air_58_1 and AcSignalStore.
        val catalogFile = extractAssetToTempFile("catalog_v1.db")
        val catalogSignals = mutableMapOf<String, IrSignal.Raw>()
        SQLiteDatabase.openDatabase(catalogFile.path, null, SQLiteDatabase.OPEN_READONLY).use { catalogDb ->
            fun inflateText(blob: ByteArray): String =
                InflaterInputStream(ByteArrayInputStream(blob)).bufferedReader().use { it.readText() }

            val keySetBlob = catalogDb.rawQuery(
                "SELECT data FROM key_sets WHERE remote_id=? AND legacy=0",
                arrayOf(Protocol670FrameCodec.SOURCE_REMOTE_ID)
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getBlob(0)
            }
            val signalIds = Json.parseToJsonElement(inflateText(keySetBlob)).jsonArray
                .map { it.jsonArray[2].jsonPrimitive.content }
            for (signalId in signalIds) {
                catalogDb.rawQuery(
                    "SELECT frequency, pulses FROM signals WHERE signal_id=?",
                    arrayOf(signalId)
                ).use { cursor ->
                    assertTrue("Missing catalog signal $signalId", cursor.moveToFirst())
                    val freq = cursor.getInt(0)
                    val pulses = inflateText(cursor.getBlob(1))
                        .split(',')
                        .mapNotNull { token -> token.trim().toIntOrNull()?.let(::abs) }
                        .toIntArray()
                    catalogSignals[signalId] = IrSignal.Raw(freq, pulses)
                }
            }
        }

        val crossChecks = listOf(
            Triple("AC_670_K800_P1_M4_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL), AcAction.POWER_ON),
            Triple("AC_670_K800_P0_M4_T26_W4_S0", AcSettings(powerOn = false, temperature = 26, mode = AcMode.COOL), AcAction.POWER_OFF),
            Triple("AC_670_K811_P1_M4_T27_W4_S0", AcSettings(powerOn = true, temperature = 27, mode = AcMode.COOL), AcAction.TEMP_UP),
            Triple("AC_670_K812_P1_M4_T25_W4_S0", AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL), AcAction.TEMP_DOWN),
            Triple("AC_670_K832_P1_M2_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.DRY), AcAction.MODE),
            Triple("AC_670_K838_P1_M4_T26_W1_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.MEDIUM), AcAction.FAN),
            Triple("AC_670_K870_P1_M4_T26_W4_S1", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, isSwingOn = true), AcAction.WIND_DIRECTION)
        )
        for ((signalId, settings, action) in crossChecks) {
            val catalogRaw = checkNotNull(catalogSignals[signalId]) { "Expected $signalId in catalog_v1.db" }
            val storeFirstFrame = store.encode(protocol, settings, action).first()
            assertEquals("$signalId carrier", catalogRaw.frequencyHz, storeFirstFrame.frequencyHz)
            assertArrayEquals("$signalId pulses", catalogRaw.patternMicros, storeFirstFrame.patternMicros)
        }
        val quickCoolCatalog = checkNotNull(catalogSignals["AC_670_K882_P1_M3_T20_W4_S0"])
        val decodedQuickCatalog = Protocol670FrameCodec.decode(quickCoolCatalog, PulseTimingTolerance.EXACT_DIGITAL)
        assertEquals(Protocol670FrameCodec.SYNC_HEADER, decodedQuickCatalog.field(FrameField670.SYNC_BYTE))
        assertEquals(decodedQuickCatalog.computedChecksum, decodedQuickCatalog.field(FrameField670.CHECKSUM_BYTE))
        val quickCoolEncoded = store.encode(
            protocol,
            AcSettings().apply(AcAction.QUICK_COOL).copy(lightOn = false, sleepOn = true),
            AcAction.QUICK_COOL
        ).single()
        val decodedQuickEncoded = Protocol670FrameCodec.decode(quickCoolEncoded, PulseTimingTolerance.EXACT_DIGITAL)
        assertEquals(Protocol670FrameCodec.SYNC_HEADER, decodedQuickEncoded.field(FrameField670.SYNC_BYTE))
        assertEquals(0x04, decodedQuickEncoded.bytes[4] and 0x04)
        assertEquals(0x06, decodedQuickEncoded.bytes[6] and 0x06)
        assertEquals(decodedQuickEncoded.computedChecksum, decodedQuickEncoded.field(FrameField670.CHECKSUM_BYTE))

        // 3. Internal consistency of AcSettings.apply & 20-byte nativeState() for extended actions.
        val turboThenEco = AcSettings().apply(AcAction.TURBO).also {
            assertTrue(it.turboOn)
            assertFalse(it.ecoOn)
        }.apply(AcAction.ECO)
        assertFalse(turboThenEco.turboOn)
        assertTrue(turboThenEco.ecoOn)

        val startupTimer = AcSettings(powerOn = false, temperature = 24, mode = AcMode.HEAT, fanSpeed = AcFanSpeed.LOW)
            .apply(AcAction.TIMER, minutes = 90)
        assertFalse("TIMER on a powered-off unit must keep powerOn = false", startupTimer.powerOn)
        assertEquals(90, startupTimer.timerMinutes)
        val nativeBytes = startupTimer.nativeState()
        assertEquals(20, nativeBytes.size)
        assertEquals(0, nativeBytes[0].toInt())
        assertEquals(AcMode.HEAT.nativeValue, nativeBytes[1].toInt())
        assertEquals(24, nativeBytes[2].toInt())
        assertEquals(0, nativeBytes[3].toInt())
        assertEquals(1, nativeBytes[10].toInt())
        assertEquals(1, nativeBytes[16].toInt())
        assertEquals(0, nativeBytes[19].toInt())

        // 4. Defensive cloning of cached frames returned by AcSignalStore.encode.
        val firstEncode = store.encode(protocol, AcSettings(), AcAction.TEMP_UP)
        val originalLeadPulse = firstEncode[0].patternMicros[0]
        firstEncode[0].patternMicros[0] = 99_999
        val secondEncode = store.encode(protocol, AcSettings(), AcAction.TEMP_UP)
        assertEquals(originalLeadPulse, secondEncode[0].patternMicros[0])
        assertNotEquals(firstEncode[0].patternMicros[0], secondEncode[0].patternMicros[0])

        // 5. Framing and checksum invariants across all 7,200 declared basic states of Protocol 670.
        var checkedStates = 0
        for (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
            for (mode in AcMode.entries) {
                for (temp in AC_TEMP_RANGE) {
                    for (fan in AcFanSpeed.entries) {
                        for (swing in listOf(false, true)) {
                            for (counter in 0..1) {
                                val st = AcSettings(
                                    powerOn = action != AcAction.POWER_OFF,
                                    temperature = temp,
                                    mode = mode,
                                    fanSpeed = fan,
                                    isSwingOn = swing,
                                    counter = counter
                                )
                                val frame = checkNotNull(AcProtocolEngine.encodeSingleTableFrame(protocol, st, action))
                                val decoded = Protocol670FrameCodec.decode(frame)
                                assertEquals(Protocol670FrameCodec.SYNC_HEADER, decoded.field(FrameField670.SYNC_BYTE))
                                assertEquals(decoded.computedChecksum, decoded.field(FrameField670.CHECKSUM_BYTE))
                                checkedStates++
                            }
                        }
                    }
                }
            }
        }
        assertEquals(7_200, checkedStates)
    }

    @Test
    fun nativeLibrariesCmakeBridgeAndLegacyAcStatesDatabaseAreRemoved() {
        val root = locateRepoRoot()
        assertFalse(File(root, "app/src/main/cpp").exists())
        assertFalse(File(root, "app/src/main/jniLibs").exists())
        assertFalse(File(root, "app/src/main/assets/ac_states.db").exists())
        assertFalse(File(root, "core-data/src/main/java/org/qinyan/rimoat/data/NativeAcEncoder.kt").exists())
    }
}
