package org.qinyan.rimoat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.AC_TIMER_MILLIS_PER_MINUTE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettingOrigin
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerDraftPreview
import org.qinyan.rimoat.data.AcTimerNonTimerEffect
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.commitAcTimerRecord
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.forProtocolEncoding
import org.qinyan.rimoat.data.previewAcTimerDraft

class AcTimerStateTest {
    // 2026-11-08T22:00:00Z
    private val sentAt2200Utc = 1_794_175_200_000L
    private val reopenAt2300Utc = sentAt2200Utc + 60L * AC_TIMER_MILLIS_PER_MINUTE
    private val midnight0000Utc = sentAt2200Utc + 120L * AC_TIMER_MILLIS_PER_MINUTE
    private val nextDay0100Utc = reopenAt2300Utc + 120L * AC_TIMER_MILLIS_PER_MINUTE

    @Test
    fun twoHourOffTimerSeparatesOriginalMidnightEtaFrom2300DraftAndPastDueState() {
        val base = AcSettings(powerOn = true, temperature = 25)
        val encoded = base.apply(AcAction.TIMER, 120).forProtocolEncoding(AcAction.TIMER)
        assertEquals(120, encoded.timerMinutes)
        assertEquals(0L, encoded.timerSentAtEpochMs)
        assertEquals(false, encoded.timerTargetPowerOn)

        val committed = commitAcTimerRecord(
            previous = base,
            encoded = encoded,
            protocol = 670,
            action = AcAction.TIMER,
            sentAtEpochMs = sentAt2200Utc
        )
        assertTrue(committed.powerOn)
        assertEquals(120, committed.timerMinutes)
        assertEquals(sentAt2200Utc, committed.timerSentAtEpochMs)
        assertEquals(false, committed.timerTargetPowerOn)
        assertFalse(committed.timerStateUncertain)

        val at2300 = committed.evaluateTimerRecord(reopenAt2300Utc)
        assertTrue(at2300 is AcTimerRecordState.ActiveWithEta)
        at2300 as AcTimerRecordState.ActiveWithEta
        assertEquals(120, at2300.durationMinutes)
        assertEquals(AcTimerDirection.TURN_OFF, at2300.direction)
        assertEquals(sentAt2200Utc, at2300.sentAtEpochMs)
        assertEquals(midnight0000Utc, at2300.estimatedTriggerEpochMs)
        assertEquals(60L * AC_TIMER_MILLIS_PER_MINUTE, at2300.remainingMillis)
        assertTrue(at2300.hasKnownActiveTimer)
        assertFalse(at2300.isPastEstimatedTime)

        val draftAt2300 = previewAcTimerDraft(120, committed.powerOn, reopenAt2300Utc)
        assertTrue(draftAt2300 is AcTimerDraftPreview.Scheduled)
        draftAt2300 as AcTimerDraftPreview.Scheduled
        assertEquals(120, draftAt2300.durationMinutes)
        assertEquals(AcTimerDirection.TURN_OFF, draftAt2300.direction)
        assertEquals(reopenAt2300Utc, draftAt2300.previewBaseEpochMs)
        assertEquals(nextDay0100Utc, draftAt2300.estimatedTriggerEpochMs)
        // Previewing a new draft must not mutate the committed record.
        assertEquals(sentAt2200Utc, committed.timerSentAtEpochMs)

        val oneMilliBefore = committed.evaluateTimerRecord(midnight0000Utc - 1L)
        assertTrue(oneMilliBefore is AcTimerRecordState.ActiveWithEta)
        assertEquals(1L, (oneMilliBefore as AcTimerRecordState.ActiveWithEta).remainingMillis)

        val atExactEta = committed.evaluateTimerRecord(midnight0000Utc)
        assertTrue(atExactEta is AcTimerRecordState.PastEstimatedTime)
        atExactEta as AcTimerRecordState.PastEstimatedTime
        assertEquals(0L, atExactEta.elapsedPastMillis)
        assertEquals(midnight0000Utc, atExactEta.estimatedTriggerEpochMs)
        assertFalse(atExactEta.hasKnownActiveTimer)
        assertTrue(atExactEta.isPastEstimatedTime)

        val fiveMinutesPast = committed.evaluateTimerRecord(midnight0000Utc + 5L * AC_TIMER_MILLIS_PER_MINUTE)
        assertTrue(fiveMinutesPast is AcTimerRecordState.PastEstimatedTime)
        assertEquals(5L * AC_TIMER_MILLIS_PER_MINUTE, (fiveMinutesPast as AcTimerRecordState.PastEstimatedTime).elapsedPastMillis)
        // Passing the estimated time must never assume the AC physically powered off.
        assertTrue(committed.powerOn)
    }

