package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R

import org.qinyan.rimoat.ui.theme.Spacing

import androidx.compose.foundation.Canvas
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import java.text.NumberFormat

/**
 * Canvas-based visualization of alternating Mark/Space IR microsecond pulse sequences,
 * accompanied by key metrics: pulse count, total duration, and carrier frequency.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IrWaveformPreview(
    pulses: List<Int>,
    frequencyHz: Int = 38000,
    modifier: Modifier = Modifier,
    barColor: Color = MaterialTheme.colorScheme.primary,
    baselineColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    toggleProtocolBadge: String? = null
) {
    if (pulses.isEmpty()) return

    val totalDurationUs = remember(pulses) { pulses.sumOf { kotlin.math.abs(it.toLong()) }.coerceAtLeast(1L) }
    val durationMs = totalDurationUs / 1000.0

    val waveformDescription = stringResource(R.string.screen_received_waveform)
    val locale = LocalConfiguration.current.locales[0]
    val durationText = remember(locale, durationMs) {
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
            isGroupingUsed = false
        }.format(durationMs)
    }
    val frequencyKhzText = remember(locale, frequencyHz) {
        val khz = frequencyHz / 1000.0
        val isWhole = kotlin.math.abs(khz - kotlin.math.round(khz)) < 0.05
        NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = if (isWhole) 0 else 1
            maximumFractionDigits = if (isWhole) 0 else 1
            isGroupingUsed = false
        }.format(khz)
    }

    val inDialog = LocalExpressiveDialogSurface.current
    val canvasBackground = if (inDialog) {
        ExpressiveSurface.dialogCard
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    Column(modifier.fillMaxWidth().animateContentSize(AppMotion.current.defaultSpatialSpec())) {

            // Canvas drawing Mark / Space pulses
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = MaterialTheme.shapes.large,
                color = canvasBackground
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .semantics { contentDescription = waveformDescription }
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    val widthPx = size.width
                    val heightPx = size.height
                    val baselineY = heightPx * 0.85f
                    val highY = heightPx * 0.15f
                    val pulseHeight = baselineY - highY

                    // Draw baseline
                    drawLine(
                        color = baselineColor,
                        start = Offset(0f, baselineY),
                        end = Offset(widthPx, baselineY),
                        strokeWidth = 1.5f
                    )

                    var currentX = 0f
                    pulses.forEachIndexed { index, pulseUs ->
                        val sliceWidth = (kotlin.math.abs(pulseUs.toLong()).toFloat() / totalDurationUs.toFloat()) * widthPx
                        val isMark = (index % 2 == 0)

                        if (isMark) {
                            val markWidth = sliceWidth.coerceAtLeast(2f)
                            // Draw filled pulse block for Mark (carrier burst)
                            drawRect(
                                color = barColor,
                                topLeft = Offset(currentX, highY),
                                size = Size(markWidth, pulseHeight)
                            )
                        } else {
                            // Space: low level line along the baseline
                            drawLine(
                                // Space is signal data, so retain the same contrast as each mark.
                                color = barColor,
                                start = Offset(currentX, baselineY),
                                end = Offset(currentX + sliceWidth, baselineY),
                                strokeWidth = 1.5f
                            )
                        }
                        currentX += sliceWidth
                    }
                }
            }

            Spacer(modifier = Modifier.height(Spacing.medium))

            // Let the measured waveform carry the accent; metadata stays quiet.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                WaveformMetric(stringResource(R.string.screen_pulse_count, pulses.size))
                WaveformMetric(stringResource(R.string.screen_duration_ms, durationText))
                WaveformMetric(stringResource(R.string.screen_frequency_khz, frequencyKhzText))
                if (!toggleProtocolBadge.isNullOrBlank()) {
                    WaveformMetric(
                        text = toggleProtocolBadge,
                        highlighted = true
                    )
                }
            }
    }
}

@Composable
fun IrWaveformPreview(
    signal: IrSignal.Raw,
    modifier: Modifier = Modifier,
    toggleProtocolBadge: String? = null
) {
    IrWaveformPreview(
        pulses = remember(signal) { signal.patternMicros.toList() },
        frequencyHz = signal.frequencyHz,
        modifier = modifier,
        toggleProtocolBadge = toggleProtocolBadge
    )
}

@Composable
private fun WaveformMetric(
    text: String,
    highlighted: Boolean = false
) {
    val inDialog = LocalExpressiveDialogSurface.current
    Surface(
        shape = CircleShape,
        color = when {
            highlighted -> MaterialTheme.colorScheme.primaryContainer
            inDialog -> ExpressiveSurface.dialogCard
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (highlighted) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
