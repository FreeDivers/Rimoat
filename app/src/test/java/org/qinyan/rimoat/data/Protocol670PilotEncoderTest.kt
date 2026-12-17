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
 * Offline parity and routing verification for AC Protocol 670 (`R_air_58_1`) and its integration
 * with the unified 101-protocol pure-Kotlin AC engine in `AcSignalStore`.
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

    private fun extractAssetToTempFile(assetName: String): File {
        val temp = Files.createTempFile("rimoat-p670-", "-$assetName").toFile()
        tempFilesToDelete += temp
        app.assets.open(assetName).use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        return temp
    }

    @Test
    fun capabilityDeclarationsAndActionPartitionMatchPureKotlinStore(): Unit = runBlocking {
        val legacy = Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS
        val extended = Protocol670AcEncoder.EXTENDED_DECLARED_ACTIONS
        val unsupported = Protocol670AcEncoder.UNSUPPORTED_PROTOCOL_ACTIONS

        assertTrue(legacy.intersect(extended).isEmpty())
        assertTrue(legacy.intersect(unsupported).isEmpty())
        assertTrue(extended.intersect(unsupported).isEmpty())
        assertEquals(AcAction.entries.toSet(), legacy + extended + unsupported)

        val featuresRoot = app.assets.open("ac_features.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
        val declaredKeys = featuresRoot.getValue("${Protocol670AcEncoder.PROTOCOL_ID}").jsonObject
            .getValue("keys").jsonArray
            .map { it.jsonPrimitive.int }
            .toSet()
        assertEquals((legacy + extended).map { it.keyType }.toSet(), declaredKeys)
        assertTrue(unsupported.none { it.keyType in declaredKeys })

        val store = newStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        assertEquals(protocol, store.protocolFor(Protocol670AcEncoder.SOURCE_REMOTE_ID))
        assertEquals(legacy + extended, store.availableActions(protocol))

        // Out-of-range temperature below 16 C is rejected consistently.
        val belowFloor = AcSettings(temperature = 15)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.supportsAction(protocol, belowFloor, AcAction.TEMP_UP) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.encode(protocol, belowFloor, AcAction.TEMP_UP) }
        }
        // Out-of-panel temperature 31 C returns supportsAction = false without crashing.
        assertFalse(store.supportsAction(protocol, AcSettings(temperature = 31), AcAction.TEMP_UP))
    }

    private fun referenceLegacyTableFrame670(settings: AcSettings, action: AcAction): IrSignal.Raw {
        val bytes = IntArray(Protocol670AcEncoder.BYTE_COUNT)
        bytes[0] = Protocol670AcEncoder.SYNC_HEADER
        when (action) {
            AcAction.POWER_ON, AcAction.POWER_OFF -> {
                bytes[1] = 0x49
                bytes[2] = 0xE0
                bytes[4] = if (action == AcAction.POWER_ON) 0x50 else Protocol670AcEncoder.POWER_STATE_SHUTDOWN
                bytes[5] = 0x5A
                bytes[7] = Protocol670AcEncoder.MODE_AUTO
                bytes[12] = 0x05
            }
            AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.MODE, AcAction.FAN, AcAction.SWING -> {
                bytes[1] = 0x40 or (settings.temperature - AC_TEMP_RANGE.first)
                bytes[4] = 0x40
                bytes[5] = when (settings.fanSpeed) {
                    AcFanSpeed.AUTO -> 0x5A
                    AcFanSpeed.LOW -> 0x51
                    AcFanSpeed.MEDIUM -> 0x54
                    AcFanSpeed.HIGH -> 0x57
                }
                bytes[7] = when (settings.mode) {
                    AcMode.AUTO -> Protocol670AcEncoder.MODE_AUTO
                    AcMode.FAN -> Protocol670AcEncoder.MODE_FAN
                    AcMode.DRY -> Protocol670AcEncoder.MODE_DRY
                    AcMode.HEAT -> Protocol670AcEncoder.MODE_HEAT
                    AcMode.COOL -> Protocol670AcEncoder.MODE_COOL
                }
                bytes[9] = 0x40
                bytes[12] = when (action) {
                    AcAction.TEMP_UP, AcAction.FAN -> 0x00
                    AcAction.TEMP_DOWN -> 0x01
                    AcAction.MODE -> 0x06
                    AcAction.SWING -> 0x02
                    else -> error("Unexpected action $action")
                }
            }
            else -> error("Unsupported legacy table action $action")
        }
        bytes[13] = Protocol670AcEncoder.checksum(bytes)
        return Protocol670AcEncoder.encodePayloadBytes(bytes)
    }

    private fun referenceLegacyFrames670(settings: AcSettings, action: AcAction): List<IrSignal.Raw> {
        val primary = referenceLegacyTableFrame670(settings, action)
        if (action != AcAction.POWER_ON) return listOf(primary)
        val restoreAction = AcProtocolEngine.restoreActionForPowerOn(settings.mode)
        return listOf(primary, referenceLegacyTableFrame670(settings, restoreAction))
    }

    @Test
    fun exhaustiveParityBetweenProtocol670CodecAndUnifiedEngineAcrossAll8400Slots(): Unit = runBlocking {
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        val store = newStore()
        val legacyActions = AcAction.entries.take(7)
        val decodedByKey = HashMap<Int, IntArray>(8_400)
        var verifiedRows = 0

        for (action in legacyActions) {
            for (mode in AcMode.entries) {
                for (temp in AC_TEMP_RANGE) {
                    for (fan in AcFanSpeed.entries) {
                        for (swing in listOf(false, true)) {
                            for (counter in 0..1) {
                                val settings = AcSettings(
                                    powerOn = action != AcAction.POWER_OFF,
                                    temperature = temp,
                                    mode = mode,
                                    fanSpeed = fan,
                                    isSwingOn = swing,
                                    counter = counter
                                )
                                val expected = referenceLegacyTableFrame670(settings, action)
                                val actual = checkNotNull(AcProtocolEngine.encodeSingleTableFrame(protocol, settings, action))
                                assertEquals(expected.frequencyHz, actual.frequencyHz)
                                assertArrayEquals(expected.patternMicros, actual.patternMicros)

                                val decoded = Protocol670FrameCodec.decode(actual, PulseTimingTolerance.EXACT_DIGITAL)
                                assertEquals(Protocol670AcEncoder.SYNC_HEADER, decoded.field(FrameField670.SYNC_BYTE))
                                assertEquals(decoded.computedChecksum, decoded.field(FrameField670.CHECKSUM_BYTE))
                                decodedByKey[settings.stateKey(action, counter)] = decoded.bytes
                                verifiedRows++
                            }
                        }
                    }
                }
            }
        }
        assertEquals(8_400, verifiedRows)

        // End-to-end dual-frame POWER_ON and single-frame active action parity through AcSignalStore.
        for (temp in listOf(AC_TEMP_RANGE.first, 24, 26, AC_TEMP_RANGE.last)) {
            for (mode in AcMode.entries) {
                for (fan in AcFanSpeed.entries) {
                    for (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
                        val settings = AcSettings(
                            powerOn = action != AcAction.POWER_OFF,
                            temperature = temp,
                            mode = mode,
                            fanSpeed = fan
                        )
                        val direct = referenceLegacyFrames670(settings, action)
                        val viaStore = store.encode(protocol, settings, action)
                        assertEquals(direct.size, viaStore.size)
                        for (idx in direct.indices) {
                            assertEquals(direct[idx].frequencyHz, viaStore[idx].frequencyHz)
                            assertArrayEquals(direct[idx].patternMicros, viaStore[idx].patternMicros)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun matchesAllStandardSamplesAndAll8CatalogV1PairingSignalsForR_air_58_1(): Unit = runBlocking {
        val store = newStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID

        for (sample in Protocol670StandardSamples.storeBehaviorSnapshots) {
            val frames = store.encode(protocol, sample.inputSettings, sample.action)
            Protocol670FrameCodec.verifySample(sample, frames, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, frames, sample.receiverTolerance)
        }
        for (sample in Protocol670StandardSamples.timerIndependentReferences) {
            val frames = store.encode(protocol, sample.inputSettings, AcAction.TIMER)
            Protocol670FrameCodec.verifySample(sample, frames, sample.digitalTolerance)
            Protocol670FrameCodec.verifySample(sample, frames, sample.receiverTolerance)
        }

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
            assertEquals(signalIdsByLegacyFlag[0], signalIdsByLegacyFlag[1])
            assertEquals(8, signalIdsByLegacyFlag[0].size)

            for (signalId in signalIdsByLegacyFlag[0]) {
                catalogDb.rawQuery(
                    "SELECT frequency, pulses FROM signals WHERE signal_id=?",
                    arrayOf(signalId)
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    val freq = cursor.getInt(0)
                    val pulses = inflateText(cursor.getBlob(1))
                        .split(',')
                        .mapNotNull { token -> token.trim().toIntOrNull()?.let(::abs) }
                        .toIntArray()
                    catalogSignals[signalId] = IrSignal.Raw(freq, pulses)
                }
            }
        }

        val basicCatalogChecks = listOf(
            Triple("AC_670_K800_P1_M4_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL), AcAction.POWER_ON),
            Triple("AC_670_K800_P0_M4_T26_W4_S0", AcSettings(powerOn = false, temperature = 26, mode = AcMode.COOL), AcAction.POWER_OFF),
            Triple("AC_670_K811_P1_M4_T27_W4_S0", AcSettings(powerOn = true, temperature = 27, mode = AcMode.COOL), AcAction.TEMP_UP),
            Triple("AC_670_K812_P1_M4_T25_W4_S0", AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL), AcAction.TEMP_DOWN),
            Triple("AC_670_K832_P1_M2_T26_W4_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.DRY), AcAction.MODE),
            Triple("AC_670_K838_P1_M4_T26_W1_S0", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.MEDIUM), AcAction.FAN),
            Triple("AC_670_K870_P1_M4_T26_W4_S1", AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, isSwingOn = true), AcAction.WIND_DIRECTION)
        )
        for ((signalId, settings, action) in basicCatalogChecks) {
            val catalogRaw = checkNotNull(catalogSignals[signalId])
            val storeFirst = store.encode(protocol, settings, action).first()
            assertEquals("$signalId carrier", catalogRaw.frequencyHz, storeFirst.frequencyHz)
            assertArrayEquals("$signalId pulses", catalogRaw.patternMicros, storeFirst.patternMicros)
        }
        val quickCoolCatalog = checkNotNull(catalogSignals["AC_670_K882_P1_M3_T20_W4_S0"])
        val decodedQuickCatalog = Protocol670FrameCodec.decode(quickCoolCatalog, PulseTimingTolerance.EXACT_DIGITAL)
        assertEquals(Protocol670AcEncoder.SYNC_HEADER, decodedQuickCatalog.field(FrameField670.SYNC_BYTE))
        assertEquals(decodedQuickCatalog.computedChecksum, decodedQuickCatalog.field(FrameField670.CHECKSUM_BYTE))

        val quickCoolSynthesized = store.encode(
            protocol,
            AcSettings().apply(AcAction.QUICK_COOL).copy(lightOn = false, sleepOn = true),
            AcAction.QUICK_COOL
        ).single()
        val decodedQuickSynthesized = Protocol670FrameCodec.decode(quickCoolSynthesized, PulseTimingTolerance.EXACT_DIGITAL)
        assertEquals(Protocol670AcEncoder.SYNC_HEADER, decodedQuickSynthesized.field(FrameField670.SYNC_BYTE))
        assertEquals(Protocol670AcEncoder.MODE_COOL, decodedQuickSynthesized.field(FrameField670.MODE_OR_TIMER_HOURS_BYTE))
        assertEquals(0x4A, decodedQuickSynthesized.field(FrameField670.TEMPERATURE_BYTE))
        assertEquals(0x04, decodedQuickSynthesized.bytes[4] and 0x04)
        assertEquals(0x06, decodedQuickSynthesized.bytes[6] and 0x06)
        assertEquals(decodedQuickSynthesized.computedChecksum, decodedQuickSynthesized.field(FrameField670.CHECKSUM_BYTE))
    }

    @Test
    fun exhaustiveTimerParityAcrossAll2882CombinationsThroughStore(): Unit = runBlocking {
        val store = newStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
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
                val encoded = store.encode(protocol, settings, AcAction.TIMER).single()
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
                    assertEquals(referenceRaw.frequencyHz, encoded.frequencyHz)
                    assertArrayEquals(referenceRaw.patternMicros, encoded.patternMicros)
                }
                verifiedCombinations++
            }
        }
        assertEquals(2_882, verifiedCombinations)

        for (invalid in listOf(-1, 1441)) {
            assertThrows(IllegalArgumentException::class.java) {
                Protocol670AcEncoder.encodeTimer(powerOn = true, timerMinutes = invalid)
            }
        }
    }

    @Test
    fun zeroSqliteCreationDefensiveCloningAndGree184PresetParity(): Unit = runBlocking {
        val store = newStore()
        val protocol = Protocol670AcEncoder.PROTOCOL_ID
        val settings = AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)
        val dbTarget = app.getDatabasePath(AcSignalStore.DB_FILE_NAME)
        assertFalse(dbTarget.exists())

        for (action in Protocol670AcEncoder.VERIFIED_LEGACY_ACTIONS) {
            assertTrue(store.supportsAction(protocol, settings, action))
            assertNull(store.unavailableReason(protocol, settings.copy(temperature = 25), action))
            val frames = store.encode(protocol, settings, action)
            assertEquals(if (action == AcAction.POWER_ON) 2 else 1, frames.size)
        }
        assertFalse("Pure-Kotlin store must never create ac_states_v2.db", dbTarget.exists())

        val firstEncode = store.encode(protocol, settings, AcAction.TEMP_UP)
        val originalLead = firstEncode[0].patternMicros[0]
        firstEncode[0].patternMicros[0] = 77_777
        val secondEncode = store.encode(protocol, settings, AcAction.TEMP_UP)
        assertEquals(originalLead, secondEncode[0].patternMicros[0])
        assertNotEquals(firstEncode[0].patternMicros[0], secondEncode[0].patternMicros[0])

        val greeProtocol = 184
        assertEquals(greeProtocol, store.protocolFor("R_air_25_1"))
        assertEquals(GreeAcSignals.power, store.encode(greeProtocol, settings, AcAction.POWER_ON).first().patternMicros.toList())
        assertEquals(GreeAcSignals.tempUp, store.encode(greeProtocol, settings.copy(temperature = 27), AcAction.TEMP_UP).single().patternMicros.toList())
        assertEquals(GreeAcSignals.tempDown, store.encode(greeProtocol, settings.copy(temperature = 25), AcAction.TEMP_DOWN).single().patternMicros.toList())
        assertEquals(GreeAcSignals.mode, store.encode(greeProtocol, settings.copy(mode = AcMode.HEAT), AcAction.MODE).single().patternMicros.toList())
        assertEquals(GreeAcSignals.fan, store.encode(greeProtocol, settings.copy(fanSpeed = AcFanSpeed.LOW), AcAction.FAN).single().patternMicros.toList())
        assertEquals(229, GreeAcSignals.swing.size)
    }
}
