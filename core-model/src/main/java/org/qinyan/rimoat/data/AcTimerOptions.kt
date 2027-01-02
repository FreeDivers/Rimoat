package org.qinyan.rimoat.data

/** Supported timer durations (in minutes) per AC protocol. */
object AcTimerOptions {
    private val minute = (1..1440).toList()
    private val tenMinutes = (10..1440 step 10).toList()
    private val halfHours = (30..1440 step 30).toList()
    private val mixedHours = (30..600 step 30).toList() + (660..1440 step 60).toList()
    private val rules = buildMap {
        listOf(628, 637, 642, 648, 653, 663, 664, 668, 672).forEach { put(it, minute) }
        listOf(636, 643, 644, 649, 651).forEach { put(it, tenMinutes) }
        listOf(184, 185, 501, 639, 646, 652, 659, 669, 674, 675, 676, 677, 678).forEach { put(it, halfHours) }
        listOf(640, 641, 650, 656, 658).forEach { put(it, mixedHours) }
        listOf(634, 635).forEach { put(it, (10..1430 step 10).toList()) }
        put(645, (1..720).toList())
        put(756, (1..720).toList())
        put(647, (60..1380 step 60).toList())
        // Power-on half-hour entries alias whole-hour frames in this protocol.
        put(657, (60..1380 step 60).toList())
        put(660, (60..720 step 60).toList())
        put(757, (60..1440 step 60).toList())
        put(667, (60..1440).toList())
        // Protocol 670 encodes full 0..1440-minute timer schedules in pure Kotlin.
        put(670, minute)
        put(671, (15..1440 step 15).toList())
        put(673, (60..420 step 60).toList())
    }.mapValues { (_, durations) -> listOf(0) + durations }
    private val powerOnOnly = setOf(637, 660, 668, 673, 757)
    // Protocols whose timer command uses a dedicated frame layout that cannot embed timer durations in non-timer frames.
    private val dedicatedTimerCommandProtocols = setOf(670)

    fun forProtocol(protocol: Int, powerOn: Boolean = true): List<Int> = when {
        !powerOn && protocol in powerOnOnly -> emptyList()
        protocol == 657 && !powerOn -> listOf(0) + (30..570 step 30).toList() + (600..1380 step 60).toList()
        else -> rules[protocol].orEmpty()
    }

    fun supports(protocol: Int, settings: AcSettings): Boolean =
        settings.timerMinutes in forProtocol(protocol, settings.powerOn)

    /**
     * Whether [protocol] can embed a positive remaining timer duration inside non-timer full-state
     * frames under [powerOn]. Dedicated timer-command protocols return `false`.
     */
    fun supportsMixedTimerInNonTimerAction(protocol: Int, powerOn: Boolean = true): Boolean =
        protocol !in dedicatedTimerCommandProtocols && forProtocol(protocol, powerOn).any { it > 0 }

    /**
     * Aligns a positive [remainingMinutes] value to the nearest supported non-zero timer duration
     * for [protocol] under [powerOn], or returns `null` when non-zero timers are unsupported.
     */
    fun nearestPositiveOption(protocol: Int, remainingMinutes: Int, powerOn: Boolean = true): Int? {
        if (remainingMinutes <= 0) return null
        val positive = forProtocol(protocol, powerOn).filter { it > 0 }
        if (positive.isEmpty()) return null
        return positive.minWith(
            compareBy<Int> { kotlin.math.abs(it - remainingMinutes) }.thenBy { it }
        )
    }

    /**
     * Returns the aligned non-zero timer duration to carry into a non-timer action for [protocol]
     * under [powerOn], or `null` if the protocol cannot carry timers on non-timer commands.
     */
    fun preservedTimerMinutes(protocol: Int, remainingMinutes: Int, powerOn: Boolean = true): Int? {
        if (!supportsMixedTimerInNonTimerAction(protocol, powerOn)) return null
        return nearestPositiveOption(protocol, remainingMinutes, powerOn)
    }

    /**
     * Protocol-level effect of sending a non-timer command with `timerMinutes = 0` while a timer
     * may be active. Because IR is one-way, hardware cancellation cannot be guaranteed unless a
     * protocol explicitly proves it.
     */
    fun nonTimerActionEffect(
        protocol: Int,
        action: AcAction,
        previousPowerOn: Boolean,
        nextPowerOn: Boolean
    ): AcTimerNonTimerEffect {
        require(action != AcAction.TIMER) { "Timer actions use explicit timer commit transitions" }
        return AcTimerNonTimerEffect.UNCERTAIN
    }
}