    @Test
    fun fullDayStartupAndShutdownTimersComputeExact24HourEtaWithoutOverflow() {
        for (powerOn in listOf(true, false)) {
            val base = AcSettings(powerOn = powerOn)
            val encoded = base.apply(AcAction.TIMER, 1440).forProtocolEncoding(AcAction.TIMER)
            val committed = commitAcTimerRecord(base, encoded, 670, AcAction.TIMER, sentAt2200Utc)
            assertEquals(powerOn, committed.powerOn)
            assertEquals(1440, committed.timerMinutes)
            assertEquals(!powerOn, committed.timerTargetPowerOn)

            val evaluated = committed.evaluateTimerRecord(sentAt2200Utc + 1L)
            assertTrue(evaluated is AcTimerRecordState.ActiveWithEta)
            evaluated as AcTimerRecordState.ActiveWithEta
            assertEquals(if (powerOn) AcTimerDirection.TURN_OFF else AcTimerDirection.TURN_ON, evaluated.direction)
            assertEquals(sentAt2200Utc + 86_400_000L, evaluated.estimatedTriggerEpochMs)
            assertEquals(86_399_999L, evaluated.remainingMillis)

            val past = committed.evaluateTimerRecord(sentAt2200Utc + 86_400_000L)
            assertTrue(past is AcTimerRecordState.PastEstimatedTime)
            assertEquals(powerOn, committed.powerOn)
        }
    }

    @Test
    fun zeroDurationCancelsTimerAndDraftPreviewReturnsCancel() {
        assertEquals(AcTimerDraftPreview.Cancel, previewAcTimerDraft(0, powerOn = true, nowEpochMs = reopenAt2300Utc))
        assertThrows(IllegalArgumentException::class.java) {
            previewAcTimerDraft(-1, powerOn = true, nowEpochMs = reopenAt2300Utc)
        }
        assertThrows(IllegalArgumentException::class.java) {
            previewAcTimerDraft(1441, powerOn = true, nowEpochMs = reopenAt2300Utc)
        }

        val active = AcSettings(
            powerOn = true,
            timerMinutes = 120,
            timerSentAtEpochMs = sentAt2200Utc,
            timerTargetPowerOn = false
        )
        val encodedCancel = active.apply(AcAction.TIMER, 0).forProtocolEncoding(AcAction.TIMER)
        val cancelled = commitAcTimerRecord(active, encodedCancel, 670, AcAction.TIMER, reopenAt2300Utc)
        assertEquals(0, cancelled.timerMinutes)
        assertEquals(0L, cancelled.timerSentAtEpochMs)
        assertNull(cancelled.timerTargetPowerOn)
        assertFalse(cancelled.timerStateUncertain)
        assertTrue(cancelled.isLegacyState())
        assertEquals(AcTimerRecordState.None, cancelled.evaluateTimerRecord(reopenAt2300Utc))
    }

