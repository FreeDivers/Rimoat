package org.qinyan.rimoat.hardware.audio

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppStrings
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Synthesizes 16-bit stereo differential PCM audio signals from infrared pulse patterns.
 *
 * Employs ultrasonic frequency halving (e.g. 19 kHz audio tone for 38 kHz optical carrier)
 * to take advantage of anti-parallel infrared diodes plugged into 3.5mm headphone jacks:
 * - Positive audio half-cycle drives Diode 1 (Forward)
 * - Negative audio half-cycle drives Diode 2 (Reverse)
 * - Result: 2 optical IR pulses per audio sine cycle (Frequency Doubling).
 *
 * Left and Right channels are driven in anti-phase (180° offset) to double the differential
 * output voltage across the LED terminals (2x Vpeak).
 */
object AudioPcmBuilder {
    const val SAMPLE_RATE_HZ: Int = 48000
    const val MIN_SAMPLE_RATE_HZ: Int = 8000
    const val MAX_SAMPLE_RATE_HZ: Int = 192000
    const val MIN_CARRIER_HZ: Int = 20_000
    const val MAX_CARRIER_HZ_AT_48K: Int = 44_000
    const val MAX_HIGH_CARRIER_HZ: Int = 60_000
    const val AMPLITUDE: Double = 32000.0 // Near 16-bit max (32767) for maximum LED driving power
    private const val TWO_PI: Double = 2.0 * Math.PI
    // Audio tone is half the optical carrier; capping optical carrier at 11/12 of sampleRate
    // preserves an 11/12 Nyquist safety margin (44 kHz at 48 kHz, up to 60 kHz at >= 66 kHz).
    private const val NYQUIST_SAFE_NUMERATOR: Long = 11L
    private const val NYQUIST_SAFE_DENOMINATOR: Long = 12L

    /**
     * Returns the maximum optical IR carrier frequency supported at [sampleRate]
     * while preserving a safe margin below Nyquist.
     */
    fun maxCarrierHzForSampleRate(sampleRate: Int = SAMPLE_RATE_HZ): Int {
        if (sampleRate !in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) return 0
        val nyquistSafeMax = ((sampleRate.toLong() * NYQUIST_SAFE_NUMERATOR) / NYQUIST_SAFE_DENOMINATOR).toInt()
        return minOf(MAX_HIGH_CARRIER_HZ, nyquistSafeMax)
    }

    /**
     * Selects the playback sample rate for [carrierHz]: keeps 48 kHz whenever it already covers
     * the carrier, and otherwise selects the lowest supported high sample rate reported by the
     * output device (such as 96 kHz or 192 kHz) that safely accommodates [carrierHz].
     */
    fun selectSampleRate(carrierHz: Int, supportedSampleRates: IntArray = intArrayOf()): Int {
        if (carrierHz <= maxCarrierHzForSampleRate(SAMPLE_RATE_HZ)) {
            return SAMPLE_RATE_HZ
        }
        return supportedSampleRates
            .asSequence()
            .filter { it in SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ }
            .distinct()
            .sorted()
            .firstOrNull { rate -> carrierHz in MIN_CARRIER_HZ..maxCarrierHzForSampleRate(rate) }
            ?: SAMPLE_RATE_HZ
    }

    /**
     * Converts raw microsecond durations to stereo 16-bit interleaved PCM samples.
     * [L0, R0, L1, R1, L2, R2, ...]
     */
    fun buildStereoPcm(
        carrierHz: Int,
        patternMicros: IntArray,
        sampleRate: Int = SAMPLE_RATE_HZ
    ): ShortArray {
        require(sampleRate in MIN_SAMPLE_RATE_HZ..MAX_SAMPLE_RATE_HZ) { AppStrings.get(R.string.msg_sample_rate_invalid) }
        require(patternMicros.isNotEmpty() && patternMicros.size <= 20000 &&
            patternMicros.all { it != 0 && it != Int.MIN_VALUE } &&
            patternMicros.sumOf { kotlin.math.abs(it.toLong()) } < 2_000_000) { AppStrings.get(R.string.msg_audio_pulses_invalid) }
        // The audio path emits half the optical carrier. At 48 kHz a 24 kHz
        // tone is exactly Nyquist and produces an all-zero sine wave, while
        // higher frequencies alias. Higher sample rates (e.g. 96/192 kHz) allow
        // synthesizing 45-60 kHz carriers while preserving the Nyquist safety margin.
        val maxCarrierHz = maxCarrierHzForSampleRate(sampleRate)
        require(maxCarrierHz >= MIN_CARRIER_HZ) { AppStrings.get(R.string.msg_audio_carrier_nyquist) }
        require(carrierHz in MIN_CARRIER_HZ..maxCarrierHz) {
            if (sampleRate == SAMPLE_RATE_HZ) {
                AppStrings.get(R.string.msg_audio_carrier_range, carrierHz.toString())
            } else {
                AppStrings.get(
                    R.string.msg_audio_carrier_range_for_sample_rate,
                    formatKhz(MIN_CARRIER_HZ),
                    formatKhz(maxCarrierHz),
                    formatKhz(sampleRate),
                    carrierHz.toString()
                )
            }
        }
        val toneHz = carrierHz / 2.0
        require(toneHz < sampleRate / 2.0) { AppStrings.get(R.string.msg_audio_carrier_nyquist) }
        val phaseIncrement = (toneHz * TWO_PI) / sampleRate.toDouble()

        // 1. Calculate total audio frames needed
        var totalFrames = 0L
        for (dur in patternMicros) {
            val us = kotlin.math.abs(dur.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val frames = ((us.toDouble() * sampleRate) / 1_000_000.0).roundToInt().coerceAtLeast(0)
            totalFrames += frames
        }

        val totalSamples = (totalFrames * 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val pcm = ShortArray(totalSamples)

        var sampleIndex = 0
        var isMark = true

        for (dur in patternMicros) {
            val us = kotlin.math.abs(dur.toLong()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val frames = ((us.toDouble() * sampleRate) / 1_000_000.0).roundToInt().coerceAtLeast(0)
            if (frames <= 0) {
                isMark = !isMark
                continue
            }

            if (isMark) {
                var phase = 0.0
                for (f in 0 until frames) {
                    if (sampleIndex + 1 >= pcm.size) break
                    val sample = (sin(phase) * AMPLITUDE).toInt().toShort()
                    val antiPhaseSample = (-sample).toInt().toShort()

                    pcm[sampleIndex++] = sample
                    pcm[sampleIndex++] = antiPhaseSample

                    phase += phaseIncrement
                    if (phase >= TWO_PI) {
                        phase -= TWO_PI
                    }
                }
            } else {
                for (f in 0 until frames) {
                    if (sampleIndex + 1 >= pcm.size) break
                    pcm[sampleIndex++] = 0
                    pcm[sampleIndex++] = 0
                }
            }

            isMark = !isMark
        }

        return pcm
    }

    /**
     * Calculates the playback duration in milliseconds for the given PCM sample array.
     */
    fun calculatePlaybackDurationMs(pcmSize: Int, sampleRate: Int = SAMPLE_RATE_HZ): Long {
        val frames = pcmSize / 2 // Stereo
        return ((frames.toDouble() / sampleRate.toDouble()) * 1000.0).toLong().coerceAtLeast(10L)
    }

    private fun formatKhz(frequencyHz: Int): String {
        val whole = frequencyHz / 1000
        val remainder = frequencyHz % 1000
        if (remainder == 0) return whole.toString()
        val frac = remainder.toString().padStart(3, '0').trimEnd('0')
        return "$whole.$frac"
    }
}
