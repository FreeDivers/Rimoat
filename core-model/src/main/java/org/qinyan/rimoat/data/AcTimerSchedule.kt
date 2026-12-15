package org.qinyan.rimoat.data

const val AC_TIMER_MILLIS_PER_MINUTE: Long = 60_000L

/** Target power direction of a scheduled AC timer. */
enum class AcTimerDirection {
    TURN_OFF,
    TURN_ON;

    val targetPowerOn: Boolean
        get() = this == TURN_ON

    companion object {
        fun fromTargetPowerOn(targetPowerOn: Boolean): AcTimerDirection =
            if (targetPowerOn) TURN_ON else TURN_OFF

        fun forCurrentPower(powerOn: Boolean): AcTimerDirection =
            if (powerOn) TURN_OFF else TURN_ON
    }
}

/** Documented effect of a non-timer command on a previously recorded AC timer. */
enum class AcTimerNonTimerEffect {
    CLEARS_TIMER,
    UNCERTAIN
}

/**
 * Side-effect-free evaluation of the committed timer record in [AcSettings] at a given wall-clock
 * instant. Shared by the control panel, bottom sheet, widgets, and data tests.
 */
sealed interface AcTimerRecordState {
    val hasKnownActiveTimer: Boolean
        get() = this is ActiveWithEta || this is ActiveUnknownTimestamp

    val isPastEstimatedTime: Boolean
        get() = this is PastEstimatedTime

    val isUncertain: Boolean
        get() = this is Uncertain

    val recordedDurationMinutes: Int?
        get() = when (this) {
            is ActiveWithEta -> durationMinutes
            is PastEstimatedTime -> durationMinutes
            is ActiveUnknownTimestamp -> durationMinutes
            None, is Uncertain -> null
        }

    val recordedDirection: AcTimerDirection?
        get() = when (this) {
            is ActiveWithEta -> direction
            is PastEstimatedTime -> direction
            is ActiveUnknownTimestamp -> direction
            is Uncertain -> lastKnownDirection
            None -> null
        }

    /** No active timer is recorded and no post-timer uncertainty is flagged. */
    data object None : AcTimerRecordState

    /**
     * Another IR command was sent after a timer without protocol proof of whether the appliance
     * kept or cancelled the previously scheduled timer.
     */
    data class Uncertain(
        val lastKnownDirection: AcTimerDirection? = null
    ) : AcTimerRecordState

    /**
     * A positive timer duration is stored without a reliable send timestamp (such as legacy saved
     * profiles or older backups). Callers must display only the known duration and direction and
     * must never fabricate an estimated trigger time.
     */
    data class ActiveUnknownTimestamp(
        val durationMinutes: Int,
        val direction: AcTimerDirection
    ) : AcTimerRecordState

    /**
     * A timer was sent at [sentAtEpochMs] and [nowEpochMs] is strictly before
     * [estimatedTriggerEpochMs].
     */
    data class ActiveWithEta(
        val durationMinutes: Int,
        val direction: AcTimerDirection,
        val sentAtEpochMs: Long,
        val estimatedTriggerEpochMs: Long,
        val remainingMillis: Long
    ) : AcTimerRecordState

    /**
     * A timer was sent at [sentAtEpochMs] and [nowEpochMs] has reached or passed
     * [estimatedTriggerEpochMs]. Because IR is one-way, this does not assert that the appliance
     * actually changed power state.
     */
    data class PastEstimatedTime(
        val durationMinutes: Int,
        val direction: AcTimerDirection,
        val sentAtEpochMs: Long,
        val estimatedTriggerEpochMs: Long,
        val elapsedPastMillis: Long
    ) : AcTimerRecordState
}

/** Uncommitted draft preview computed from the current clock while editing a timer. */
sealed interface AcTimerDraftPreview {
    data object Cancel : AcTimerDraftPreview

    data class Scheduled(
        val durationMinutes: Int,
        val direction: AcTimerDirection,
        val previewBaseEpochMs: Long,
        val estimatedTriggerEpochMs: Long
    ) : AcTimerDraftPreview
}

/** Evaluates the committed timer record at [nowEpochMs] without emitting any IR signal. */
fun AcSettings.evaluateTimerRecord(nowEpochMs: Long): AcTimerRecordState {
    if (timerStateUncertain) {
        return AcTimerRecordState.Uncertain(
            lastKnownDirection = timerTargetPowerOn?.let(AcTimerDirection::fromTargetPowerOn)
        )
    }
    if (timerMinutes !in 1..1440) return AcTimerRecordState.None
    val direction = timerTargetPowerOn?.let(AcTimerDirection::fromTargetPowerOn)
        ?: AcTimerDirection.forCurrentPower(powerOn)
    val durationMillis = timerMinutes.toLong() * AC_TIMER_MILLIS_PER_MINUTE
    if (timerSentAtEpochMs <= 0L || timerSentAtEpochMs > Long.MAX_VALUE - durationMillis) {
        return AcTimerRecordState.ActiveUnknownTimestamp(
            durationMinutes = timerMinutes,
            direction = direction
        )
    }
    val estimatedTriggerEpochMs = timerSentAtEpochMs + durationMillis
    return if (nowEpochMs < estimatedTriggerEpochMs) {
        AcTimerRecordState.ActiveWithEta(
            durationMinutes = timerMinutes,
            direction = direction,
            sentAtEpochMs = timerSentAtEpochMs,
            estimatedTriggerEpochMs = estimatedTriggerEpochMs,
            remainingMillis = (estimatedTriggerEpochMs - nowEpochMs).coerceAtLeast(0L)
        )
    } else {
        AcTimerRecordState.PastEstimatedTime(
            durationMinutes = timerMinutes,
            direction = direction,
            sentAtEpochMs = timerSentAtEpochMs,
            estimatedTriggerEpochMs = estimatedTriggerEpochMs,
            elapsedPastMillis = (nowEpochMs - estimatedTriggerEpochMs).coerceAtLeast(0L)
        )
    }
}

