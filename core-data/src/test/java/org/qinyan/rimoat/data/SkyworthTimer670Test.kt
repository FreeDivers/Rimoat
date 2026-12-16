package org.qinyan.rimoat.data

import org.junit.Assert.*
import org.junit.Test

class SkyworthTimer670Test {
    @Test fun fullDayRetainsTwentyFourHoursAndUpdatesChecksum() {
        for (timerFlag in listOf(0x20, 0x40)) {
            val original = SkyworthTimer670Fixture.frame(1440, timerFlag)
            val restored = SkyworthTimer670.restoreHours(original, 1440)
            val bytes = SkyworthTimer670Fixture.decode(restored)

            assertEquals(24, bytes[7])
            assertEquals(0, bytes[8] and 0x3f)
            assertEquals(if (timerFlag == 0x20) 0x7e else 0x9e, bytes[13])
            assertEquals(0x65, SkyworthTimer670Fixture.decode(original)[7])
        }
    }

    @Test fun everySupportedDurationPreservesMinutesFlagsAndUnrelatedPulses() {
        for (powerOn in listOf(true, false)) {
            for (minutes in AcTimerOptions.forProtocol(670, powerOn).filter { it > 0 }) {
                for (mode in listOf(0x65, 0x6a, 0x69, 0x61, 0x62)) {
                    val original = SkyworthTimer670Fixture.frame(minutes, if (powerOn) 0x20 else 0x40, mode)
                    val saved = original.copyOf()
                    val restored = SkyworthTimer670.restoreHours(original, minutes)
                    val bytes = SkyworthTimer670Fixture.decode(restored)
                    assertEquals("Timer duration $minutes", minutes, bytes[7] * 60 + (bytes[8] and 0x3f))
                    assertEquals(bytes.take(13).sum() and 0xff, bytes[13])
                    assertArrayEquals(saved, original)
                    for (index in original.indices) {
                        val bit = (index - 6) / 2
                        val changedByte = index >= 6 && index % 2 == 0 && bit / 8 in listOf(7, 13)
                        if (!changedByte) assertEquals("Pulse $index", original[index], restored[index])
                    }
                }
            }
        }
    }

    @Test fun cancellationPreservesNativeFrame() {
        val original = SkyworthTimer670Fixture.frame(0)
        val saved = original.copyOf()
        assertSame(original, SkyworthTimer670.restoreHours(original, 0))
        assertArrayEquals(saved, original)
    }

    @Test fun outOfRangeDurationsAreRejected() {
        for (minutes in listOf(-1, 1441)) {
            assertThrows(IllegalArgumentException::class.java) {
                SkyworthTimer670.restoreHours(SkyworthTimer670Fixture.frame(0), minutes)
            }
        }
    }

    @Test fun invalidChecksumAndMismatchedMinutesAreRejected() {
        val original = SkyworthTimer670Fixture.frame(1439)
        assertThrows(IllegalStateException::class.java) {
            SkyworthTimer670.restoreHours(original, 1440)
        }
        val corrupted = original.copyOf().apply { this[214] = if (this[214] == 554) 1662 else 554 }
        assertThrows(IllegalStateException::class.java) {
            SkyworthTimer670.restoreHours(corrupted, 1439)
        }
    }
}
