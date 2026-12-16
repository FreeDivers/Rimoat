package org.qinyan.rimoat.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.pm.PackageInfoCompat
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
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * Offline parity and routing verification for the pure-Kotlin AC Protocol 670 (`R_air_58_1`) encoder.
 *
 * All comparisons against the bundled state table, standard sample catalog, pairing database,
 * and timer hour-restoration codec execute strictly offline in tests; each runtime encode call
 * through `AcSignalStore` takes exactly one execution path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Protocol670PilotEncoderTest {

    @get:Rule
    val strings = AppStringsResourceRule()

    private lateinit var app: Context
    private val storesToClose = mutableListOf<AcSignalStore>()
    private val tempFilesToDelete = mutableListOf<File>()

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        assertFalse("JVM unit tests exercise the non-ARM fallback boundary", NativeAcEncoder.available)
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

    private fun newPilotStore(): AcSignalStore =
        AcSignalStore(app).also {
            assertTrue("Default AcSignalStore enables Protocol 670 legacy pilot", it.useProtocol670Pilot)
            storesToClose += it
        }

    private fun newRollbackStore(): AcSignalStore =
        AcSignalStore.createForTest(app, useProtocol670Pilot = false).also {
            assertFalse("Rollback store disables Protocol 670 legacy pilot", it.useProtocol670Pilot)
            storesToClose += it
        }

    private fun locateRepoRoot(): File =
        listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    private fun extractAssetToTempFile(assetName: String): File {
        val temp = Files.createTempFile("rimoat-p670-", "-$assetName").toFile()
        tempFilesToDelete += temp
        app.assets.open(assetName).use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        return temp
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun writeSentinelAcDatabase(target: File, protocolId: Int, stateKey: Int, markerPulses: IntArray) {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        val raw = ByteBuffer.allocate(markerPulses.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (pulse in markerPulses) putInt(pulse)
        }.array()
        val deflated = ByteArrayOutputStream().apply {
            DeflaterOutputStream(this).use { it.write(raw) }
        }.toByteArray()
        SQLiteDatabase.openOrCreateDatabase(target, null).use { db ->
            db.execSQL("CREATE TABLE metadata(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE frames(id INTEGER PRIMARY KEY, frequency INTEGER NOT NULL, pattern BLOB NOT NULL)")
            db.execSQL(
                "CREATE TABLE states(protocol_id INTEGER, state_key INTEGER, frame_id INTEGER NOT NULL, " +
                    "PRIMARY KEY(protocol_id, state_key)) WITHOUT ROWID"
            )
            db.execSQL("INSERT INTO metadata VALUES ('version', '1')")
            db.execSQL("INSERT INTO frames VALUES (1, 38000, ?)", arrayOf(deflated))
            db.execSQL(
                "INSERT INTO states VALUES (?, ?, 1)",
                arrayOf(protocolId, stateKey)
            )
        }
    }

    @Test
    fun capabilityDeclarationsAndActionPartitionMatchBetweenPilotAndRollbackPaths(): Unit = runBlocking {
        val legacy = Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS
        val nativeOnly = Protocol670AcEncoder.NATIVE_ROUTED_DECLARED_ACTIONS
        val unsupported = Protocol670AcEncoder.UNSUPPORTED_PROTOCOL_ACTIONS

        // Every AcAction must fall into exactly one partition.
        assertTrue(legacy.intersect(nativeOnly).isEmpty())
        assertTrue(legacy.intersect(unsupported).isEmpty())
        assertTrue(nativeOnly.intersect(unsupported).isEmpty())
        assertEquals(AcAction.entries.toSet(), legacy + nativeOnly + unsupported)

        val featuresRoot = app.assets.open("ac_features.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
        val declaredKeys = featuresRoot.getValue("${Protocol670AcEncoder.PROTOCOL_ID}").jsonObject
            .getValue("keys").jsonArray
            .map { it.jsonPrimitive.int }
            .toSet()
        assertEquals((legacy + nativeOnly).map { it.keyType }.toSet(), declaredKeys)
        assertTrue(unsupported.none { it.keyType in declaredKeys })

        val pilot = newPilotStore()
        val rollback = newRollbackStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID

        assertEquals(protocol, pilot.protocolFor(Protocol670AcEncoder.SOURCE_REMOTE_ID))
        assertEquals(rollback.protocolFor(Protocol670AcEncoder.SOURCE_REMOTE_ID), pilot.protocolFor(Protocol670AcEncoder.SOURCE_REMOTE_ID))
        assertEquals(rollback.supportedModes(protocol), pilot.supportedModes(protocol))
        assertEquals(legacy, pilot.availableActions(protocol))
        assertEquals(rollback.availableActions(protocol), pilot.availableActions(protocol))

        val testStates = listOf(
            AcSettings(powerOn = true, temperature = 16, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO),
            AcSettings(powerOn = true, temperature = 26, mode = AcMode.DRY, fanSpeed = AcFanSpeed.LOW, isSwingOn = true, counter = 1),
            AcSettings(powerOn = true, temperature = 30, mode = AcMode.HEAT, fanSpeed = AcFanSpeed.HIGH),
            AcSettings(powerOn = false, temperature = 24, mode = AcMode.AUTO, fanSpeed = AcFanSpeed.MEDIUM),
            AcSettings(powerOn = true, temperature = 26, turboOn = true),
            AcSettings(powerOn = true, temperature = 26, timerMinutes = 60),
            AcSettings(powerOn = true, temperature = 26, lightOn = false),
            AcSettings(powerOn = true, temperature = 31)
        )

        for (state in testStates) {
            for (action in AcAction.entries) {
                assertEquals(
                    "supportsAction parity for state=$state action=$action",
                    rollback.supportsAction(protocol, state, action),
                    pilot.supportsAction(protocol, state, action)
                )
                assertEquals(
                    "unavailableReason parity for state=$state action=$action",
                    rollback.unavailableReason(protocol, state, action),
                    pilot.unavailableReason(protocol, state, action)
                )
            }
        }

        // Verify boundary rejection parity on out-of-range temperature below 16 C.
        val belowFloor = AcSettings(temperature = 15)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { pilot.supportsAction(protocol, belowFloor, AcAction.TEMP_UP) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { rollback.supportsAction(protocol, belowFloor, AcAction.TEMP_UP) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { pilot.encode(protocol, belowFloor, AcAction.TEMP_UP) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { rollback.encode(protocol, belowFloor, AcAction.TEMP_UP) }
        }
    }

    @Test
    fun exhaustiveParityAgainstAll8400BundledStatesInAcStatesDb(): Unit = runBlocking {
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        val modesByNativeValue = AcMode.entries.associateBy { it.nativeValue }
        val legacyActions = AcAction.entries.take(7)

        val statesDbFile = extractAssetToTempFile("ac_states.db")
        val decodedByKey = HashMap<Int, IntArray>(8_400)
        var verifiedRows = 0
        var verifiedDeclaredRows = 0
        var verifiedUndeclaredSwingSlots = 0

        SQLiteDatabase.openDatabase(statesDbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(
                "SELECT s.state_key, f.frequency, f.pattern " +
                    "FROM states s JOIN frames f ON f.id = s.frame_id WHERE s.protocol_id=? ORDER BY s.state_key",
                arrayOf("$protocol")
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val stateKey = cursor.getInt(0)
                    val frequency = cursor.getInt(1)
                    val inflated = InflaterInputStream(ByteArrayInputStream(cursor.getBlob(2))).use { it.readBytes() }
                    val buffer = ByteBuffer.wrap(inflated).order(ByteOrder.LITTLE_ENDIAN)
                    val dbPulses = IntArray(inflated.size / 4) { buffer.int }

                    val temperature = (stateKey and 0xF) + AC_TEMP_RANGE.first
                    val mode = checkNotNull(modesByNativeValue[(stateKey ushr 4) and 0x7])
                    val fan = AcFanSpeed.entries[(stateKey ushr 7) and 0x3]
                    val isSwingOn = ((stateKey ushr 9) and 0x1) == 1
                    val action = legacyActions[(stateKey ushr 10) and 0x7]
                    val counter = (stateKey ushr 13) and 0x1

                    val settings = AcSettings(
                        powerOn = action != AcAction.POWER_OFF,
                        temperature = temperature,
                        mode = mode,
                        fanSpeed = fan,
                        isSwingOn = isSwingOn,
                        counter = counter
                    )
                    assertEquals(stateKey, settings.stateKey(action, counter))

                    val encoded = if (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
                        verifiedDeclaredRows++
                        Protocol670AcEncoder.encodeSingleLegacyFrame(settings, action, counter)
                    } else {
                        assertEquals(AcAction.SWING, action)
                        verifiedUndeclaredSwingSlots++
                        Protocol670AcEncoder.encodeLegacyTableFrame(settings, action, counter)
                    }

                    assertEquals("Carrier for stateKey=$stateKey", frequency, encoded.frequencyHz)
                    assertEquals(Protocol670AcEncoder.CARRIER_HZ, encoded.frequencyHz)
                    assertEquals(Protocol670AcEncoder.PULSE_COUNT, encoded.patternMicros.size)
                    assertArrayEquals("Pulses for stateKey=$stateKey ($action)", dbPulses, encoded.patternMicros)

                    val decoded = Protocol670FrameCodec.decode(encoded, PulseTimingTolerance.EXACT_DIGITAL)
                    assertEquals(Protocol670AcEncoder.SYNC_HEADER, decoded.field(FrameField670.SYNC_BYTE))
                    assertEquals(decoded.computedChecksum, decoded.field(FrameField670.CHECKSUM_BYTE))
                    decodedByKey[stateKey] = decoded.bytes
                    verifiedRows++
                }
            }
        }

        assertEquals(8_400, verifiedRows)
        assertEquals(7_200, verifiedDeclaredRows)
        assertEquals(1_200, verifiedUndeclaredSwingSlots)

        // Verify counter toggle bit (0 vs 1) and isSwingOn (false vs true) invariance across all 4,200 pairs.
        var counterPairsChecked = 0
        var swingPairsChecked = 0
        for (temp in AC_TEMP_RANGE) {
            for (mode in AcMode.entries) {
                for (fan in AcFanSpeed.entries) {
                    for (action in legacyActions) {
                        for (swing in listOf(false, true)) {
                            val base = AcSettings(
                                powerOn = action != AcAction.POWER_OFF,
                                temperature = temp,
                                mode = mode,
                                fanSpeed = fan,
                                isSwingOn = swing
                            )
                            val c0 = checkNotNull(decodedByKey[base.stateKey(action, 0)])
                            val c1 = checkNotNull(decodedByKey[base.stateKey(action, 1)])
                            assertArrayEquals("Counter invariance ($temp,$mode,$fan,$swing,$action)", c0, c1)
                            counterPairsChecked++
                        }
                        for (counter in 0..1) {
                            val s0 = checkNotNull(
                                decodedByKey[AcSettings(temperature = temp, mode = mode, fanSpeed = fan, isSwingOn = false, counter = counter).stateKey(action)]
                            )
                            val s1 = checkNotNull(
                                decodedByKey[AcSettings(temperature = temp, mode = mode, fanSpeed = fan, isSwingOn = true, counter = counter).stateKey(action)]
                            )
                            assertArrayEquals("Swing invariance ($temp,$mode,$fan,$counter,$action)", s0, s1)
                            swingPairsChecked++
                        }
                    }
                }
            }
        }
        assertEquals(4_200, counterPairsChecked)
        assertEquals(4_200, swingPairsChecked)

        // End-to-end AcSignalStore parity (including dual-frame POWER_ON order for thermal vs non-thermal modes).
        val pilot = newPilotStore()
        val rollback = newRollbackStore()
        val sampledTemperatures = listOf(AC_TEMP_RANGE.first, 24, 26, AC_TEMP_RANGE.last)
        for (temp in sampledTemperatures) {
            for (mode in AcMode.entries) {
                for (fan in AcFanSpeed.entries) {
                    for (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
                        for (counter in 0..1) {
                            val settings = AcSettings(
                                powerOn = action != AcAction.POWER_OFF,
                                temperature = temp,
                                mode = mode,
                                fanSpeed = fan,
                                isSwingOn = counter == 1,
                                counter = counter
                            )
                            val expectedFrames = rollback.encode(protocol, settings, action)
                            val pilotFrames = pilot.encode(protocol, settings, action)
                            val expectedCount = if (action == AcAction.POWER_ON) 2 else 1
                            assertEquals(expectedCount, pilotFrames.size)
                            assertEquals(expectedFrames.size, pilotFrames.size)
                            for (idx in expectedFrames.indices) {
                                assertEquals(expectedFrames[idx].frequencyHz, pilotFrames[idx].frequencyHz)
                                assertArrayEquals(
                                    "Store parity temp=$temp mode=$mode fan=$fan action=$action counter=$counter frame=$idx",
                                    expectedFrames[idx].patternMicros,
                                    pilotFrames[idx].patternMicros
                                )
                            }
                            if (action == AcAction.POWER_ON) {
                                val restoreDecoded = Protocol670FrameCodec.decode(pilotFrames[1])
                                val expectedRestoreCmd = if (mode == AcMode.COOL || mode == AcMode.HEAT) {
                                    Protocol670AcEncoder.CMD_TEMP_UP_OR_FAN
                                } else {
                                    Protocol670AcEncoder.CMD_MODE
                                }
                                assertEquals(expectedRestoreCmd, restoreDecoded.field(FrameField670.COMMAND_BYTE))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun matchesAllStandardSamplesAndCatalogV1PairingSignalsForR_air_58_1(): Unit = runBlocking {
        val pilot = newPilotStore()
        val rollback = newRollbackStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID

        // 1. All store behavior snapshot samples in Protocol670StandardSamples.
        for (sample in Protocol670StandardSamples.storeBehaviorSnapshots) {
            val directFrames = Protocol670AcEncoder.encodeLegacy(sample.inputSettings, sample.action)
            val pilotFrames = pilot.encode(protocol, sample.inputSettings, sample.action)
            val rollbackFrames = rollback.encode(protocol, sample.inputSettings, sample.action)

            Protocol670FrameCodec.verifySample(sample, directFrames, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, pilotFrames, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, pilotFrames, sample.receiverTolerance)
            assertEquals(rollbackFrames.size, pilotFrames.size)
            for (idx in rollbackFrames.indices) {
                assertEquals(rollbackFrames[idx].frequencyHz, pilotFrames[idx].frequencyHz)
                assertArrayEquals(rollbackFrames[idx].patternMicros, pilotFrames[idx].patternMicros)
            }
        }

        // 2. All independent timer reference samples in Protocol670StandardSamples.
        for (sample in Protocol670StandardSamples.timerIndependentReferences) {
            val encoded = listOf(Protocol670AcEncoder.encodeTimer(sample.inputSettings))
            Protocol670FrameCodec.verifySample(sample, encoded, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, encoded, sample.receiverTolerance)
        }

        // 3. All R_air_58_1 pairing signals in catalog_v1.db (both legacy=0 and legacy=1 key sets).
        val catalogFile = extractAssetToTempFile("catalog_v1.db")
        val catalogSignals = linkedMapOf<String, IrSignal.Raw>()
        SQLiteDatabase.openDatabase(catalogFile.path, null, SQLiteDatabase.OPEN_READONLY).use { catalogDb ->
            fun inflateText(blob: ByteArray): String =
                InflaterInputStream(ByteArrayInputStream(blob)).bufferedReader().use { it.readText() }

            val signalIdsByLegacyFlag = listOf(0, 1).map { legacyFlag ->
                val keySetBlob = catalogDb.rawQuery(
                    "SELECT data FROM key_sets WHERE remote_id=? AND legacy=?",
                    arrayOf(Protocol670AcEncoder.SOURCE_REMOTE_ID, "$legacyFlag")
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getBlob(0)
                }
                Json.parseToJsonElement(inflateText(keySetBlob)).jsonArray
                    .map { it.jsonArray[2].jsonPrimitive.content }
            }
            assertEquals("legacy=0 and legacy=1 pairing sets should match", signalIdsByLegacyFlag[0], signalIdsByLegacyFlag[1])
            assertEquals(8, signalIdsByLegacyFlag[0].size)

            for (signalId in signalIdsByLegacyFlag[0]) {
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

        val verifiedLegacyCatalogChecks = listOf(
            Triple("AC_670_K800_P1_M4_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL), AcAction.POWER_ON),
            Triple("AC_670_K800_P0_M4_T26_W4_S0", AcSettings(powerOn = false, temperature = 26, mode = AcMode.COOL), AcAction.POWER_OFF),
            Triple("AC_670_K811_P1_M4_T27_W4_S0", AcSettings(powerOn = true, temperature = 27, mode = AcMode.COOL), AcAction.TEMP_UP),
            Triple("AC_670_K812_P1_M4_T25_W4_S0", AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL), AcAction.TEMP_DOWN),
            Triple("AC_670_K832_P1_M2_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.DRY), AcAction.MODE),
            Triple("AC_670_K838_P1_M4_T26_W1_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.MEDIUM), AcAction.FAN)
        )
        for ((signalId, settings, action) in verifiedLegacyCatalogChecks) {
            val catalogRaw = checkNotNull(catalogSignals[signalId])
            val pilotFirst = pilot.encode(protocol, settings, action).first()
            assertEquals("$signalId carrier", catalogRaw.frequencyHz, pilotFirst.frequencyHz)
            assertArrayEquals("$signalId pulses", catalogRaw.patternMicros, pilotFirst.patternMicros)
        }

        // Remaining two catalog pairing signals belong to ARM-extended keys (870 WIND_DIRECTION, 882 QUICK_COOL).
        val windDirCatalog = checkNotNull(catalogSignals["AC_670_K870_P1_M4_T26_W4_S1"])
        val swingSlotFrame = Protocol670AcEncoder.encodeLegacyTableFrame(
            AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, isSwingOn = true),
            AcAction.SWING
        )
        assertEquals(windDirCatalog.frequencyHz, swingSlotFrame.frequencyHz)
        assertArrayEquals(windDirCatalog.patternMicros, swingSlotFrame.patternMicros)

        val quickCoolCatalog = checkNotNull(catalogSignals["AC_670_K882_P1_M3_T20_W4_S0"])
        val quickCoolDecoded = Protocol670FrameCodec.decode(quickCoolCatalog, PulseTimingTolerance.EXACT_DIGITAL)
        assertEquals(Protocol670AcEncoder.SYNC_HEADER, quickCoolDecoded.field(FrameField670.SYNC_BYTE))
        assertEquals(quickCoolDecoded.computedChecksum, quickCoolDecoded.field(FrameField670.CHECKSUM_BYTE))
        assertTrue(AcAction.QUICK_COOL in Protocol670AcEncoder.NATIVE_ROUTED_DECLARED_ACTIONS)
        assertFalse(pilot.supportsAction(protocol, AcSettings(), AcAction.QUICK_COOL))
    }

    @Test
    fun exhaustiveTimerParityAcrossAll2882CombinationsAndPreservedNativeBoundary(): Unit = runBlocking {
        val nativePreModes = listOf(
            Protocol670AcEncoder.MODE_AUTO,
            Protocol670AcEncoder.MODE_FAN,
            Protocol670AcEncoder.MODE_DRY,
            Protocol670AcEncoder.MODE_HEAT,
            Protocol670AcEncoder.MODE_COOL
        )
        var verifiedCombinations = 0
        for (powerOn in listOf(false, true)) {
            val timerFlag = if (powerOn) Protocol670AcEncoder.TIMER_FLAG_SHUTDOWN else Protocol670AcEncoder.TIMER_FLAG_STARTUP
            for (minutes in 0..Protocol670AcEncoder.MAX_TIMER_MINUTES) {
                val settings = AcSettings(powerOn = powerOn).apply(AcAction.TIMER, minutes = minutes)
                val encoded = Protocol670AcEncoder.encodeTimer(settings)
                val encodedDirect = Protocol670AcEncoder.encodeTimer(powerOn = powerOn, timerMinutes = minutes)
                assertEquals(encoded.frequencyHz, encodedDirect.frequencyHz)
                assertArrayEquals(encoded.patternMicros, encodedDirect.patternMicros)

                val preModes = if (minutes == 0) listOf(Protocol670AcEncoder.TIMER_CANCEL_MODE_BYTE) else nativePreModes
                for (preMode in preModes) {
                    val referenceWithFreq = SkyworthTimer670.restoreHours(
                        SkyworthTimer670Fixture.frame(minutes = minutes, timerFlag = timerFlag, mode = preMode),
                        minutes
                    )
                    val referenceRaw = IrSignal.Raw(
                        referenceWithFreq[0],
                        referenceWithFreq.copyOfRange(1, referenceWithFreq.size)
                    )
                    assertEquals("Carrier for powerOn=$powerOn minutes=$minutes", referenceRaw.frequencyHz, encoded.frequencyHz)
                    assertArrayEquals(
                        "Pulses for powerOn=$powerOn minutes=$minutes preMode=$preMode",
                        referenceRaw.patternMicros,
                        encoded.patternMicros
                    )
                }

                val decoded = Protocol670FrameCodec.decode(encoded, PulseTimingTolerance.EXACT_DIGITAL)
                assertEquals(Protocol670AcEncoder.SYNC_HEADER, decoded.field(FrameField670.SYNC_BYTE))
                assertEquals(timerFlag, decoded.field(FrameField670.TIMER_MODE_FLAGS))
                assertEquals(1, decoded.field(FrameField670.TIMER_ACTIVE_BIT))
                assertEquals(minutes % 60, decoded.field(FrameField670.TIMER_MINUTE_REMAINDER))
                assertEquals(
                    if (minutes == 0) Protocol670AcEncoder.TIMER_CANCEL_MODE_BYTE else minutes / 60,
                    decoded.field(FrameField670.MODE_OR_TIMER_HOURS_BYTE)
                )
                assertEquals(Protocol670AcEncoder.CMD_TIMER, decoded.field(FrameField670.COMMAND_BYTE))
                assertEquals(decoded.computedChecksum, decoded.field(FrameField670.CHECKSUM_BYTE))
                verifiedCombinations++
            }
        }
        assertEquals(2_882, verifiedCombinations)

        for (invalid in listOf(-1, 1441)) {
            assertThrows(IllegalArgumentException::class.java) {
                Protocol670AcEncoder.encodeTimer(powerOn = true, timerMinutes = invalid)
            }
        }

        // AcSignalStore keeps TIMER on the ARM native boundary while ARM hardware captures are pending.
        val pilot = newPilotStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        val timerSettings = AcSettings(powerOn = true).apply(AcAction.TIMER, minutes = 90)
        assertFalse(AcAction.TIMER in pilot.availableActions(protocol))
        assertFalse(pilot.supportsAction(protocol, timerSettings, AcAction.TIMER))
        assertEquals(AcUnavailableReason.ENCODER_UNAVAILABLE, pilot.unavailableReason(protocol, timerSettings, AcAction.TIMER))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { pilot.encode(protocol, timerSettings, AcAction.TIMER) }
        }
    }

    @Test
    fun singleExecutionPathIsolationRollbackToggleAndDefensiveCloning(): Unit = runBlocking {
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        val settings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)
        val dbTarget = app.getDatabasePath(AcSignalStore.DB_FILE_NAME)
        assertFalse("Database must not exist before pilot calls", dbTarget.exists())

        // 1. Pilot path handles all 6 verified legacy actions without extracting or opening ac_states_v2.db.
        val pilot = newPilotStore()
        for (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
            assertTrue(pilot.supportsAction(protocol, settings, action))
            assertNull(pilot.unavailableReason(protocol, settings.copy(temperature = 25), action))
            val frames = pilot.encode(protocol, settings, action)
            assertEquals(if (action == AcAction.POWER_ON) 2 else 1, frames.size)
        }
        assertFalse("Pilot path must execute strictly via Protocol670AcEncoder without installing SQLite DB", dbTarget.exists())

        // 2. Defensive cloning on cached pilot frames.
        val firstEncode = pilot.encode(protocol, settings, AcAction.TEMP_UP)
        val originalLead = firstEncode[0].patternMicros[0]
        firstEncode[0].patternMicros[0] = 77_777
        val secondEncode = pilot.encode(protocol, settings, AcAction.TEMP_UP)
        assertEquals(originalLead, secondEncode[0].patternMicros[0])
        assertNotEquals(firstEncode[0].patternMicros[0], secondEncode[0].patternMicros[0])

        // 3. Plant a sentinel SQLite DB with matching version metadata to prove runtime path separation and rollback.
        val markerPulses = intArrayOf(11_111, 22_222)
        writeSentinelAcDatabase(dbTarget, protocol, settings.stateKey(AcAction.TEMP_UP), markerPulses)
        val currentVersionCode = PackageInfoCompat.getLongVersionCode(
            app.packageManager.getPackageInfo(app.packageName, 0)
        )
        app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(AcSignalStore.KEY_INSTALLED_AC_DB_VERSION, CatalogUpgrade.VERSION)
            .putLong(AcSignalStore.KEY_INSTALLED_AC_APP_VERSION_CODE, currentVersionCode)
            .commit()

        val freshPilot = newPilotStore()
        val pilotResult = freshPilot.encode(protocol, settings, AcAction.TEMP_UP)
        assertEquals(Protocol670AcEncoder.PULSE_COUNT, pilotResult.single().patternMicros.size)
        assertFalse(pilotResult.single().patternMicros.contentEquals(markerPulses))

        val rollback = newRollbackStore()
        val rollbackSentinel = rollback.encode(protocol, settings, AcAction.TEMP_UP)
        assertArrayEquals(
            "Rollback store must route strictly through SQLite fallback without invoking Protocol670AcEncoder",
            markerPulses,
            rollbackSentinel.single().patternMicros
        )
    }

    @Test
    fun preservesOtherProtocolsGree184AndNativeLibraryIntegrityChecks(): Unit = runBlocking {
        val pilot = newPilotStore()
        val rollback = newRollbackStore()

        // 1. Protocol 184 (Gree R_air_25_1), Protocol 27, and Protocol 628 stay completely unaffected.
        val greeProtocol = 184
        assertEquals(greeProtocol, pilot.protocolFor("R_air_25_1"))
        val sampleState = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)

        for (otherProtocol in listOf(greeProtocol, 27, 628)) {
            assertEquals(rollback.availableActions(otherProtocol), pilot.availableActions(otherProtocol))
            assertEquals(rollback.supportedModes(otherProtocol), pilot.supportedModes(otherProtocol))
            for (action in listOf(AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.MODE, AcAction.FAN)) {
                assertEquals(
                    rollback.supportsAction(otherProtocol, sampleState, action),
                    pilot.supportsAction(otherProtocol, sampleState, action)
                )
                val expected = rollback.encode(otherProtocol, sampleState, action)
                val actual = pilot.encode(otherProtocol, sampleState, action)
                assertEquals(expected.size, actual.size)
                for (idx in expected.indices) {
                    assertEquals(expected[idx].frequencyHz, actual[idx].frequencyHz)
                    assertArrayEquals(expected[idx].patternMicros, actual[idx].patternMicros)
                }
            }
        }

        // Verify GreeAcSignals static presets remain intact and match Protocol 184 states.
        assertEquals(GreeAcSignals.power, pilot.encode(greeProtocol, sampleState, AcAction.POWER_ON).first().patternMicros.toList())
        assertEquals(GreeAcSignals.tempUp, pilot.encode(greeProtocol, sampleState.copy(temperature = 27), AcAction.TEMP_UP).single().patternMicros.toList())
        assertEquals(GreeAcSignals.tempDown, pilot.encode(greeProtocol, sampleState.copy(temperature = 25), AcAction.TEMP_DOWN).single().patternMicros.toList())
        assertEquals(GreeAcSignals.mode, pilot.encode(greeProtocol, sampleState.copy(mode = AcMode.HEAT), AcAction.MODE).single().patternMicros.toList())
        assertEquals(GreeAcSignals.fan, pilot.encode(greeProtocol, sampleState.copy(fanSpeed = AcFanSpeed.LOW), AcAction.FAN).single().patternMicros.toList())
        assertEquals(229, GreeAcSignals.swing.size)

        // 2. Native encoder CMake SHA-256 verification and ac_states.db native_sha256 remain intact.
        val root = locateRepoRoot()
        val cmakeText = File(root, "app/src/main/cpp/CMakeLists.txt").readText()
        val hashes = Regex("""set\(EXPECTED_HASH\s+"([0-9a-f]{64})"\)""")
            .findAll(cmakeText)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(2, hashes.size)
        assertEquals(hashes[0], sha256Hex(File(root, "app/src/main/jniLibs/arm64-v8a/liblocalirdb.so")))
        assertEquals(hashes[1], sha256Hex(File(root, "app/src/main/jniLibs/armeabi-v7a/liblocalirdb.so")))

        val statesDbFile = extractAssetToTempFile("ac_states.db")
        SQLiteDatabase.openDatabase(statesDbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val recordedSha256 = db.rawQuery("SELECT value FROM metadata WHERE key='native_sha256'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            }
            assertEquals(hashes[0], recordedSha256)
        }
    }
}
