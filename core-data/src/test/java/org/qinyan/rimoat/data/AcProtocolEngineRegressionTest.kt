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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/**
 * Self-contained regression suite for the pure-Kotlin 103-protocol air-conditioner engine.
 *
 * Covers golden SHA-256 waveform digests across all 103 protocols, 917 remote bindings,
 * `catalog_v1.db` pairing signal consistency, `POWER_ON` single- vs dual-frame policies,
 * all 44 timer protocols (including scheduled startup and mixed active timers), all extended
 * actions declared in `ac_features.json`, temperature invariance, raw capture matching, and
 * cleanup of obsolete `ac_states_v2.db` files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AcProtocolEngineRegressionTest {

    @get:Rule
    val strings = AppStringsResourceRule()

    private data class GoldenProtocol(
        val protocolId: Int,
        val carrierHz: Int,
        val validStateCount: Int,
        val digestHex24: String
    )

    private fun locateRepoRoot(): File =
        listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun goldenDigestsAndValidStateCountsMatchAcrossAll103Protocols() {
        assertEquals(103, GOLDEN_PROTOCOLS.size)
        assertArrayEquals(GOLDEN_PROTOCOLS.map { it.protocolId }.toIntArray(), AcProtocolEngine.allProtocolIds)

        val basicActions = AcAction.entries.take(7)
        val modesByNative = AcMode.entries.associateBy { it.nativeValue }
        val sampleTuples = arrayOf(
            intArrayOf(0, 0, 0),
            intArrayOf(9, 2, 1),
            intArrayOf(14, 3, 0)
        )
        var totalValidStates = 0
        var totalUnavailableStates = 0

        for (golden in GOLDEN_PROTOCOLS) {
            val md = MessageDigest.getInstance("SHA-256")
            var protoValid = 0
            for (a in 0 until 7) {
                val action = basicActions[a]
                for (m in 0 until 5) {
                    val mode = modesByNative.getValue(m)
                    val probe = AcProtocolEngine.encodeSingleTableFrame(
                        golden.protocolId,
                        AcSettings(powerOn = action != AcAction.POWER_OFF, temperature = 16, mode = mode),
                        action
                    )
                    if (probe != null) {
                        assertEquals("Carrier Hz for P${golden.protocolId}", golden.carrierHz, probe.frequencyHz)
                        protoValid += 15 * 4 * 2 * 2
                    } else {
                        totalUnavailableStates += 15 * 4 * 2 * 2
                    }

                    for (tuple in sampleTuples) {
                        val t = tuple[0]
                        val f = tuple[1]
                        val s = tuple[2]
                        val frame = AcProtocolEngine.encodeSingleTableFrame(
                            golden.protocolId,
                            AcSettings(
                                powerOn = action != AcAction.POWER_OFF,
                                temperature = 16 + t,
                                mode = mode,
                                fanSpeed = AcFanSpeed.entries[f],
                                isSwingOn = s == 1
                            ),
                            action
                        )
                        if (frame == null) {
                            md.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-1).array())
                        } else {
                            val pulses = frame.patternMicros
                            val buf = ByteBuffer.allocate(8 + pulses.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                            buf.putInt(frame.frequencyHz)
                            buf.putInt(pulses.size)
                            for (p in pulses) buf.putInt(p)
                            md.update(buf.array())
                        }
                    }
                }
            }
            assertEquals("Valid state count for P${golden.protocolId}", golden.validStateCount, protoValid)
            totalValidStates += protoValid
            val actualHex24 = md.digest().joinToString("") { "%02x".format(it) }.take(24)
            assertEquals("Golden waveform digest mismatch on P${golden.protocolId}", golden.digestHex24, actualHex24)
        }

        assertEquals(861_360, totalValidStates)
        assertEquals(3_840, totalUnavailableStates)
    }

    @Test
    fun indexMappingsCatalogPairingSignalsAndPowerOnFramePoliciesAreConsistent(): Unit = runBlocking {
        val root = locateRepoRoot()
        val assetsDir = File(root, "app/src/main/assets")
        val indexRoot = Json.parseToJsonElement(File(assetsDir, "ac_index.json").readText()).jsonObject
        val remotesJson = indexRoot.getValue("remotes").jsonObject
        val modesJson = indexRoot.getValue("modes").jsonObject
        val featuresJson = Json.parseToJsonElement(File(assetsDir, "ac_features.json").readText()).jsonObject

        assertEquals(917, remotesJson.size)
        assertEquals(103, modesJson.size)
        assertEquals(103, featuresJson.size)

        val app = RuntimeEnvironment.getApplication()
        val store = AcSignalStore(app)

        for ((remoteId, protoElem) in remotesJson) {
            val expectedPid = protoElem.jsonPrimitive.int
            assertEquals(expectedPid, store.protocolFor(remoteId))
            assertTrue(remoteId in store.remoteIdsForProtocol(expectedPid))
        }

        val fullStateSingleFramePowerOn = setOf(35, 47, 155, 637, 642, 652, 653, 672, 756, 757)
        for (pid in AcProtocolEngine.allProtocolIds) {
            val expectedModeIds = modesJson.getValue("$pid").jsonArray.map { it.jsonPrimitive.int }.toSet()
            val expectedModes = AcMode.entries.filter { it.nativeValue in expectedModeIds }
            assertEquals("Supported modes for P$pid", expectedModes, store.supportedModes(pid))

            val declaredKeys = featuresJson.getValue("$pid").jsonObject.getValue("keys").jsonArray
                .map { it.jsonPrimitive.int }.toSet()
            val expectedActions = AcAction.entries.filterTo(LinkedHashSet()) { action ->
                action.keyType in declaredKeys &&
                    (action != AcAction.TIMER || AcTimerOptions.forProtocol(pid).isNotEmpty())
            }
            assertEquals("Available actions for P$pid", expectedActions, store.availableActions(pid))

            val sampleMode = expectedModes.first()
            val powerFrames = store.encode(
                pid,
                AcSettings(powerOn = true, temperature = 26, mode = sampleMode, fanSpeed = AcFanSpeed.AUTO),
                AcAction.POWER_ON
            )
            assertEquals(
                "POWER_ON frame count for P$pid",
                if (pid in fullStateSingleFramePowerOn) 1 else 2,
                powerFrames.size
            )
        }

        // Verify restricted protocol modes (P635 has no HEAT; P671 FAN has no TEMP_UP/TEMP_DOWN).
        assertFalse(AcMode.HEAT in store.supportedModes(635))
        assertFalse(store.supportsAction(635, AcSettings(mode = AcMode.HEAT), AcAction.TEMP_UP))
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(635, AcSettings(), AcAction.QUICK_HEAT))

        assertFalse(store.supportsAction(671, AcSettings(mode = AcMode.FAN), AcAction.TEMP_UP))
        assertFalse(store.supportsAction(671, AcSettings(mode = AcMode.FAN), AcAction.TEMP_DOWN))
        assertTrue(store.supportsAction(671, AcSettings(mode = AcMode.FAN), AcAction.FAN))
        assertTrue(store.supportsAction(671, AcSettings(mode = AcMode.FAN, timerMinutes = 30), AcAction.TIMER))

        // Cross-check all 707 basic/K870 pairing signals plus K882 quick-cool references in catalog_v1.db.
        val catalogFile = File(assetsDir, "catalog_v1.db")
        var verifiedCatalogPulses = 0
        SQLiteDatabase.openDatabase(catalogFile.path, null, SQLiteDatabase.OPEN_READONLY).use { catDb ->
            catDb.rawQuery("SELECT signal_id, pulses FROM signals WHERE signal_id LIKE 'AC_%'", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val sid = cursor.getString(0)
                    val text = InflaterInputStream(ByteArrayInputStream(cursor.getBlob(1))).bufferedReader().use { it.readText() }
                    val catPulses = text.split(',').mapNotNull { it.trim().toIntOrNull()?.let(::abs) }.toIntArray()
                    val parts = sid.split('_')
                    val pid = parts[1].toInt()
                    val suffix = parts.drop(2).joinToString("_")
                    val encoded = when (suffix) {
                        "K800_P1_M4_T26_W4_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL), AcAction.POWER_ON)
                        "K800_P0_M4_T26_W4_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = false, temperature = 26, mode = AcMode.COOL), AcAction.POWER_OFF)
                        "K811_P1_M4_T27_W4_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 27, mode = AcMode.COOL), AcAction.TEMP_UP)
                        "K812_P1_M4_T25_W4_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL), AcAction.TEMP_DOWN)
                        "K832_P1_M2_T26_W4_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 26, mode = AcMode.DRY), AcAction.MODE)
                        "K838_P1_M4_T26_W1_S0" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, fanSpeed = AcFanSpeed.MEDIUM), AcAction.FAN)
                        "K870_P1_M4_T26_W4_S1" -> AcProtocolEngine.encodeSingleTableFrame(pid, AcSettings(powerOn = true, temperature = 26, mode = AcMode.COOL, isSwingOn = true), AcAction.SWING)
                        "K882_P1_M3_T20_W4_S0" -> if (pid == 673) {
                            store.encode(pid, AcSettings().apply(AcAction.QUICK_COOL), AcAction.QUICK_COOL).single()
                        } else null
                        else -> null
                    }
                    if (encoded != null) {
                        assertArrayEquals("Catalog pairing pulse mismatch on $sid", catPulses, encoded.patternMicros)
                        verifiedCatalogPulses++
                    }
                }
            }
        }
        assertEquals(708, verifiedCatalogPulses)
    }

    @Test
    fun allTimerProtocolsAndAllDeclaredExtendedActionsSynthesizeDistinctValidWaveforms(): Unit = runBlocking {
        val store = AcSignalStore(RuntimeEnvironment.getApplication())
        var timerProtocolCount = 0
        var extendedActionPairs = 0

        for (pid in AcProtocolEngine.allProtocolIds) {
            val modes = store.supportedModes(pid)
            val baseMode = if (AcMode.COOL in modes) AcMode.COOL else modes.first()
            val base = AcSettings(powerOn = true, temperature = 24, mode = baseMode, fanSpeed = AcFanSpeed.AUTO)
            val baseTempFrame = store.encode(pid, base, if (store.supportsAction(pid, base, AcAction.TEMP_UP)) AcAction.TEMP_UP else AcAction.MODE).single()

            for (action in store.availableActions(pid)) {
                if (action == AcAction.TIMER) {
                    for (powerOn in listOf(true, false)) {
                        val options = AcTimerOptions.forProtocol(pid, powerOn)
                        if (options.isEmpty()) {
                            assertFalse(store.supportsAction(pid, base.copy(powerOn = powerOn, timerMinutes = 60), AcAction.TIMER))
                            assertEquals(
                                AcUnavailableReason.STATE_RESTRICTED,
                                store.unavailableReason(pid, base.copy(powerOn = powerOn), AcAction.TIMER)
                            )
                            continue
                        }
                        val d0 = options.first()
                        val d1 = options[1]
                        val dMax = options.last()
                        val f0 = store.encode(pid, base.copy(powerOn = powerOn).apply(AcAction.TIMER, d0), AcAction.TIMER).single()
                        val f1 = store.encode(pid, base.copy(powerOn = powerOn).apply(AcAction.TIMER, d1), AcAction.TIMER).single()
                        val fMax = store.encode(pid, base.copy(powerOn = powerOn).apply(AcAction.TIMER, dMax), AcAction.TIMER).single()
                        assertFalse("Cancel vs $d1 min must differ on P$pid powerOn=$powerOn", f0.patternMicros.contentEquals(f1.patternMicros))
                        if (d1 != dMax) {
                            assertFalse("$d1 vs $dMax min must differ on P$pid powerOn=$powerOn", f1.patternMicros.contentEquals(fMax.patternMicros))
                        }
                        if (powerOn && AcTimerOptions.supportsMixedTimerInNonTimerAction(pid, powerOn = true)) {
                            val mixedAct = if (store.supportsAction(pid, base.copy(timerMinutes = d1), AcAction.FAN)) AcAction.FAN else AcAction.MODE
                            val withoutTimer = store.encode(pid, base.copy(timerMinutes = 0), mixedAct).single()
                            val withTimer = store.encode(pid, base.copy(timerMinutes = d1), mixedAct).single()
                            assertFalse("Mixed timerMinutes=$d1 must embed in $mixedAct on P$pid", withoutTimer.patternMicros.contentEquals(withTimer.patternMicros))
                        }
                    }
                    timerProtocolCount++
                } else if (action.ordinal > AcAction.SWING.ordinal) {
                    val next = base.apply(action)
                    if (next.mode !in modes) {
                        assertEquals(AcUnavailableReason.STATE_RESTRICTED, store.unavailableReason(pid, base, action))
                    } else {
                        assertNull(store.unavailableReason(pid, base, action))
                        assertTrue(store.supportsAction(pid, next, action))
                        val encoded = store.encode(pid, next, action).single()
                        assertTrue(encoded.patternMicros.isNotEmpty() && encoded.patternMicros.all { it > 0 })
                        if (action != AcAction.QUICK_COOL && action != AcAction.QUICK_HEAT && action != AcAction.WIND_DIRECTION) {
                            assertFalse(
                                "Extended action $action must mutate payload on P$pid",
                                baseTempFrame.patternMicros.contentEquals(encoded.patternMicros)
                            )
                        }
                        extendedActionPairs++
                    }
                }
            }
        }
        assertEquals(44, timerProtocolCount)
        assertTrue(extendedActionPairs >= 370)
    }

    @Test
    fun greeExtendedSynthesisProtocol670FlagPreservationAndTable0Cleanup(): Unit = runBlocking {
        val store = AcSignalStore(RuntimeEnvironment.getApplication())
        val base = AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)

        // 1. Gree AC protocols (184, 185, 501): extended bit synthesis, 4-step vane, timers, and checksum integrity.
        val expectedExtended = setOf(
            AcAction.LIGHT,
            AcAction.SLEEP,
            AcAction.TURBO,
            AcAction.VENTILATION,
            AcAction.DRY,
            AcAction.HORIZONTAL_SWING,
            AcAction.WIND_DIRECTION,
            AcAction.TIMER
        )
        for (pid in listOf(184, 185, 501)) {
            val actions = store.availableActions(pid)
            assertTrue("Missing extended actions on Gree P$pid", actions.containsAll(expectedExtended))

            val baseFrame = store.encode(pid, base, AcAction.TEMP_UP).single().patternMicros
            val singleActionFrames = listOf(
                AcAction.LIGHT,
                AcAction.SLEEP,
                AcAction.TURBO,
                AcAction.VENTILATION,
                AcAction.DRY,
                AcAction.HORIZONTAL_SWING
            ).map { act ->
                act to store.encode(pid, base.apply(act), act).single().patternMicros
            }
            for ((act, pulses) in singleActionFrames) {
                assertFalse("P$pid $act must differ from base frame", baseFrame.contentEquals(pulses))
            }
            // All 6 extended toggle actions must map to distinct bit payloads.
            for (i in singleActionFrames.indices) {
                for (j in i + 1 until singleActionFrames.size) {
                    assertFalse(
                        "P$pid ${singleActionFrames[i].first} and ${singleActionFrames[j].first} must not collide",
                        singleActionFrames[i].second.contentEquals(singleActionFrames[j].second)
                    )
                }
            }

            // Combined multi-flag frame preserves every extended bit simultaneously.
            val combined = base.copy(
                lightOn = false,
                sleepOn = true,
                turboOn = true,
                ventilationOn = true,
                dryOn = true,
                horizontalSwingOn = true,
                timerMinutes = 90
            )
            val combinedPulses = store.encode(pid, combined, AcAction.TIMER).single().patternMicros
            for ((act, pulses) in singleActionFrames) {
                assertFalse("P$pid combined state must differ from $act-only", combinedPulses.contentEquals(pulses))
            }

            // 4 distinct vertical vane positions on WIND_DIRECTION.
            val vaneFrames = AcWindDirection.entries.map { dir ->
                store.encode(pid, base.copy(windDirection = dir), AcAction.WIND_DIRECTION).single().patternMicros
            }
            for (i in vaneFrames.indices) {
                for (j in i + 1 until vaneFrames.size) {
                    assertFalse("P$pid vane ${AcWindDirection.entries[i]} vs ${AcWindDirection.entries[j]} must differ", vaneFrames[i].contentEquals(vaneFrames[j]))
                }
            }

            // Timer durations (including 270 min = 9 half-hours) across shutdown & startup directions.
            val offTimer0 = store.encode(pid, base.copy(powerOn = true).apply(AcAction.TIMER, 0), AcAction.TIMER).single().patternMicros
            val offTimer30 = store.encode(pid, base.copy(powerOn = true).apply(AcAction.TIMER, 30), AcAction.TIMER).single().patternMicros
            val offTimer270 = store.encode(pid, base.copy(powerOn = true).apply(AcAction.TIMER, 270), AcAction.TIMER).single().patternMicros
            val offTimer1440 = store.encode(pid, base.copy(powerOn = true).apply(AcAction.TIMER, 1440), AcAction.TIMER).single().patternMicros
            val onTimer30 = store.encode(pid, base.copy(powerOn = false).apply(AcAction.TIMER, 30), AcAction.TIMER).single().patternMicros
            assertFalse("P$pid off timer 0 vs 30", offTimer0.contentEquals(offTimer30))
            assertFalse("P$pid off timer 0 vs 270", offTimer0.contentEquals(offTimer270))
            assertFalse("P$pid off timer 30 vs 1440", offTimer30.contentEquals(offTimer1440))
            assertFalse("P$pid shutdown vs startup 30m timer", offTimer30.contentEquals(onTimer30))
        }

        // Verify exact bit offsets & checksum integrity on P184 (14B MSB, sum checksum in byte 13).
        val p184Combined = store.encode(
            184,
            base.copy(
                lightOn = false,
                sleepOn = true,
                turboOn = true,
                ventilationOn = true,
                dryOn = true,
                horizontalSwingOn = true,
                timerMinutes = 90
            ),
            AcAction.TIMER
        ).single().patternMicros
        val p184Bytes = IntArray(14)
        for (bit in 0 until 112) {
            if (p184Combined[5 + bit * 2] > 1000) {
                p184Bytes[bit / 8] = p184Bytes[bit / 8] or (1 shl (7 - (bit % 8)))
            }
        }
        assertEquals(0xA6, p184Bytes[0])
        assertEquals(0x07, p184Bytes[2] and 0x1F)
        assertEquals(0x02, p184Bytes[3] and 0x02)
        assertEquals(0x40, p184Bytes[4] and 0x40)
        assertEquals(0x48, p184Bytes[6] and 0x58)
        assertEquals(0xB0, p184Bytes[8] and 0xB0)
        assertEquals(3, p184Bytes[10])
        assertEquals(p184Bytes.take(13).sum() and 0xFF, p184Bytes[13])

        // Verify byte-complement pairs on P501 (14B MSB, pairs (3,4), (5,6), (10,11), (12,13)).
        val p501Combined = store.encode(
            501,
            base.copy(lightOn = false, sleepOn = true, horizontalSwingOn = true, timerMinutes = 270),
            AcAction.TIMER
        ).single().patternMicros
        val p501Bits = IntArray(112)
        var cursor501 = 0
        var oddIdx = 1
        while (oddIdx < p501Combined.size && cursor501 < 112) {
            if (oddIdx !in setOf(1, 115, 117)) {
                p501Bits[cursor501++] = if (p501Combined[oddIdx] > 900) 1 else 0
            }
            oddIdx += 2
        }
        val p501Bytes = IntArray(14)
        for (bit in 0 until 112) {
            if (p501Bits[bit] != 0) p501Bytes[bit / 8] = p501Bytes[bit / 8] or (1 shl (7 - (bit % 8)))
        }
        for (pairStart in listOf(3, 5, 10, 12)) {
            assertEquals("P501 complement pair ($pairStart,${pairStart + 1})", 0xFF, p501Bytes[pairStart] xor p501Bytes[pairStart + 1])
        }

        // 2. Protocol 670 QUICK_COOL must preserve user light/sleep bits instead of clobbering the frame.
        val p670QuickBase = store.encode(
            670,
            AcSettings().apply(AcAction.QUICK_COOL),
            AcAction.QUICK_COOL
        ).single().patternMicros
        val p670QuickWithLightOffAndSleep = store.encode(
            670,
            AcSettings().apply(AcAction.QUICK_COOL).copy(lightOn = false, sleepOn = true),
            AcAction.QUICK_COOL
        ).single().patternMicros
        assertFalse(
            "Protocol 670 QUICK_COOL must preserve lightOn=false and sleepOn=true",
            p670QuickBase.contentEquals(p670QuickWithLightOffAndSleep)
        )
        val p670Bytes = IntArray(14)
        for (bit in 0 until 112) {
            if (p670QuickWithLightOffAndSleep[5 + bit * 2] > 1000) {
                p670Bytes[bit / 8] = p670Bytes[bit / 8] or (1 shl (7 - (bit % 8)))
            }
        }
        assertEquals(0xB9, p670Bytes[0])
        assertEquals(0x04, p670Bytes[4] and 0x04)
        assertEquals(0x06, p670Bytes[6] and 0x06)
        assertEquals(p670Bytes.take(13).sum() and 0xFF, p670Bytes[13])

        // 3. Table-0 non-Gree protocols no longer fake 4 vane positions via a 1-bit swing mask.
        val p27Up = store.encode(27, base.copy(windDirection = AcWindDirection.UP), AcAction.WIND_DIRECTION).single().patternMicros
        val p27Middle = store.encode(27, base.copy(windDirection = AcWindDirection.MIDDLE), AcAction.WIND_DIRECTION).single().patternMicros
        val p27Down = store.encode(27, base.copy(windDirection = AcWindDirection.DOWN), AcAction.WIND_DIRECTION).single().patternMicros
        assertArrayEquals("Table-0 P27 must not fabricate UP/MIDDLE swing divergence", p27Up, p27Middle)
        assertArrayEquals("Table-0 P27 must not fabricate MIDDLE/DOWN swing divergence", p27Middle, p27Down)
    }

    @Test
    fun batch1CoolixDaikin152AndPanasonic216MatchIrRemoteEsp8266BitForBit(): Unit = runBlocking {
        val store = AcSignalStore(RuntimeEnvironment.getApplication())
        val base = AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO)

        fun decodeCoolixMsb(pulses: IntArray): IntArray {
            val bits = IntArray(96)
            var idx = 0
            for (p in 3 until 99 step 2) bits[idx++] = if (pulses[p] > 1000) 1 else 0
            for (p in 103 until 199 step 2) bits[idx++] = if (pulses[p] > 1000) 1 else 0
            return IntArray(12) { byteIdx ->
                var v = 0
                for (b in 0 until 8) {
                    if (bits[byteIdx * 8 + b] != 0) v = v or (1 shl (7 - b))
                }
                v
            }
        }

        fun assertCoolixCmd(pid: Int, expectedFreq: Int, expectedCmd24: Int, raw: IrSignal.Raw) {
            assertEquals("Carrier Hz for P$pid", expectedFreq, raw.frequencyHz)
            val m = decodeCoolixMsb(raw.patternMicros)
            val b0 = (expectedCmd24 ushr 16) and 0xFF
            val b1 = (expectedCmd24 ushr 8) and 0xFF
            val b2 = expectedCmd24 and 0xFF
            assertArrayEquals(
                "Coolix P$pid 0x${expectedCmd24.toString(16)}",
                intArrayOf(b0, b0 xor 0xFF, b1, b1 xor 0xFF, b2, b2 xor 0xFF, b0, b0 xor 0xFF, b1, b1 xor 0xFF, b2, b2 xor 0xFF),
                m
            )
        }

        // 1. Coolix P27 (39.5 kHz) and P28 (38 kHz): standalone IRCoolixAC commands with parity & repeat.
        for ((pid, freq) in listOf(27 to 39_500, 28 to 38_000)) {
            val actions = store.availableActions(pid)
            assertTrue(actions.containsAll(setOf(AcAction.WIND_DIRECTION, AcAction.LIGHT, AcAction.TURBO, AcAction.SLEEP, AcAction.CLEAN)))
            assertFalse("P$pid must not expose HORIZONTAL_SWING due to 0xB5F5A2 collision", AcAction.HORIZONTAL_SWING in actions)
            assertFalse("P$pid must not expose TIMER (requires COOLIX48)", AcAction.TIMER in actions)
            assertFalse(AcAction.ECO in actions)
            assertFalse(AcAction.COMFORT in actions)
            assertFalse(AcAction.QUIET in actions)

            assertCoolixCmd(pid, freq, 0xB27BE0, store.encode(pid, base.apply(AcAction.POWER_OFF), AcAction.POWER_OFF).single())
            assertCoolixCmd(pid, freq, 0xB26BE0, store.encode(pid, base.copy(windDirection = AcWindDirection.AUTO), AcAction.WIND_DIRECTION).single())
            assertCoolixCmd(pid, freq, 0xB20FE0, store.encode(pid, base.copy(windDirection = AcWindDirection.UP), AcAction.WIND_DIRECTION).single())
            assertCoolixCmd(pid, freq, 0xB2E003, store.encode(pid, base.apply(AcAction.SLEEP), AcAction.SLEEP).single())
            assertCoolixCmd(pid, freq, 0xB5F5A2, store.encode(pid, base.apply(AcAction.TURBO), AcAction.TURBO).single())
            assertCoolixCmd(pid, freq, 0xB5F5A5, store.encode(pid, base.apply(AcAction.LIGHT), AcAction.LIGHT).single())
            assertCoolixCmd(pid, freq, 0xB5F5AA, store.encode(pid, base.apply(AcAction.CLEAN), AcAction.CLEAN).single())
        }

        // 2. Daikin152 P630: SwingV low nibble preserves Fan high nibble; Powerful/Quiet/Comfort/Econo rules match upstream.
        fun decodeDaikin152Lsb(pulses: IntArray): IntArray {
            val bits = IntArray(152)
            for (i in 0 until 152) {
                bits[i] = if (pulses[15 + i * 2] > 800) 1 else 0
            }
            return IntArray(19) { byteIdx ->
                var v = 0
                for (b in 0 until 8) {
                    if (bits[byteIdx * 8 + b] != 0) v = v or (1 shl b)
                }
                v
            }
        }

        val p630Actions = store.availableActions(630)
        assertTrue(p630Actions.containsAll(setOf(AcAction.WIND_DIRECTION, AcAction.TURBO, AcAction.QUIET, AcAction.ECO, AcAction.COMFORT)))
        assertFalse(AcAction.HORIZONTAL_SWING in p630Actions)
        assertFalse(AcAction.LIGHT in p630Actions)
        assertFalse(AcAction.ION in p630Actions)
        assertFalse(AcAction.TIMER in p630Actions)

        for (fan in AcFanSpeed.entries) {
            val noSwing = decodeDaikin152Lsb(
                store.encode(630, base.copy(fanSpeed = fan, windDirection = AcWindDirection.AUTO), AcAction.FAN).single().patternMicros
            )
            val withSwing = decodeDaikin152Lsb(
                store.encode(630, base.copy(fanSpeed = fan, windDirection = AcWindDirection.UP), AcAction.WIND_DIRECTION).single().patternMicros
            )
            assertEquals("P630 Fan high nibble must be preserved for $fan", noSwing[8] and 0xF0, withSwing[8] and 0xF0)
            assertEquals("P630 SwingV low nibble must be 0x0F for $fan", 0x0F, withSwing[8] and 0x0F)
            assertEquals(withSwing.take(18).sum() and 0xFF, withSwing[18])
        }

        val p630Powerful = decodeDaikin152Lsb(store.encode(630, base.apply(AcAction.TURBO), AcAction.TURBO).single().patternMicros)
        assertEquals(0x01, p630Powerful[13] and 0x21)
        assertEquals(0x00, p630Powerful[16] and 0x06)
        assertEquals(p630Powerful.take(18).sum() and 0xFF, p630Powerful[18])

        val p630Quiet = decodeDaikin152Lsb(
            store.encode(630, base.copy(turboOn = true).apply(AcAction.QUIET), AcAction.QUIET).single().patternMicros
        )
        assertEquals(0x20, p630Quiet[13] and 0x21)
        assertEquals(p630Quiet.take(18).sum() and 0xFF, p630Quiet[18])

        val p630Econo = decodeDaikin152Lsb(
            store.encode(630, base.copy(turboOn = true).apply(AcAction.ECO), AcAction.ECO).single().patternMicros
        )
        assertEquals(0x00, p630Econo[13] and 0x01)
        assertEquals(0x04, p630Econo[16] and 0x06)
        assertEquals(p630Econo.take(18).sum() and 0xFF, p630Econo[18])

        val p630Comfort = decodeDaikin152Lsb(
            store.encode(630, base.copy(turboOn = true, fanSpeed = AcFanSpeed.HIGH, windDirection = AcWindDirection.UP).apply(AcAction.COMFORT), AcAction.COMFORT).single().patternMicros
        )
        assertEquals(0xA0, p630Comfort[8])
        assertEquals(0x00, p630Comfort[13] and 0x01)
        assertEquals(0x02, p630Comfort[16] and 0x06)
        assertEquals(p630Comfort.take(18).sum() and 0xFF, p630Comfort[18])

        // 3. Panasonic P509 (kPanasonicJke): SwingV low nibble preserves Fan; Quiet/Powerful mutually exclusive; 0xF4 checksum.
        fun decodePanasonic216Lsb(pulses: IntArray): IntArray {
            val bits = IntArray(216)
            var cursor = 0
            for (p in 3 until 131 step 2) bits[cursor++] = if (pulses[p] > 800) 1 else 0
            for (p in 135 until 439 step 2) bits[cursor++] = if (pulses[p] > 800) 1 else 0
            return IntArray(27) { byteIdx ->
                var v = 0
                for (b in 0 until 8) {
                    if (bits[byteIdx * 8 + b] != 0) v = v or (1 shl b)
                }
                v
            }
        }

        val p509Actions = store.availableActions(509)
        assertTrue(p509Actions.containsAll(setOf(AcAction.WIND_DIRECTION, AcAction.QUIET, AcAction.TURBO)))
        assertFalse("kPanasonicJke P509 must not expose HORIZONTAL_SWING", AcAction.HORIZONTAL_SWING in p509Actions)
        assertFalse("kPanasonicJke P509 must not expose ION", AcAction.ION in p509Actions)
        assertFalse("P509 must not expose TIMER", AcAction.TIMER in p509Actions)

        val expectedSwingV = mapOf(
            AcWindDirection.AUTO to 0x0F,
            AcWindDirection.UP to 0x01,
            AcWindDirection.MIDDLE to 0x03,
            AcWindDirection.DOWN to 0x05
        )
        val p509FanHigh = decodePanasonic216Lsb(
            store.encode(509, base.copy(fanSpeed = AcFanSpeed.HIGH), AcAction.FAN).single().patternMicros
        )[16] and 0xF0
        for ((dir, nib) in expectedSwingV) {
            val bs = decodePanasonic216Lsb(
                store.encode(509, base.copy(fanSpeed = AcFanSpeed.HIGH, windDirection = dir), AcAction.WIND_DIRECTION).single().patternMicros
            )
            assertEquals("P509 Fan high nibble must be preserved for $dir", p509FanHigh, bs[16] and 0xF0)
            assertEquals("P509 SwingV low nibble for $dir", nib, bs[16] and 0x0F)
            assertEquals((bs.take(26).sum() + 0xF4) and 0xFF, bs[26])
        }

        val p509Powerful = decodePanasonic216Lsb(store.encode(509, base.apply(AcAction.TURBO), AcAction.TURBO).single().patternMicros)
        assertEquals(0x20, p509Powerful[21] and 0x21)
        assertEquals((p509Powerful.take(26).sum() + 0xF4) and 0xFF, p509Powerful[26])

        val p509Quiet = decodePanasonic216Lsb(
            store.encode(509, base.copy(turboOn = true).apply(AcAction.QUIET), AcAction.QUIET).single().patternMicros
        )
        assertEquals(0x01, p509Quiet[21] and 0x21)
        assertEquals((p509Quiet.take(26).sum() + 0xF4) and 0xFF, p509Quiet[26])
    }

    @Test
    fun batch2MigratedHokkaidoRemoteMatchesAll58CatalogFramesViaProtocol28(): Unit = runBlocking {
        val root = locateRepoRoot()
        val catalogFile = File(root, "app/src/main/assets/catalog_v1.db")
        val store = AcSignalStore(RuntimeEnvironment.getApplication())
        val remoteId = "R_spec_air_22916_open_1"
        assertEquals(28, store.protocolFor(remoteId))
        assertTrue(remoteId in store.remoteIdsForProtocol(28))

        fun decodeCoolixMsb6(pulses: IntArray): IntArray {
            val bits = IntArray(96)
            var idx = 0
            for (p in 3 until 99 step 2) bits[idx++] = if (pulses[p] > 1000) 1 else 0
            for (p in 103 until 199 step 2) bits[idx++] = if (pulses[p] > 1000) 1 else 0
            return IntArray(6) { byteIdx ->
                var v = 0
                for (b in 0 until 8) {
                    if (bits[byteIdx * 8 + b] != 0) v = v or (1 shl (7 - b))
                }
                v
            }
        }

        val stateRegex = Regex("^(cool|heat)(\\d+)(low|med|high)$")
        val fanMap = mapOf("low" to AcFanSpeed.LOW, "med" to AcFanSpeed.MEDIUM, "high" to AcFanSpeed.HIGH)
        val modeMap = mapOf("cool" to AcMode.COOL, "heat" to AcMode.HEAT)
        var verified = 0

        SQLiteDatabase.openDatabase(catalogFile.path, null, SQLiteDatabase.OPEN_READONLY).use { catDb ->
            val keySetBlob = catDb.rawQuery(
                "SELECT data FROM key_sets WHERE remote_id=? AND legacy=0",
                arrayOf(remoteId)
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getBlob(0)
            }
            val rows = Json.parseToJsonElement(
                InflaterInputStream(ByteArrayInputStream(keySetBlob)).bufferedReader().use { it.readText() }
            ).jsonArray
            assertEquals(58, rows.size)

            for (row in rows) {
                val arr = row.jsonArray
                val label = arr[1].jsonPrimitive.content
                val signalId = arr[2].jsonPrimitive.content
                val (freq, catPulses) = catDb.rawQuery(
                    "SELECT frequency, pulses FROM signals WHERE signal_id=?",
                    arrayOf(signalId)
                ).use { c ->
                    assertTrue("Missing signal $signalId", c.moveToFirst())
                    val text = InflaterInputStream(ByteArrayInputStream(c.getBlob(1))).bufferedReader().use { it.readText() }
                    c.getInt(0) to text.split(',').mapNotNull { it.trim().toIntOrNull()?.let(::abs) }.toIntArray()
                }
                assertEquals(38_000, freq)
                val expectedBytes = decodeCoolixMsb6(catPulses)

                val encoded = when {
                    label == "关机" -> store.encode(28, AcSettings(powerOn = false), AcAction.POWER_OFF).single()
                    label.startsWith("fan") -> store.encode(
                        28,
                        AcSettings(powerOn = true, temperature = 26, mode = AcMode.FAN, fanSpeed = fanMap.getValue(label.removePrefix("fan"))),
                        AcAction.FAN
                    ).single()
                    else -> {
                        val m = checkNotNull(stateRegex.matchEntire(label)) { "Unexpected label $label" }
                        store.encode(
                            28,
                            AcSettings(
                                powerOn = true,
                                temperature = m.groupValues[2].toInt(),
                                mode = modeMap.getValue(m.groupValues[1]),
                                fanSpeed = fanMap.getValue(m.groupValues[3])
                            ),
                            AcAction.TEMP_UP
                        ).single()
                    }
                }
                assertEquals(38_000, encoded.frequencyHz)
                assertArrayEquals("Byte mismatch on $remoteId/$label", expectedBytes, decodeCoolixMsb6(encoded.patternMicros))
                verified++
            }
        }
        assertEquals(58, verified)
    }

    @Test
    fun batch3FujitsuArrah2eAndTechnibelMatchUpstreamAndCatalogBitForBit(): Unit = runBlocking {
        val root = locateRepoRoot()
        val catalogFile = File(root, "app/src/main/assets/catalog_v1.db")
        val store = AcSignalStore(RuntimeEnvironment.getApplication())

        fun decodeLsb(pulses: IntArray, bitCount: Int): IntArray = IntArray(bitCount / 8) { byteIdx ->
            var v = 0
            for (b in 0 until 8) {
                val pulseIdx = 3 + (byteIdx * 8 + b) * 2
                if (pulses[pulseIdx] > 800) v = v or (1 shl b)
            }
            v
        }

        fun decodeMsb(pulses: IntArray, bitCount: Int): IntArray = IntArray(bitCount / 8) { byteIdx ->
            var v = 0
            for (b in 0 until 8) {
                val pulseIdx = 3 + (byteIdx * 8 + b) * 2
                if (pulses[pulseIdx] > 1000) v = v or (1 shl (7 - b))
            }
            v
        }

        // --- 1. Protocol 756: IRFujitsuAC ARRAH2E (16B long + 7B/115p short power-off) ---
        assertEquals(756, store.protocolFor("R_spec_air_24_open_1"))
        assertEquals(756, store.protocolFor("R_spec_air_24_open_2"))
        val p756Actions = store.availableActions(756)
        assertEquals(
            setOf(
                AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
                AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING,
                AcAction.QUIET, AcAction.TIMER
            ),
            p756Actions
        )
        assertEquals(AcMode.entries, store.supportedModes(756))

        // Upstream golden vectors from IRremoteESP8266 test/ir_Fujitsu_test.cpp.
        val fujDefault = store.encode(
            756,
            AcSettings(powerOn = true, temperature = 24, mode = AcMode.COOL, fanSpeed = AcFanSpeed.HIGH, isSwingOn = true, horizontalSwingOn = true),
            AcAction.POWER_ON
        ).single()
        assertEquals(259, fujDefault.patternMicros.size)
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0xFE, 0x09, 0x30, 0x81, 0x01, 0x31, 0x00, 0x00, 0x00, 0x20, 0xFD),
            decodeLsb(fujDefault.patternMicros, 128)
        )

        val fujOff = store.encode(756, AcSettings(powerOn = false), AcAction.POWER_OFF).single()
        assertEquals(115, fujOff.patternMicros.size)
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0x02, 0xFD),
            decodeLsb(fujOff.patternMicros, 56)
        )

        val fujSwingHQuiet = store.encode(
            756,
            AcSettings(powerOn = true, temperature = 25, mode = AcMode.COOL, fanSpeed = AcFanSpeed.AUTO, horizontalSwingOn = true, quietOn = true),
            AcAction.QUIET
        ).single()
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0xFE, 0x09, 0x30, 0x90, 0x01, 0x24, 0x00, 0x00, 0x00, 0x20, 0xFB),
            decodeLsb(fujSwingHQuiet.patternMicros, 128)
        )

        val fujFanMed = store.encode(
            756,
            AcSettings(powerOn = true, temperature = 20, mode = AcMode.FAN, fanSpeed = AcFanSpeed.MEDIUM, horizontalSwingOn = true),
            AcAction.FAN
        ).single()
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0xFE, 0x09, 0x30, 0x40, 0x03, 0x22, 0x00, 0x00, 0x00, 0x20, 0x4B),
            decodeLsb(fujFanMed.patternMicros, 128)
        )

        val fujOffTimer30 = store.encode(
            756,
            AcSettings(powerOn = true, temperature = 26, mode = AcMode.AUTO, fanSpeed = AcFanSpeed.HIGH).apply(AcAction.TIMER, 30),
            AcAction.TIMER
        ).single()
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0xFE, 0x09, 0x30, 0xA0, 0x20, 0x01, 0x1E, 0x08, 0x00, 0x20, 0xC9),
            decodeLsb(fujOffTimer30.patternMicros, 128)
        )

        val fujOffTimer11h = store.encode(
            756,
            AcSettings(powerOn = true, temperature = 26, mode = AcMode.AUTO, fanSpeed = AcFanSpeed.HIGH).apply(AcAction.TIMER, 660),
            AcAction.TIMER
        ).single()
        assertArrayEquals(
            intArrayOf(0x14, 0x63, 0x00, 0x10, 0x10, 0xFE, 0x09, 0x30, 0xA0, 0x20, 0x01, 0x94, 0x0A, 0x00, 0x20, 0x51),
            decodeLsb(fujOffTimer11h.patternMicros, 128)
        )

        val fujOnTimer8h30 = decodeLsb(
            store.encode(
                756,
                AcSettings(powerOn = false, temperature = 26, mode = AcMode.AUTO, fanSpeed = AcFanSpeed.HIGH).apply(AcAction.TIMER, 510),
                AcAction.TIMER
            ).single().patternMicros,
            128
        )
        assertEquals(0x30, fujOnTimer8h30[9])
        assertEquals(0xE0, fujOnTimer8h30[12])
        assertEquals(0x9F, fujOnTimer8h30[13])
        assertEquals((-fujOnTimer8h30.slice(7..14).sum()) and 0xFF, fujOnTimer8h30[15])

        // --- 2. Protocol 757: IRTechnibelAc (7B MSB, 56b, 115p) ---
        assertEquals(757, store.protocolFor("R_spec_air_22796_open_1"))
        assertEquals(listOf(AcMode.COOL, AcMode.HEAT, AcMode.DRY, AcMode.FAN), store.supportedModes(757))
        assertEquals(
            setOf(
                AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
                AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.SLEEP, AcAction.TIMER
            ),
            store.availableActions(757)
        )
        assertFalse(store.supportsAction(757, AcSettings(powerOn = false, mode = AcMode.COOL, timerMinutes = 60), AcAction.TIMER))

        // Upstream golden vector from IRremoteESP8266 test/ir_Technibel_test.cpp (ConstructKnownState).
        val techKnown = decodeMsb(
            store.encode(
                757,
                AcSettings(powerOn = true, temperature = 18, mode = AcMode.COOL, fanSpeed = AcFanSpeed.MEDIUM, isSwingOn = true),
                AcAction.POWER_ON
            ).single().patternMicros,
            56
        )
        assertArrayEquals(intArrayOf(0x18, 0x81, 0x22, 0x12, 0x00, 0x00, 0x4B), techKnown)

        // Dry mode forces Fan=LOW even when caller sets HIGH.
        val techDry = decodeMsb(
            store.encode(757, AcSettings(powerOn = true, temperature = 22, mode = AcMode.DRY, fanSpeed = AcFanSpeed.HIGH), AcAction.FAN).single().patternMicros,
            56
        )
        assertEquals(0x01, techDry[2] and 0x07)

        // Sleep and 23h power-off timer set exact bits & checksum.
        val techSleepTimer = decodeMsb(
            store.encode(
                757,
                AcSettings(powerOn = true, temperature = 24, mode = AcMode.HEAT, fanSpeed = AcFanSpeed.MEDIUM, sleepOn = true).apply(AcAction.TIMER, 23 * 60),
                AcAction.TIMER
            ).single().patternMicros,
            56
        )
        assertEquals(0xC8, techSleepTimer[1])
        assertEquals(0x92, techSleepTimer[2])
        assertEquals(23, techSleepTimer[4])
        assertEquals(((techSleepTimer.slice(1..5).sum().inv()) + 1) and 0xFF, techSleepTimer[6])

        // --- 3. Cross-check catalog_v1.db frames for all 3 migrated remotes ---
        SQLiteDatabase.openDatabase(catalogFile.path, null, SQLiteDatabase.OPEN_READONLY).use { catDb ->
            fun loadKeyRows(remoteId: String) = Json.parseToJsonElement(
                InflaterInputStream(
                    ByteArrayInputStream(
                        catDb.rawQuery("SELECT data FROM key_sets WHERE remote_id=? AND legacy=0", arrayOf(remoteId)).use { c ->
                            assertTrue(c.moveToFirst())
                            c.getBlob(0)
                        }
                    )
                ).bufferedReader().use { it.readText() }
            ).jsonArray

            fun loadPulses(signalId: String): IntArray = catDb.rawQuery(
                "SELECT pulses FROM signals WHERE signal_id=?",
                arrayOf(signalId)
            ).use { c ->
                assertTrue("Missing $signalId", c.moveToFirst())
                InflaterInputStream(ByteArrayInputStream(c.getBlob(0))).bufferedReader().use { it.readText() }
                    .split(',').mapNotNull { it.trim().toIntOrNull()?.let(::abs) }.toIntArray()
            }

            // Fujitsu open_1 & open_2 share identical wire bytes; 186/187 match ARRAH2E (min-heat 10C excluded).
            val modeByFuj = mapOf(1 to AcMode.COOL, 2 to AcMode.DRY, 3 to AcMode.FAN, 4 to AcMode.HEAT)
            val fanByFuj = mapOf(0 to (AcFanSpeed.AUTO to false), 1 to (AcFanSpeed.HIGH to false), 2 to (AcFanSpeed.MEDIUM to false), 3 to (AcFanSpeed.LOW to false), 4 to (AcFanSpeed.AUTO to true))
            val open1Bytes = loadKeyRows("R_spec_air_24_open_1").map { it.jsonArray[1].jsonPrimitive.content to loadPulses(it.jsonArray[2].jsonPrimitive.content) }
            val open2Bytes = loadKeyRows("R_spec_air_24_open_2").map { it.jsonArray[1].jsonPrimitive.content to loadPulses(it.jsonArray[2].jsonPrimitive.content) }
            assertEquals(187, open1Bytes.size)
            assertEquals(187, open2Bytes.size)
            var fujMatched = 0
            for (i in open1Bytes.indices) {
                val (lbl1, p1) = open1Bytes[i]
                val p2 = open2Bytes[i].second
                val d1 = decodeLsb(p1, if (p1.size == 115) 56 else 128)
                val d2 = decodeLsb(p2, if (p2.size == 115) 56 else 128)
                assertArrayEquals("open_1 vs open_2 wire bytes differ at $lbl1", d1, d2)
                if (lbl1 == "关机") {
                    assertArrayEquals(d1, decodeLsb(fujOff.patternMicros, 56))
                    fujMatched++
                    continue
                }
                if (d1[9] == 0x0B) continue // 10C min-heat special mode outside 16..30C AcSettings.
                val powerBit = (d1[8] and 1) == 1
                val tempC = (d1[8] ushr 2) / 4 + 16
                val mode = modeByFuj.getValue(d1[9])
                val (fan, quiet) = fanByFuj.getValue(d1[10])
                val settings = AcSettings(powerOn = true, temperature = tempC, mode = mode, fanSpeed = fan, quietOn = quiet)
                val action = when {
                    powerBit -> AcAction.POWER_ON
                    quiet -> AcAction.QUIET
                    else -> AcAction.TEMP_UP
                }
                assertArrayEquals(
                    "Fujitsu P756 mismatch on $lbl1",
                    d1,
                    decodeLsb(store.encode(756, settings, action).single().patternMicros, 128)
                )
                fujMatched++
            }
            assertEquals(186, fujMatched)

            // Technibel R_spec_air_22796_open_1: 36/36 frames match P757 byte-for-byte.
            val techRows = loadKeyRows("R_spec_air_22796_open_1")
            assertEquals(36, techRows.size)
            val modeByTech = mapOf(1 to AcMode.COOL, 2 to AcMode.DRY, 4 to AcMode.FAN, 8 to AcMode.HEAT)
            val fanByTech = mapOf(1 to AcFanSpeed.LOW, 2 to AcFanSpeed.MEDIUM, 4 to AcFanSpeed.HIGH)
            var techMatched = 0
            for (el in techRows) {
                val arr = el.jsonArray
                val lbl = arr[1].jsonPrimitive.content
                val exp = decodeMsb(loadPulses(arr[2].jsonPrimitive.content), 56)
                val power = (exp[1] and 0x80) != 0
                val mode = modeByTech.getValue(exp[1] and 0x0F)
                val fan = fanByTech.getValue(exp[2] and 0x07)
                val swing = (exp[2] and 0x20) != 0
                val tempC = exp[3] and 0x7F
                val action = when {
                    !power -> AcAction.POWER_OFF
                    (exp[1] and 0x20) != 0 -> AcAction.TEMP_UP
                    (exp[1] and 0x10) != 0 -> AcAction.FAN
                    else -> AcAction.MODE
                }
                val actual = decodeMsb(
                    store.encode(
                        757,
                        AcSettings(powerOn = power, temperature = tempC, mode = mode, fanSpeed = fan, isSwingOn = swing),
                        action
                    ).single().patternMicros,
                    56
                )
                assertArrayEquals("Technibel P757 mismatch on $lbl", exp, actual)
                techMatched++
            }
            assertEquals(36, techMatched)
        }
    }

    @Test
    fun temperatureInvarianceRawSignalMatchingDefensiveCloningAndLegacyDbCleanupWorkOffline(): Unit = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = AcSignalStore(app)

        // 1. Temperature invariance rules across representative protocols.
        assertTrue(store.isTemperatureInvariant(27, AcSettings(mode = AcMode.FAN), AcAction.TEMP_UP))
        assertTrue(store.isTemperatureInvariant(27, AcSettings(mode = AcMode.AUTO), AcAction.TEMP_DOWN))
        assertFalse(store.isTemperatureInvariant(27, AcSettings(mode = AcMode.COOL), AcAction.TEMP_UP))
        assertFalse(store.isTemperatureInvariant(184, AcSettings(mode = AcMode.FAN), AcAction.TEMP_UP))
        assertTrue(store.isTemperatureInvariant(184, AcSettings(mode = AcMode.AUTO), AcAction.TEMP_UP))
        assertTrue(store.isTemperatureInvariant(628, AcSettings(mode = AcMode.FAN), AcAction.TEMP_UP))
        assertTrue(store.isTemperatureInvariant(628, AcSettings(mode = AcMode.DRY), AcAction.TEMP_DOWN))
        assertTrue(store.isTemperatureInvariant(628, AcSettings(mode = AcMode.AUTO), AcAction.TEMP_UP))
        assertFalse(store.isTemperatureInvariant(628, AcSettings(mode = AcMode.COOL), AcAction.TEMP_UP))

        // 2. Pure-Kotlin raw capture matching across exact and +/-6% jittered bursts.
        for (samplePid in listOf(27, 184, 651, 667, 670)) {
            val exact = store.encode(samplePid, AcSettings(temperature = 26, mode = AcMode.COOL), AcAction.POWER_ON).first()
            val exactMatches = store.matchProtocolsByRawSignal(exact, maxProtocols = 5)
            assertTrue("Expected P$samplePid in exact matches: $exactMatches", exactMatches.any { it.first == samplePid && it.second >= 0.95f })

            val jittered = IrSignal.Raw(
                exact.frequencyHz,
                IntArray(exact.patternMicros.size) { idx ->
                    val scale = if (idx % 2 == 0) 1.06 else 0.94
                    (exact.patternMicros[idx] * scale).toInt().coerceAtLeast(100)
                }
            )
            val jitterMatches = store.matchProtocolsByRawSignal(jittered, maxProtocols = 5)
            assertTrue("Expected P$samplePid in jittered matches: $jitterMatches", jitterMatches.any { it.first == samplePid && it.second >= 0.85f })
        }

        // 3. Immutability of cached frames.
        val first = store.encode(670, AcSettings(), AcAction.TEMP_UP)
        val savedLead = first[0].patternMicros[0]
        first[0].patternMicros[0] = 88_888
        val second = store.encode(670, AcSettings(), AcAction.TEMP_UP)
        assertEquals(savedLead, first[0].patternMicros[0])
        assertEquals(savedLead, second[0].patternMicros[0])

        // 4. Stale disk ac_states_v2.db + sidecars + prefs cleanup without recreating any SQLite file.
        val legacyDb = app.getDatabasePath(AcSignalStore.DB_FILE_NAME)
        legacyDb.parentFile?.mkdirs()
        val sidecars = listOf(
            legacyDb,
            File(legacyDb.path + ".tmp"),
            File(legacyDb.path + "-wal"),
            File(legacyDb.path + "-shm"),
            File(legacyDb.path + "-journal")
        )
        sidecars.forEach { it.writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val prefs = app.getSharedPreferences(AcSignalStore.META_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt(AcSignalStore.KEY_INSTALLED_AC_DB_VERSION, 7)
            .putLong(AcSignalStore.KEY_INSTALLED_AC_APP_VERSION_CODE, 6L)
            .commit()

        store.compactExistingCache()

        sidecars.forEach { file ->
            assertFalse("Expected ${file.name} to be deleted by compactExistingCache()", file.exists())
        }
        assertFalse(prefs.contains(AcSignalStore.KEY_INSTALLED_AC_DB_VERSION))
        assertFalse(prefs.contains(AcSignalStore.KEY_INSTALLED_AC_APP_VERSION_CODE))
    }

    companion object {
        private val GOLDEN_PROTOCOLS = listOf(
        GoldenProtocol(1, 38000, 8400, "e39c4c895f95a1deb64f69f2"),
        GoldenProtocol(2, 38000, 8400, "4e584297f16774ddc1634e48"),
        GoldenProtocol(4, 38000, 8400, "261d43cf8c01d6bef8bf705e"),
        GoldenProtocol(5, 38000, 8400, "a01ffafc3ff32a257c2234f8"),
        GoldenProtocol(7, 38000, 8400, "43f248d6be0dc64976736589"),
        GoldenProtocol(8, 38000, 8400, "20261f05bcd70e3e654b0210"),
        GoldenProtocol(10, 38000, 8400, "89b46a4f5dee31c0396f405d"),
        GoldenProtocol(11, 38000, 8400, "b1df92a5786496654a51026e"),
        GoldenProtocol(12, 38000, 8400, "158ff7adc857ed842b475768"),
        GoldenProtocol(13, 38000, 8400, "66d431d984e64d7534fd3256"),
        GoldenProtocol(14, 38000, 8400, "8b7c8d8fef320baad53518c7"),
        GoldenProtocol(15, 38000, 8400, "e94354f4e5696b8eefa86ec7"),
        GoldenProtocol(17, 38000, 8400, "849624eb52349e1d26284a3e"),
        GoldenProtocol(21, 39500, 8400, "5118eeb8bc263276a39dd2a0"),
        GoldenProtocol(22, 38000, 8400, "eb26ee7fbf9f7a9049aed44d"),
        GoldenProtocol(23, 38000, 8400, "b95455ee268c3ca6fdf0bea4"),
        GoldenProtocol(25, 38000, 8400, "1f760fac1f15ca3916cf9773"),
        GoldenProtocol(27, 39500, 8400, "967be13c02d3eeadae458f7b"),
        GoldenProtocol(28, 38000, 8400, "e420337ac603d5e5efd4190c"),
        GoldenProtocol(31, 38000, 8400, "3a0f5d024d7b74b1f96116de"),
        GoldenProtocol(32, 38000, 8400, "47addb0cad8f687c0c725f52"),
        GoldenProtocol(35, 38000, 8400, "84ec4af747e6cc4691552fb3"),
        GoldenProtocol(39, 38900, 8400, "4d19f80911837117805bee1a"),
        GoldenProtocol(47, 39200, 8400, "3bf39ee10e4a2818e592b83c"),
        GoldenProtocol(53, 38000, 8400, "3ee96348b1afbddc59bd4fcc"),
        GoldenProtocol(54, 38000, 8400, "f592180a11b01ba9563d7477"),
        GoldenProtocol(70, 38000, 8400, "617f53b23031f988ed01e39d"),
        GoldenProtocol(71, 38000, 8400, "0a09ac63d2d9f6e6ed25a050"),
        GoldenProtocol(74, 38000, 8400, "538f78418c85f37aa72f909e"),
        GoldenProtocol(76, 41000, 8400, "d73c39e7481df36482eed4d1"),
        GoldenProtocol(84, 38000, 8400, "60369d5d131177ebe22e3907"),
        GoldenProtocol(93, 38000, 8400, "58a82dbdd95be14da33d5202"),
        GoldenProtocol(143, 38000, 8400, "41ec239d921a031160fd52e6"),
        GoldenProtocol(146, 38000, 8400, "3e6f8eb68fc98f005ca1d5ef"),
        GoldenProtocol(147, 38000, 8400, "a44007635e239bd76052da97"),
        GoldenProtocol(148, 38000, 8400, "3511e372f8884537a16335d9"),
        GoldenProtocol(149, 38000, 8400, "6d5c27fe360b5f1f6f40db8d"),
        GoldenProtocol(152, 38000, 8400, "86a0259b1572720b2d345d6c"),
        GoldenProtocol(154, 38000, 8400, "0af22b27a376208947dc0805"),
        GoldenProtocol(155, 38000, 8400, "84c27215a3d552cde0e9e5fa"),
        GoldenProtocol(156, 38000, 8400, "3c2d9e7a0d7cccb3905b717e"),
        GoldenProtocol(160, 38000, 8400, "6221a4f1032572de4ce94ea2"),
        GoldenProtocol(161, 38000, 8400, "8541f94d14621c87ad058bfd"),
        GoldenProtocol(168, 38000, 8400, "6f5fe24dc7b119b55fef9023"),
        GoldenProtocol(169, 38000, 8400, "f05866e608bb5b99e632c709"),
        GoldenProtocol(178, 38000, 8400, "e7c65a92138ca7eab0591d6c"),
        GoldenProtocol(184, 38000, 8400, "1e882942177aae7dd1b12b54"),
        GoldenProtocol(185, 38000, 8400, "1ad2fca4dc0385a9c01703bf"),
        GoldenProtocol(195, 38000, 8400, "84aa301ef9e9750ea6826f6b"),
        GoldenProtocol(501, 38000, 8400, "781ed85d5b3d6d11ef6d5d49"),
        GoldenProtocol(507, 38000, 8400, "78376064d24539c2fad6bef8"),
        GoldenProtocol(509, 38000, 8400, "df13d441cd169b08cbfa9031"),
        GoldenProtocol(532, 38000, 8400, "81d946a84a09a7be228ed153"),
        GoldenProtocol(579, 38000, 8400, "d217120642f2f3e21776330e"),
        GoldenProtocol(628, 38000, 8400, "94d9336d9d3d85a615fe0e6a"),
        GoldenProtocol(629, 38000, 8400, "aabfac02c0512118a5a3ecac"),
        GoldenProtocol(630, 38000, 8400, "e7d379b5a00a3e359c8626bd"),
        GoldenProtocol(632, 38000, 8400, "0bfc2ae782f94f168a44ef33"),
        GoldenProtocol(634, 38000, 8400, "f072d422e55b8a91a47418b2"),
        GoldenProtocol(635, 38000, 6720, "efefb70100b2de0b96accbae"),
        GoldenProtocol(636, 38000, 8400, "b8012412f1ba566bcfd6ba19"),
        GoldenProtocol(637, 38000, 8400, "e0d0da9ac56c4ff6ff299262"),
        GoldenProtocol(638, 38000, 8400, "76c1287ef76c7e34d66f0952"),
        GoldenProtocol(639, 38000, 8400, "9ce275fe6727af63bdb68872"),
        GoldenProtocol(640, 38000, 8400, "5376de1a93f8d05589f1dcaf"),
        GoldenProtocol(641, 38000, 8400, "4de88147f6240bf02fcb1760"),
        GoldenProtocol(642, 38000, 8400, "cc593153c3256bf94f42d593"),
        GoldenProtocol(643, 38000, 8400, "4561560a576c2f8ac50ca737"),
        GoldenProtocol(644, 38000, 8400, "801a98a1bcd8ee4e4df417af"),
        GoldenProtocol(645, 38000, 8400, "004e211367d3c4d3700cc788"),
        GoldenProtocol(646, 38000, 8400, "2114579149d43d46a563252d"),
        GoldenProtocol(647, 38000, 8400, "5b6ef9803bec77a348f3b096"),
        GoldenProtocol(648, 38000, 8400, "62c36966422554ffb23479f3"),
        GoldenProtocol(649, 38000, 8400, "7ae313cef897365c5edd3eaa"),
        GoldenProtocol(650, 38000, 8400, "817fa1b8c5a283875d3981a1"),
        GoldenProtocol(651, 33000, 8400, "ec15f1d12cb963c4847d0fbf"),
        GoldenProtocol(652, 38000, 8400, "fd5696899d05be2af7348e8b"),
        GoldenProtocol(653, 38000, 8400, "51f4b1ac79338f1779f697c5"),
        GoldenProtocol(656, 38000, 8400, "cbf11efae919810489dc4616"),
        GoldenProtocol(657, 38000, 8400, "3bddbc190b94b4f6ff843b4c"),
        GoldenProtocol(658, 38000, 8400, "c603dcaa9bcfbc21cecc57fd"),
        GoldenProtocol(659, 38000, 8400, "30dc984d32411702c074ca20"),
        GoldenProtocol(660, 38000, 8400, "62b6ea9d2c9ac326146f8f91"),
        GoldenProtocol(662, 38000, 8400, "59d4f37508175a20ad1c7fa7"),
        GoldenProtocol(663, 38000, 8400, "028ac58f67539727103182b4"),
        GoldenProtocol(664, 38000, 8400, "7ef703e83cff4f61288f38c7"),
        GoldenProtocol(665, 38000, 8400, "44b6bfd813dd83b5f6c07012"),
        GoldenProtocol(667, 38000, 8400, "6979037d8c7c7d0878e76b60"),
        GoldenProtocol(668, 38000, 8400, "b6c677c9e521b05bd9352ecc"),
        GoldenProtocol(669, 38000, 8400, "33dc3a7486c4e41290754148"),
        GoldenProtocol(670, 38000, 8400, "7a9697f1d3cf143c12d28c4f"),
        GoldenProtocol(671, 38000, 7920, "619f65deb10cd3ef6037a1ce"),
        GoldenProtocol(672, 38000, 8400, "3c15ecf4b5d121570e942390"),
        GoldenProtocol(673, 38000, 8400, "4f75016b2c1fcc415acf7574"),
        GoldenProtocol(674, 38000, 8400, "e23aece28c2c6ec2221f420f"),
        GoldenProtocol(675, 38000, 8400, "6a37cc55e1d295c7a9ea04fe"),
        GoldenProtocol(676, 38000, 8400, "72cb47a7325133f3d40fdbb4"),
        GoldenProtocol(677, 38000, 8400, "51c46a657389eec0c3f3e849"),
        GoldenProtocol(678, 38000, 8400, "4cde957833c9a04879547087"),
        GoldenProtocol(679, 38000, 8400, "6d945e7b2aef7dfddd04bd8f"),
        GoldenProtocol(755, 38000, 8400, "42be9b6f32cb588ef714b7fb"),
        GoldenProtocol(756, 38000, 8400, "0255521fa40604cca1893cd0"),
        GoldenProtocol(757, 38000, 6720, "446ef2a3aeef6b4b8cfb2d4e")
        )
    }
}