/** Computes a live draft preview relative to [nowEpochMs] without modifying committed state. */
fun previewAcTimerDraft(
    draftMinutes: Int,
    powerOn: Boolean,
    nowEpochMs: Long
): AcTimerDraftPreview {
    require(draftMinutes in 0..1440) { "Draft timer minutes must be in 0..1440" }
    if (draftMinutes == 0) return AcTimerDraftPreview.Cancel
    val durationMillis = draftMinutes.toLong() * AC_TIMER_MILLIS_PER_MINUTE
    return AcTimerDraftPreview.Scheduled(
        durationMinutes = draftMinutes,
        direction = AcTimerDirection.forCurrentPower(powerOn),
        previewBaseEpochMs = nowEpochMs,
        estimatedTriggerEpochMs = nowEpochMs + durationMillis
    )
}

/**
 * Strips UI/record-only timer and provenance metadata before protocol encoding and enforces
 * `timerMinutes = 0` on non-timer actions so no protocol frame can implicitly extend a previous timer.
 */
fun AcSettings.forProtocolEncoding(action: AcAction): AcSettings =
    if (action == AcAction.TIMER) {
        copy(
            timerSentAtEpochMs = 0L,
            timerTargetPowerOn = if (timerMinutes > 0) !powerOn else null,
            timerStateUncertain = false,
            settingOrigin = AcSettingOrigin.DEFAULT,
            lastRealSentAtEpochMs = 0L,
            calibratedAtEpochMs = 0L
        )
    } else {
        copy(
            timerMinutes = 0,
            timerSentAtEpochMs = 0L,
            timerTargetPowerOn = null,
            timerStateUncertain = false,
            settingOrigin = AcSettingOrigin.DEFAULT,
            lastRealSentAtEpochMs = 0L,
            calibratedAtEpochMs = 0L
        )
    }

/**
 * Computes the committed [AcSettings] after a command succeeds at [sentAtEpochMs].
 *
 * Only successful timer commands update [AcSettings.timerSentAtEpochMs] and
 * [AcSettings.timerTargetPowerOn]. Non-timer commands always keep `timerMinutes = 0` (preventing
 * implicit extension) and mark [AcSettings.timerStateUncertain] when an unelapsed or unknown-time
 * timer was active and the protocol does not prove cancellation.
 */
fun commitAcTimerRecord(
    previous: AcSettings,
    encoded: AcSettings,
    protocol: Int,
    action: AcAction,
    sentAtEpochMs: Long
): AcSettings {
    if (action == AcAction.TIMER) {
        return if (encoded.timerMinutes > 0) {
            val validSentAt = sentAtEpochMs.takeIf { it > 0L } ?: 0L
            encoded.copy(
                timerSentAtEpochMs = validSentAt,
                timerTargetPowerOn = !encoded.powerOn,
                timerStateUncertain = false
            )
        } else {
            encoded.copy(
                timerMinutes = 0,
                timerSentAtEpochMs = 0L,
                timerTargetPowerOn = null,
                timerStateUncertain = false
            )
        }
    }

    val cleared = encoded.copy(
        timerMinutes = 0,
        timerSentAtEpochMs = 0L,
        timerTargetPowerOn = null,
        timerStateUncertain = false
    )
    return when (val priorRecord = previous.evaluateTimerRecord(sentAtEpochMs)) {
        AcTimerRecordState.None,
        is AcTimerRecordState.PastEstimatedTime -> cleared
        is AcTimerRecordState.Uncertain -> cleared.copy(
            timerTargetPowerOn = priorRecord.lastKnownDirection?.targetPowerOn,
            timerStateUncertain = true
        )
        is AcTimerRecordState.ActiveWithEta,
        is AcTimerRecordState.ActiveUnknownTimestamp -> {
            val priorDirection = priorRecord.recordedDirection
            when (AcTimerOptions.nonTimerActionEffect(protocol, action, previous.powerOn, encoded.powerOn)) {
                AcTimerNonTimerEffect.CLEARS_TIMER -> cleared
                AcTimerNonTimerEffect.UNCERTAIN -> cleared.copy(
                    timerTargetPowerOn = priorDirection?.targetPowerOn,
                    timerStateUncertain = true
                )
            }
        }
    }
}
