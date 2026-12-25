package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.motion.AppMotion
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val MAX_ACTIVE_WAVE_PULSES = 6
private const val WAVE_DURATION_MS = 560
private const val CONTINUOUS_WAVE_MIN_PROGRESS = 0.45f
private const val SINGLE_BURST_ICON_VELOCITY = 7.5f
private const val CONTINUOUS_ICON_VELOCITY = 4.5f

private class TransmitWavePulse(
    val id: Long,
    val ringCount: Int
) {
    val progress = Animatable(0f)
}

@Composable
fun HardwareStatusButton(
    transmitterType: TransmitterType,
    isReady: Boolean,
    forceMock: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = stringResource(R.string.control_channel_settings),
    transmitFeedback: TransmitLog? = null,
    onFeedbackFinished: (TransmitLog) -> Unit = {}
) {
    val motion = AppMotion.current
    val pulseScope = rememberCoroutineScope()
    var feedbackActive by remember { mutableStateOf(false) }
    val activePulses = remember { mutableStateListOf<TransmitWavePulse>() }
    var nextPulseId by remember { mutableLongStateOf(0L) }
    val iconScale = remember { Animatable(1f) }
    var iconScaleJob by remember { mutableStateOf<Job?>(null) }
    val latestOnFeedbackFinished by rememberUpdatedState(onFeedbackFinished)

    // Hybrid rhythm: an idle/single send launches a prominent double-ring burst,
    // while sustained continuous sends smoothly pace single radar rings so waves
    // keep flowing without visual clutter and finish naturally after release.
    LaunchedEffect(transmitFeedback) {
        val wasActive = feedbackActive
        val success = transmitFeedback?.isSuccess == true
        feedbackActive = success
        if (success && transmitFeedback != null) {
            val latestProgress = activePulses.lastOrNull()?.progress?.value ?: 1f
            val shouldEmitWave = !wasActive || activePulses.isEmpty() || latestProgress >= CONTINUOUS_WAVE_MIN_PROGRESS
            if (shouldEmitWave) {
                val ringCount = if (!wasActive || activePulses.isEmpty()) 2 else 1
                val pulse = TransmitWavePulse(nextPulseId++, ringCount)
                while (activePulses.size >= MAX_ACTIVE_WAVE_PULSES) {
                    activePulses.removeAt(0)
                }
                activePulses.add(pulse)
                pulseScope.launch {
                    try {
                        pulse.progress.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = WAVE_DURATION_MS, easing = LinearEasing)
                        )
                    } finally {
                        activePulses.remove(pulse)
                    }
                }
            }
            iconScaleJob?.cancel()
            iconScaleJob = pulseScope.launch {
                iconScale.animateTo(
                    targetValue = 1f,
                    animationSpec = motion.fastSpatialSpec(),
                    initialVelocity = if (!wasActive) SINGLE_BURST_ICON_VELOCITY else CONTINUOUS_ICON_VELOCITY
                )
            }
            delay(600)
            feedbackActive = false
            latestOnFeedbackFinished(transmitFeedback)
        }
    }
    val type = if (forceMock) TransmitterType.MOCK else transmitterType
    val channelLabel = stringResource(type.shortLabelRes())
    val label = if (type.isPhysical && !isReady) {
        stringResource(R.string.control_channel_not_ready, channelLabel)
    } else channelLabel
    val feedbackStateText = stringResource(
        if (forceMock || transmitterType == TransmitterType.MOCK) {
            R.string.control_simulated_send
        } else {
            R.string.control_signal_sent
        }
    )
    val activeFeedbackDescription = stringResource(R.string.control_status_feedback, label, feedbackStateText)
    val contentColor = MaterialTheme.colorScheme.onSurfaceVariant

    val isSimulated = type == TransmitterType.MOCK || transmitFeedback?.transmitterType == TransmitterType.MOCK
    val feedbackColor = if (isSimulated) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.primary
    }
    val iconColor by animateColorAsState(
        targetValue = if (feedbackActive) feedbackColor else contentColor,
        animationSpec = if (feedbackActive) motion.fastEffectsSpec() else motion.defaultEffectsSpec(),
        label = "TransmitIconColor"
    )
    // The drawing layer sits outside IconButton's round press clip, so waves can
    // extend to 30dp while the touch target stays 48dp and doesn't move neighbours.
    Box(
        modifier
            .size(48.dp)
            .drawBehind {
                for (i in 0 until activePulses.size) {
                    val pulse = activePulses[i]
                    val progress = pulse.progress.value
                    repeat(pulse.ringCount) { ring ->
                        val start = ring * 0.22f
                        val linearWave = ((progress - start) / (1f - start)).coerceAtLeast(0f)
                        if (linearWave > 0f && linearWave < 1f) {
                            val easedWave = LinearOutSlowInEasing.transform(linearWave)
                            val peakAlpha = if (ring == 0) 0.92f else 0.65f
                            val alpha = ((1f - linearWave) * peakAlpha).coerceIn(0f, 1f)
                            val radius = (9f + 21f * easedWave).dp.toPx()
                            val strokeWidth = (if (ring == 0) 2.8f - 1.5f * easedWave else 2.0f - 1.0f * easedWave).dp.toPx()
                            drawCircle(
                                color = feedbackColor.copy(alpha = alpha),
                                radius = radius,
                                style = Stroke(width = strokeWidth)
                            )
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        ActionIconButton(
            label = contentDescription,
            onClick = onClick,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    stateDescription = if (feedbackActive) activeFeedbackDescription else label
                }
        ) {
            Icon(
                imageVector = Icons.Rounded.SettingsInputAntenna,
                contentDescription = contentDescription,
                tint = iconColor,
                modifier = Modifier
                    .size(24.dp)
                    .graphicsLayer {
                        val scale = iconScale.value
                        scaleX = scale
                        scaleY = scale
                    }
            )
        }
    }
}

@Composable
fun TransmitFeedbackBanner(
    log: TransmitLog?,
    onDismissed: (TransmitLog) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hostState = remember { SnackbarHostState() }
    val latestOnDismissed by rememberUpdatedState(onDismissed)
    // A new result cancels the previous showSnackbar call instead of queueing
    // every repeated press. SnackbarHost owns timeout and accessibility timing.
    LaunchedEffect(log) {
        if (log != null) {
            hostState.showSnackbar(
                message = when {
                    !log.isSuccess -> context.getString(
                        R.string.control_send_failed,
                        context.getString(
                            log.failureReason?.labelRes ?: R.string.control_unknown_error
                        )
                    )
                    log.transmitterType == TransmitterType.MOCK -> context.getString(R.string.control_simulated_send)
                    else -> context.getString(
                        R.string.control_sent_channel,
                        context.getString(log.transmitterType.shortLabelRes())
                    )
                },
                duration = if (log.isSuccess) SnackbarDuration.Short else SnackbarDuration.Long
            )
            latestOnDismissed(log)
        }
    }
    AppSnackbarHost(hostState = hostState, modifier = modifier)
}