    @Test
    fun legacyRecordWithoutTimestampDoesNotGuessEta() {
        val legacyOff = AcSettings(powerOn = true, timerMinutes = 120)
        val offState = legacyOff.evaluateTimerRecord(reopenAt2300Utc)
        assertEquals(
            AcTimerRecordState.ActiveUnknownTimestamp(120, AcTimerDirection.TURN_OFF),
            offState
        )
        assertTrue(offState.hasKnownActiveTimer)
        assertEquals(120, offState.recordedDurationMinutes)

        val legacyOn = AcSettings(powerOn = false, timerMinutes = 90)
        assertEquals(
            AcTimerRecordState.ActiveUnknownTimestamp(90, AcTimerDirection.TURN_ON),
            legacyOn.evaluateTimerRecord(reopenAt2300Utc)
        )

        val negativeTimestamp = AcSettings(powerOn = true, timerMinutes = 60, timerSentAtEpochMs = -500L)
        assertEquals(
            AcTimerRecordState.ActiveUnknownTimestamp(60, AcTimerDirection.TURN_OFF),
            negativeTimestamp.evaluateTimerRecord(reopenAt2300Utc)
        )

        val overflowingTimestamp = AcSettings(
            powerOn = true,
            timerMinutes = 60,
            timerSentAtEpochMs = Long.MAX_VALUE - 10_000L
        )
        assertEquals(
            AcTimerRecordState.ActiveUnknownTimestamp(60, AcTimerDirection.TURN_OFF),
            overflowingTimestamp.evaluateTimerRecord(reopenAt2300Utc)
        )

        val zeroWithStaleTimestamp = AcSettings(powerOn = true, timerMinutes = 0, timerSentAtEpochMs = sentAt2200Utc)
        assertEquals(AcTimerRecordState.None, zeroWithStaleTimestamp.evaluateTimerRecord(reopenAt2300Utc))
    }

    @Test
    fun nonTimerCommandNeverImplicitlyExtendsTimerAndMarksUncertaintyUntilExplicitTimerAction() {
        val active = AcSettings(
            powerOn = true,
            temperature = 25,
            timerMinutes = 120,
            timerSentAtEpochMs = sentAt2200Utc,
            timerTargetPowerOn = false
        )
        val encodedTempUp = active.apply(AcAction.TEMP_UP).forProtocolEncoding(AcAction.TEMP_UP)
        assertEquals(26, encodedTempUp.temperature)
        assertEquals(0, encodedTempUp.timerMinutes)
        assertEquals(0, encodedTempUp.nativeState()[10].toInt())
        assertEquals(0L, encodedTempUp.timerSentAtEpochMs)
        assertTrue(encodedTempUp.isLegacyState())

        assertEquals(
            AcTimerNonTimerEffect.UNCERTAIN,
            AcTimerOptions.nonTimerActionEffect(670, AcAction.TEMP_UP, previousPowerOn = true, nextPowerOn = true)
        )

        val afterTempUp = commitAcTimerRecord(
            previous = active,
            encoded = encodedTempUp,
            protocol = 670,
            action = AcAction.TEMP_UP,
            sentAtEpochMs = sentAt2200Utc + 30L * AC_TIMER_MILLIS_PER_MINUTE
        )
        assertEquals(26, afterTempUp.temperature)
        assertEquals(0, afterTempUp.timerMinutes)
        assertEquals(0L, afterTempUp.timerSentAtEpochMs)
        assertEquals(false, afterTempUp.timerTargetPowerOn)
        assertTrue(afterTempUp.timerStateUncertain)
        assertTrue("Uncertain metadata must not block legacy offline state encoding", afterTempUp.isLegacyState())
        assertEquals(0, afterTempUp.nativeState()[10].toInt())
        assertEquals(
            AcTimerRecordState.Uncertain(AcTimerDirection.TURN_OFF),
            afterTempUp.evaluateTimerRecord(reopenAt2300Utc)
        )

        // A second temperature adjustment preserves uncertainty instead of silently clearing it.
        val afterSecondStep = commitAcTimerRecord(
            previous = afterTempUp,
            encoded = afterTempUp.apply(AcAction.TEMP_DOWN).forProtocolEncoding(AcAction.TEMP_DOWN),
            protocol = 670,
            action = AcAction.TEMP_DOWN,
            sentAtEpochMs = reopenAt2300Utc
        )
        assertTrue(afterSecondStep.timerStateUncertain)
        assertEquals(0, afterSecondStep.timerMinutes)
        assertEquals(
            AcTimerRecordState.Uncertain(AcTimerDirection.TURN_OFF),
            afterSecondStep.evaluateTimerRecord(reopenAt2300Utc)
        )

        // An explicit timer cancellation resolves uncertainty cleanly.
        val cleared = commitAcTimerRecord(
            previous = afterSecondStep,
            encoded = afterSecondStep.apply(AcAction.TIMER, 0).forProtocolEncoding(AcAction.TIMER),
            protocol = 670,
            action = AcAction.TIMER,
            sentAtEpochMs = reopenAt2300Utc + AC_TIMER_MILLIS_PER_MINUTE
        )
        assertFalse(cleared.timerStateUncertain)
        assertEquals(AcTimerRecordState.None, cleared.evaluateTimerRecord(reopenAt2300Utc + AC_TIMER_MILLIS_PER_MINUTE))
    }

