package org.qinyan.rimoat.data

import org.qinyan.rimoat.hardware.IrSignal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Scale-normalized pulse envelope used for fast offline IR signal similarity matching. */
internal class NormalizedPulseEnvelope(
    val pulses: IntArray,
    val frequencyHz: Int,
    val totalDurationUs: Long,
    val mean: Double,
    val leaderRatio: Float
) {
    val size: Int get() = pulses.size

    companion object {
        fun fromPulses(pulses: IntArray, frequencyHz: Int): NormalizedPulseEnvelope? {
            if (pulses.size < 4) return null
            var sum = 0L
            for (value in pulses) {
                if (value <= 0) return null
                sum += value
            }
            if (sum <= 0L) return null
            val mean = sum.toDouble() / pulses.size
            val leaderRatio = pulses[0].toFloat() / pulses[1].toFloat()
            return NormalizedPulseEnvelope(
                pulses = pulses,
                frequencyHz = frequencyHz,
                totalDurationUs = sum,
                mean = mean,
                leaderRatio = leaderRatio
            )
        }
    }
}

/**
 * Offline pulse-envelope normalizer and pulse-width ratio tolerance matcher for identifying
 * catalog remotes and AC protocols from captured raw IR frames.
 */
internal object IrSignalEnvelopeMatcher {
    private const val TRAILING_GAP_US = 10_000
    private const val INTER_FRAME_GAP_US = 15_000
    private const val MIN_DURATION_RATIO = 0.72
    private const val MIN_LEADER_PULSE_RATIO = 0.70f
    private const val MIN_LEADER_PAIR_RATIO = 0.75f
    private const val MIN_PULSE_NORM_RATIO = 0.72f
    private const val MAX_RAW_RELATIVE_ERROR = 0.28f
    private const val SHORT_PULSE_JITTER_US = 120
    private const val MAX_MISMATCH_FRACTION = 0.06f
    private const val MAX_MISMATCH_CAP = 4
    private const val MIN_MEAN_SIMILARITY = 0.80f
    const val MIN_MATCH_SCORE = 0.80f

    /**
     * Extracts candidate single-frame envelopes from a captured [IrSignal.Raw]:
     * strips a trailing idle gap when present and also extracts the leading frame before any
     * long inter-frame repeat gap so multi-repeat captures match single-frame catalog entries.
     */
    fun extractQueryEnvelopes(signal: IrSignal.Raw): List<NormalizedPulseEnvelope> {
        val cleaned = IntArray(signal.patternMicros.size)
        var count = 0
        for (raw in signal.patternMicros) {
            if (raw == 0 || raw == Int.MIN_VALUE) continue
            cleaned[count++] = abs(raw)
        }
        if (count < 4) return emptyList()
        val positive = if (count == cleaned.size) cleaned else cleaned.copyOf(count)

        val candidates = ArrayList<IntArray>(3)
        // 1. Trimmed trailing idle space (e.g. 68-pulse capture ending in a long space -> 67 pulses).
        val trimmed = if (positive.size >= 5 && positive.size % 2 == 0 && positive.last() >= TRAILING_GAP_US) {
            positive.copyOf(positive.size - 1)
        } else {
            positive
        }
        candidates += trimmed
        if (trimmed.size != positive.size) {
            candidates += positive
        }
        // 2. First burst before a long inter-frame gap (common when receivers capture repeats).
        var splitIndex = -1
        for (i in 5 until trimmed.size step 2) {
            if (trimmed[i] >= INTER_FRAME_GAP_US) {
                splitIndex = i
                break
            }
        }
        if (splitIndex >= 4) {
            candidates += trimmed.copyOf(splitIndex)
        }
        return candidates.mapNotNull { NormalizedPulseEnvelope.fromPulses(it, signal.frequencyHz) }
    }

    /** Parses a catalog CSV pulse string into a [NormalizedPulseEnvelope]. */
    fun parseCatalogCsv(pulsesCsv: String, frequencyHz: Int): NormalizedPulseEnvelope? {
        val parts = pulsesCsv.split(',')
        if (parts.size < 4) return null
        val buffer = IntArray(parts.size)
        var count = 0
        for (token in parts) {
            val parsed = token.trim().toIntOrNull() ?: continue
            if (parsed == 0 || parsed == Int.MIN_VALUE) continue
            buffer[count++] = abs(parsed)
        }
        if (count < 4) return null
        val pulses = if (count == buffer.size) buffer else buffer.copyOf(count)
        return NormalizedPulseEnvelope.fromPulses(pulses, frequencyHz)
    }

