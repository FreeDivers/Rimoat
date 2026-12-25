package org.qinyan.rimoat

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AC_TIMER_MILLIS_PER_MINUTE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.commitAcTimerRecord
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrBrandKind
import org.qinyan.rimoat.data.db.classifyCatalogBrandKind
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.forProtocolEncoding
import org.qinyan.rimoat.data.resolvePreservedTimerMinutes
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal

class CoreModelFoundationTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val sentAt2200Utc = 1_794_175_200_000L

    @Test
    fun applianceTypeAddsNewSubtypesKeepsCustomLastAndRoundTripsJson() {
        assertEquals(ApplianceType.CUSTOM, ApplianceType.entries.last())
        assertEquals("purifier", ApplianceType.AIR_PURIFIER.catalogCode)
        assertEquals(DeviceCategory.FAN, ApplianceType.AIR_PURIFIER.category)
        assertTrue(ApplianceType.AIR_PURIFIER.isSpecificSubtype)

        assertEquals("heater", ApplianceType.WATER_HEATER.catalogCode)
        assertEquals(DeviceCategory.CUSTOM, ApplianceType.WATER_HEATER.category)
        assertTrue(ApplianceType.WATER_HEATER.isSpecificSubtype)

        assertEquals("vacuum", ApplianceType.ROBOT_VACUUM.catalogCode)
        assertEquals(DeviceCategory.CUSTOM, ApplianceType.ROBOT_VACUUM.category)
        assertTrue(ApplianceType.ROBOT_VACUUM.isSpecificSubtype)

        assertEquals(ApplianceType.AIR_PURIFIER, ApplianceType.fromCatalogCode("purifier"))
        assertEquals(ApplianceType.WATER_HEATER, ApplianceType.fromCatalogCode("HEATER"))
        assertEquals(ApplianceType.ROBOT_VACUUM, ApplianceType.fromCatalogCode("vacuum"))
        assertEquals(ApplianceType.AIR_PURIFIER, ApplianceType.fromSourceRemoteId("R_purifier_40_1"))
        assertEquals(ApplianceType.WATER_HEATER, ApplianceType.fromSourceRemoteId("R_heater_26_1"))
        assertEquals(ApplianceType.ROBOT_VACUUM, ApplianceType.fromSourceRemoteId("R_vacuum_483_1"))

        for (type in listOf(ApplianceType.AIR_PURIFIER, ApplianceType.WATER_HEATER, ApplianceType.ROBOT_VACUUM)) {
            val profile = RemoteProfile(
                id = "r_${type.catalogCode}",
                name = type.name,
                category = type.category,
                applianceType = type,
                updatedAt = 1L
            )
            val decoded = json.decodeFromString(RemoteProfile.serializer(), json.encodeToString(RemoteProfile.serializer(), profile))
            assertEquals(type, decoded.applianceType)
            assertEquals(type, decoded.effectiveApplianceType())
            assertEquals(type.category, decoded.category)
        }
    }

    @Test
    fun timerAlignmentSnapsToNearestPositiveOptionAndSkipsUnsupportedProtocols() {
        // Protocol 639: 30..1440 step 30
        assertEquals(30, AcTimerOptions.nearestPositiveOption(639, 10, powerOn = true))
        assertEquals(30, AcTimerOptions.nearestPositiveOption(639, 40, powerOn = true))
        assertEquals(30, AcTimerOptions.nearestPositiveOption(639, 45, powerOn = true))
        assertEquals(60, AcTimerOptions.nearestPositiveOption(639, 50, powerOn = true))
        assertEquals(90, AcTimerOptions.nearestPositiveOption(639, 90, powerOn = true))

        // Protocol 628: 1..1440 step 1
        assertEquals(47, AcTimerOptions.preservedTimerMinutes(628, 47, powerOn = true))
        // Protocol 671: 15..1440 step 15
        assertEquals(45, AcTimerOptions.preservedTimerMinutes(671, 43, powerOn = true))
        assertEquals(60, AcTimerOptions.preservedTimerMinutes(671, 55, powerOn = true))
        // Protocol 657: powerOn uses 60m steps, powerOff uses 30m steps up to 570
        assertEquals(60, AcTimerOptions.preservedTimerMinutes(657, 80, powerOn = true))
        assertEquals(120, AcTimerOptions.preservedTimerMinutes(657, 95, powerOn = true))
        assertEquals(90, AcTimerOptions.preservedTimerMinutes(657, 85, powerOn = false))
        // Protocol 637: power-on only
        assertEquals(60, AcTimerOptions.preservedTimerMinutes(637, 60, powerOn = true))
        assertNull(AcTimerOptions.preservedTimerMinutes(637, 60, powerOn = false))
        // Protocol 670 uses dedicated timer frames and must not mix timers into non-timer frames
        assertFalse(AcTimerOptions.supportsMixedTimerInNonTimerAction(670, powerOn = true))
        assertNull(AcTimerOptions.preservedTimerMinutes(670, 90, powerOn = true))
        // Protocol 27 has no timer options at all
        assertNull(AcTimerOptions.preservedTimerMinutes(27, 90, powerOn = true))
    }

    @Test
    fun preservedTimerCarriesThroughEncodingAndMaintainsSmoothEtaWithoutUncertainty() {
        val active = AcSettings(
            powerOn = true,
            temperature = 25,
            timerMinutes = 120,
            timerSentAtEpochMs = sentAt2200Utc,
            timerTargetPowerOn = false
        )
        val at2230 = sentAt2200Utc + 30L * AC_TIMER_MILLIS_PER_MINUTE
        val preserved = resolvePreservedTimerMinutes(
            protocol = 639,
            previous = active,
            nextPowerOn = true,
            action = AcAction.TEMP_UP,
            nowEpochMs = at2230
        )
        assertEquals(90, preserved)

        val encoded = active.apply(AcAction.TEMP_UP).forProtocolEncoding(AcAction.TEMP_UP, preservedTimerMinutes = preserved!!)
        assertEquals(26, encoded.temperature)
        assertEquals(90, encoded.timerMinutes)
        assertEquals(1, encoded.nativeState()[10].toInt())

        val committed = commitAcTimerRecord(
            previous = active,
            encoded = encoded,
            protocol = 639,
            action = AcAction.TEMP_UP,
            sentAtEpochMs = at2230
        )
        assertEquals(90, committed.timerMinutes)
        assertEquals(at2230, committed.timerSentAtEpochMs)
        assertEquals(false, committed.timerTargetPowerOn)
        assertFalse(committed.timerStateUncertain)

        val evaluated = committed.evaluateTimerRecord(at2230) as AcTimerRecordState.ActiveWithEta
        assertEquals(sentAt2200Utc + 120L * AC_TIMER_MILLIS_PER_MINUTE, evaluated.estimatedTriggerEpochMs)
        assertEquals(AcTimerDirection.TURN_OFF, evaluated.direction)

        // Power-off command must NOT preserve the turn-off timer into a turn-on timer.
        assertNull(resolvePreservedTimerMinutes(639, active, nextPowerOn = false, action = AcAction.POWER_OFF, nowEpochMs = at2230))
        // Expired timer must NOT be preserved.
        val pastEta = sentAt2200Utc + 125L * AC_TIMER_MILLIS_PER_MINUTE
        assertNull(resolvePreservedTimerMinutes(639, active, nextPowerOn = true, action = AcAction.TEMP_UP, nowEpochMs = pastEta))
        // Legacy unknown-timestamp timer must NOT guess remaining duration.
        val legacy = active.copy(timerSentAtEpochMs = 0L)
        assertNull(resolvePreservedTimerMinutes(639, legacy, nextPowerOn = true, action = AcAction.TEMP_UP, nowEpochMs = at2230))
    }

    @Test
    fun powerOffBlocksImplicitPowerOnForTemperatureActions() = runBlocking {
        val off = AcSettings(powerOn = false, temperature = 24)
        assertEquals(off, off.apply(AcAction.TEMP_UP))
        assertEquals(off, off.apply(AcAction.TEMP_DOWN))
        assertFalse(off.apply(AcAction.TEMP_UP).powerOn)
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, off.powerOffRestrictionReason(AcAction.TEMP_UP))
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, off.powerOffRestrictionReason(AcAction.TEMP_DOWN))
        assertNull(off.powerOffRestrictionReason(AcAction.POWER_ON))
        assertNull(off.powerOffRestrictionReason(AcAction.TIMER))

        val encoder = object : AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String) = 27
            override suspend fun supportedModes(protocol: Int) = AcMode.entries
            override suspend fun encode(protocol: Int, settings: AcSettings, action: AcAction): List<IrSignal.Raw> = emptyList()
        }
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, encoder.unavailableReason(27, off, AcAction.TEMP_UP))
        assertEquals(AcUnavailableReason.STATE_RESTRICTED, encoder.unavailableReason(27, off, AcAction.TEMP_DOWN))
        assertNull(encoder.unavailableReason(27, off, AcAction.POWER_ON))
        assertNull(encoder.unavailableReason(27, off.apply(AcAction.POWER_ON), AcAction.TEMP_UP))
    }

    @Test
    fun brandClassificationSeparatesBroadcastOperatorsFromHardwareManufacturers() {
        val operators = listOf(
            IrBrand(130, "广东", "Guangdong", "guangdong", 56),
            IrBrand(109, "山东", "Shandong", "shandong", 39),
            IrBrand(128, "浙江", "Zhejiang", "zhejiang", 30),
            IrBrand(546, "中国电信", "China Telecom", "zhongguodianxin", 13),
            IrBrand(79, "东方有线", "OCN", "dongfangyouxian", 8),
            IrBrand(1795, "广东广电网络", "Guangdong Cable Network", "guangdongguangdianwangluo", 6),
            IrBrand(690, "康卡斯特", "Comcast", "kangkast", 3),
            IrBrand(99999, "江苏广电", "Jiangsu Cable", "jiangsuguangdian", 1)
        )
        for (op in operators) {
            assertEquals("${op.nameCn} should be BROADCAST_OPERATOR", IrBrandKind.BROADCAST_OPERATOR, op.brandKind)
            assertTrue(op.isBroadcastOperator)
        }

        val makers = listOf(
            IrBrand(58, "创维", "Skyworth", "chuangwei", 35),
            IrBrand(30, "华为", "Huawei", "huawei", 28),
            IrBrand(59, "索尼", "Sony", "suoni", 9),
            IrBrand(67, "同洲", "Coship", "tongzhou", 32),
            IrBrand(95, "上广电", "SVA", "shangguangdian", 6),
            IrBrand(0, "其它", "Other", "qita", 6)
        )
        for (maker in makers) {
            assertEquals("${maker.nameCn} should be HARDWARE_MANUFACTURER", IrBrandKind.HARDWARE_MANUFACTURER, maker.brandKind)
            assertFalse(maker.isBroadcastOperator)
        }
        assertEquals(IrBrandKind.BROADCAST_OPERATOR, classifyCatalogBrandKind(99998, "浙江", "Zhejiang"))
    }

    @Test
    fun acTemperatureBoundsAreUnifiedAcrossStateMethods() {
        assertEquals(16..30, AC_TEMP_RANGE)
        val base = AcSettings(powerOn = true, temperature = AC_TEMP_RANGE.last)
        assertTrue(base.isLegacyState())
        assertEquals(AC_TEMP_RANGE.last, base.nativeState()[2].toInt())
        base.stateKey(AcAction.TEMP_UP)

        val aboveMax = base.copy(temperature = AC_TEMP_RANGE.last + 1)
        assertFalse(aboveMax.isLegacyState())
        for (invalidTemp in listOf(AC_TEMP_RANGE.first - 1, AC_TEMP_RANGE.last + 1)) {
            val invalid = base.copy(temperature = invalidTemp)
            assertThrows(IllegalArgumentException::class.java) { invalid.nativeState() }
            assertThrows(IllegalArgumentException::class.java) { invalid.stateKey(AcAction.TEMP_UP) }
        }
    }

    @Test
    fun acCleanPreservesPowerAndTimerMetadata() {
        val offWithTimer = AcSettings(
            powerOn = false,
            temperature = 25,
            timerMinutes = 90,
            timerSentAtEpochMs = sentAt2200Utc,
            timerTargetPowerOn = true,
            timerStateUncertain = false
        )
        assertEquals(offWithTimer, offWithTimer.apply(AcAction.CLEAN))

        val onUncertain = AcSettings(
            powerOn = true,
            temperature = 24,
            timerMinutes = 0,
            timerSentAtEpochMs = 0L,
            timerTargetPowerOn = false,
            timerStateUncertain = true
        )
        assertEquals(onUncertain, onUncertain.apply(AcAction.CLEAN))
    }

    @Test
    fun irSignalRawDefensivelyCopiesPatternAndPreservesJsonContract() {
        val input = intArrayOf(9000, 4500, 560, 1690)
        val raw = IrSignal.Raw(frequencyHz = 38000, patternMicros = input, captureSource = CaptureSource.HARDWARE)
        input[0] = 123

        val read = raw.patternMicros
        assertArrayEquals(intArrayOf(9000, 4500, 560, 1690), read)
        read[1] = 456
        assertArrayEquals(intArrayOf(9000, 4500, 560, 1690), raw.patternMicros)

        val (_, destructured) = raw
        destructured[2] = 789
        assertArrayEquals(intArrayOf(9000, 4500, 560, 1690), raw.patternMicros)

        val copyInput = intArrayOf(1000, 2000)
        val copied = raw.copy(patternMicros = copyInput)
        copyInput[0] = 9999
        assertArrayEquals(intArrayOf(1000, 2000), copied.patternMicros)
        assertEquals(raw, IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690), CaptureSource.HARDWARE))
        assertEquals(raw.hashCode(), IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690), CaptureSource.HARDWARE).hashCode())
        assertEquals("IrSignal.Raw(frequency=38000Hz, pulses=4)", raw.toString())

        val encoded = json.encodeToString(IrSignal.Raw.serializer(), raw)
        assertTrue(encoded.contains("\"frequencyHz\":38000"))
        assertTrue(encoded.contains("\"patternMicros\":[9000,4500,560,1690]"))
        assertTrue(encoded.contains("\"captureSource\":\"HARDWARE\""))
        assertEquals(raw, json.decodeFromString(IrSignal.Raw.serializer(), encoded))

        val minimalJson = Json { ignoreUnknownKeys = true }
        val decodedDefaults = minimalJson.decodeFromString(IrSignal.Raw.serializer(), """{"patternMicros":[9000,4500]}""")
        assertEquals(IrSignal.Raw(38000, intArrayOf(9000, 4500), null), decodedDefaults)
    }
}