    @Test
    fun nonTimerCommandAfterPastEstimatedTimeClearsStaleRecordInsteadOfFlaggingUncertain() {
        val active = AcSettings(
            powerOn = true,
            temperature = 25,
            timerMinutes = 120,
            timerSentAtEpochMs = sentAt2200Utc,
            timerTargetPowerOn = false
        )
        val nextMorning = midnight0000Utc + 8L * 60L * AC_TIMER_MILLIS_PER_MINUTE
        val afterMorningCommand = commitAcTimerRecord(
            previous = active,
            encoded = active.apply(AcAction.TEMP_UP).forProtocolEncoding(AcAction.TEMP_UP),
            protocol = 670,
            action = AcAction.TEMP_UP,
            sentAtEpochMs = nextMorning
        )
        assertEquals(0, afterMorningCommand.timerMinutes)
        assertEquals(0L, afterMorningCommand.timerSentAtEpochMs)
        assertNull(afterMorningCommand.timerTargetPowerOn)
        assertFalse(afterMorningCommand.timerStateUncertain)
        assertEquals(AcTimerRecordState.None, afterMorningCommand.evaluateTimerRecord(nextMorning))
    }

    @Test
    fun stateKeyAndNativeStateStayIdenticalRegardlessOfTimerRecordMetadata() {
        val plain = AcSettings(powerOn = true, temperature = 24, mode = org.qinyan.rimoat.data.AcMode.COOL, fanSpeed = org.qinyan.rimoat.data.AcFanSpeed.LOW)
        val uncertain = plain.copy(timerStateUncertain = true, timerTargetPowerOn = false)
        assertEquals(plain.stateKey(AcAction.TEMP_UP), uncertain.stateKey(AcAction.TEMP_UP))
        assertTrue(plain.nativeState().contentEquals(uncertain.nativeState()))
        assertEquals(plain.isLegacyState(), uncertain.isLegacyState())
    }

    @Test
    fun stateKeyNativeStateAndLegacyFlagIgnoreSettingProvenanceMetadata() {
        val plain = AcSettings(
            powerOn = true,
            temperature = 23,
            mode = org.qinyan.rimoat.data.AcMode.COOL,
            fanSpeed = org.qinyan.rimoat.data.AcFanSpeed.HIGH
        )
        val realSent = plain.copy(
            settingOrigin = AcSettingOrigin.REAL_SEND,
            lastRealSentAtEpochMs = sentAt2200Utc
        )
        val locallyCalibrated = plain.copy(
            settingOrigin = AcSettingOrigin.LOCAL_CALIBRATION,
            calibratedAtEpochMs = reopenAt2300Utc
        )
        for (variant in listOf(realSent, locallyCalibrated)) {
            assertEquals(plain.stateKey(AcAction.POWER_ON), variant.stateKey(AcAction.POWER_ON))
            assertEquals(plain.stateKey(AcAction.TEMP_UP), variant.stateKey(AcAction.TEMP_UP))
            assertTrue(plain.nativeState().contentEquals(variant.nativeState()))
            assertEquals(plain.isLegacyState(), variant.isLegacyState())
            assertTrue(plain.hasSameControlValuesAs(variant))
            val encoded = variant.forProtocolEncoding(AcAction.TEMP_UP)
            assertEquals(AcSettingOrigin.DEFAULT, encoded.settingOrigin)
            assertEquals(0L, encoded.lastRealSentAtEpochMs)
            assertEquals(0L, encoded.calibratedAtEpochMs)
        }
        assertFalse(plain.hasSameControlValuesAs(plain.copy(temperature = 24)))
    }
}