    /** Scores the best similarity across [queries] against [candidate], returning `0f` when below threshold. */
    fun bestScore(queries: List<NormalizedPulseEnvelope>, candidate: NormalizedPulseEnvelope): Float {
        var best = 0f
        for (query in queries) {
            val score = scoreMatch(query, candidate)
            if (score > best) best = score
        }
        return best
    }

    /**
     * Compares two normalized pulse envelopes using length proximity, leader ratio check,
     * total duration ratio, and pulse-by-pulse normalized width tolerance.
     */
    fun scoreMatch(query: NormalizedPulseEnvelope, candidate: NormalizedPulseEnvelope): Float {
        val lengthDiff = abs(query.size - candidate.size)
        if (lengthDiff > 1) return 0f

        val minDur = min(query.totalDurationUs, candidate.totalDurationUs).toDouble()
        val maxDur = max(query.totalDurationUs, candidate.totalDurationUs).toDouble()
        if (minDur / maxDur < MIN_DURATION_RATIO) return 0f

        val commonLen = min(query.size, candidate.size)
        if (commonLen < 4) return 0f

        val qPulses = query.pulses
        val cPulses = candidate.pulses
        val lead0 = min(qPulses[0], cPulses[0]).toFloat() / max(qPulses[0], cPulses[0]).toFloat()
        val lead1 = min(qPulses[1], cPulses[1]).toFloat() / max(qPulses[1], cPulses[1]).toFloat()
        if (lead0 < MIN_LEADER_PULSE_RATIO || lead1 < MIN_LEADER_PULSE_RATIO) return 0f

        val minLeaderRatio = min(query.leaderRatio, candidate.leaderRatio)
        val maxLeaderRatio = max(query.leaderRatio, candidate.leaderRatio)
        if (maxLeaderRatio <= 0f || minLeaderRatio / maxLeaderRatio < MIN_LEADER_PAIR_RATIO) return 0f

        // Keep the division and Float rounding identical while avoiding a second array per catalog signal.
        val qMean = query.mean
        val cMean = candidate.mean
        val maxMismatches = min(MAX_MISMATCH_CAP, (commonLen * MAX_MISMATCH_FRACTION).toInt())
        var mismatches = 0
        var sumNormRatio = 0.0

        for (i in 0 until commonLen) {
            val a = (qPulses[i] / qMean).toFloat()
            val b = (cPulses[i] / cMean).toFloat()
            val maxNorm = max(a, b)
            val normRatio = if (maxNorm > 0f) min(a, b) / maxNorm else 0f
            val rawDiff = abs(qPulses[i] - cPulses[i])
            val rawMax = max(qPulses[i], cPulses[i])
            val withinTolerance = normRatio >= MIN_PULSE_NORM_RATIO ||
                rawDiff <= SHORT_PULSE_JITTER_US ||
                (rawMax > 0 && rawDiff.toFloat() / rawMax.toFloat() <= MAX_RAW_RELATIVE_ERROR)
            if (!withinTolerance) {
                mismatches++
                if (mismatches > maxMismatches) return 0f
            }
            sumNormRatio += normRatio
        }

        val meanSimilarity = (sumNormRatio / commonLen).toFloat()
        if (meanSimilarity < MIN_MEAN_SIMILARITY) return 0f

        val matchFraction = (commonLen - mismatches).toFloat() / commonLen.toFloat()
        var score = 0.55f * meanSimilarity + 0.45f * matchFraction - 0.03f * mismatches
        if (lengthDiff > 0) score -= 0.02f
        if (query.frequencyHz > 0 && candidate.frequencyHz > 0) {
            val freqRatio = min(query.frequencyHz, candidate.frequencyHz).toFloat() /
                max(query.frequencyHz, candidate.frequencyHz).toFloat()
            if (freqRatio < 0.90f) score -= 0.03f
        }
        return if (score >= MIN_MATCH_SCORE) score.coerceIn(0f, 1f) else 0f
    }
}
