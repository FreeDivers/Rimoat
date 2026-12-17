package org.qinyan.rimoat

import org.qinyan.rimoat.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import org.qinyan.rimoat.ui.components.timerSliderOptions

class AcTimerOptionsTest {
    @Test fun minuteTimerUsesHalfHourSliderStops() {
        assertEquals((0..1440 step 30).toList(), timerSliderOptions(AcTimerOptions.forProtocol(670)))
    }

    @Test fun quarterHourTimerUsesHalfHourSliderStops() {
        assertEquals((0..1440 step 30).toList(), timerSliderOptions(AcTimerOptions.forProtocol(671)))
    }

    @Test fun timerStartingAtOneHourDoesNotInventHalfHourOption() {
        assertEquals(listOf(0) + (60..1440 step 30).toList(), timerSliderOptions(AcTimerOptions.forProtocol(667)))
    }

    @Test fun twelveHourMinuteTimerKeepsItsSupportedSliderRange() {
        assertEquals((0..720 step 30).toList(), timerSliderOptions(AcTimerOptions.forProtocol(645)))
    }

    @Test fun shortOptionListsKeepEveryStopAndAllCoarseStopsAreSupported() {
        for (protocol in 628..678) {
            val full = AcTimerOptions.forProtocol(protocol)
            val stops = timerSliderOptions(full)
            assertTrue(stops.size <= 49)
            assertTrue(stops.all { it in full })
            if (full.size <= 49) assertEquals(full, stops)
            else assertTrue(stops.all { it % 30 == 0 })
        }
    }

    @Test fun everyBundledTimerHasCanonicalOptions() {
        val featuresFile = listOf(
            File("src/main/assets/ac_features.json"),
            File("../app/src/main/assets/ac_features.json"),
            File("app/src/main/assets/ac_features.json")
        ).first { it.isFile }
        val features = Json.parseToJsonElement(featuresFile.readText()).jsonObject
        val declared = features.filterValues { v -> v.jsonObject.getValue("keys").jsonArray.any { it.jsonPrimitive.int == 876 } }.keys.map { it.toInt() }.toSet()
        assertEquals(42, declared.size)
        val supported = (0..1000).filter { AcTimerOptions.forProtocol(it).isNotEmpty() }.toSet()
        assertEquals(declared, supported)
        supported.forEach { protocol ->
            val options = AcTimerOptions.forProtocol(protocol)
            assertEquals(0, options.first())
            assertTrue(options.zipWithNext().all { (a, b) -> a < b })
            assertTrue(options.last() <= 1440)
        }
    }

    @Test fun roundingClampingAndWrapsAreNotExposedAsDurations() {
        for (protocol in listOf(184, 185, 501, 634, 635, 636, 639, 640, 646, 651, 652, 657, 658, 659, 660, 669, 671, 673, 674, 678)) {
            assertFalse("$protocol: 31", 31 in AcTimerOptions.forProtocol(protocol))
            assertFalse("$protocol: 78", 78 in AcTimerOptions.forProtocol(protocol))
        }
        for (greeProtocol in listOf(184, 185, 501)) {
            assertEquals(listOf(0) + (30..1440 step 30).toList(), AcTimerOptions.forProtocol(greeProtocol, powerOn = true))
            assertEquals(listOf(0) + (30..1440 step 30).toList(), AcTimerOptions.forProtocol(greeProtocol, powerOn = false))
        }
        assertEquals(720, AcTimerOptions.forProtocol(645).last())
        assertEquals(420, AcTimerOptions.forProtocol(673).last())
        assertEquals(1430, AcTimerOptions.forProtocol(635).last())
        assertEquals(1380, AcTimerOptions.forProtocol(647).last())
        assertEquals((0..1440).toList(), AcTimerOptions.forProtocol(670))
        assertEquals((0..1440).toList(), AcTimerOptions.forProtocol(670, powerOn = false))
        assertTrue(600 in AcTimerOptions.forProtocol(658))
        assertFalse(630 in AcTimerOptions.forProtocol(658))
        assertTrue(660 in AcTimerOptions.forProtocol(658))
        assertTrue(31 in AcTimerOptions.forProtocol(628))
        assertTrue(78 in AcTimerOptions.forProtocol(628))
    }

    @Test fun timerPreservesPowerAndUnsupportedOnTimersAreUnavailable() {
        val off = AcSettings(powerOn = false).apply(AcAction.TIMER, 60)
        assertFalse(off.powerOn)
        assertEquals(0, off.nativeState()[0].toInt())
        assertTrue(AcTimerOptions.supports(635, off))
        for (protocol in listOf(637, 660, 668, 673)) assertFalse(AcTimerOptions.supports(protocol, off))
        assertFalse(AcTimerOptions.supports(635, AcSettings(timerMinutes = 31)))
        assertTrue(AcTimerOptions.supports(635, AcSettings(timerMinutes = 30)))
        assertEquals(0, off.apply(AcAction.TIMER, 0).nativeState()[10].toInt())
    }

    @Test fun nonTimerActionsNeverKeepTimerMinutesInProtocolEncodingAndReportUncertainty() {
        for (protocol in listOf(628, 637, 657, 660, 670, 678)) {
            for (action in listOf(AcAction.TEMP_UP, AcAction.TEMP_DOWN, AcAction.MODE, AcAction.FAN, AcAction.POWER_OFF)) {
                assertEquals(
                    AcTimerNonTimerEffect.UNCERTAIN,
                    AcTimerOptions.nonTimerActionEffect(protocol, action, previousPowerOn = true, nextPowerOn = action != AcAction.POWER_OFF)
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            AcTimerOptions.nonTimerActionEffect(670, AcAction.TIMER, previousPowerOn = true, nextPowerOn = true)
        }
        val active = AcSettings(
            powerOn = true,
            timerMinutes = 120,
            timerSentAtEpochMs = 1_794_175_200_000L,
            timerTargetPowerOn = false
        )
        val encodedTemp = active.apply(AcAction.TEMP_UP).forProtocolEncoding(AcAction.TEMP_UP)
        assertEquals(0, encodedTemp.timerMinutes)
        assertEquals(0, encodedTemp.nativeState()[10].toInt())
        assertEquals(0L, encodedTemp.timerSentAtEpochMs)
        assertTrue(AcTimerOptions.supports(670, active.forProtocolEncoding(AcAction.TIMER)))
    }

}
