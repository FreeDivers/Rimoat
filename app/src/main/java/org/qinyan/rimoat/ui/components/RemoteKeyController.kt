package org.qinyan.rimoat.ui.components

import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.rememberPressHaptic

internal class RemoteKeyController(
    val hapticModifier: Modifier,
    val click: () -> Unit,
    val semanticsClick: () -> Boolean,
    val diagnose: () -> Boolean,
    val showReason: () -> Boolean,
    val selectState: () -> Boolean,
    val accessibleRepeat: () -> Boolean
)

private class RemoteKeyGesture {
    var press: PressInteraction.Press? = null
    var job: Job? = null
    var consumed = false
    val unavailableTaps = ArrayDeque<Long>()

    fun cancel() {
        job?.cancel()
        if (press != null) consumed = true
        unavailableTaps.clear()
    }
}

/** One gesture owns its repeats; leaving the scene never resumes or releases an old command. */
@Composable
internal fun rememberRemoteKeyController(
    interactionSource: MutableInteractionSource,
    enabled: Boolean,
    learning: Boolean,
    onClick: () -> Unit,
    onRepeat: (() -> Unit)? = null,
    onSelectState: (() -> Unit)? = null,
    onUnavailable: (() -> Unit)? = null,
    busy: Boolean = false
): RemoteKeyController {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sceneActive = LocalMotionActive.current
    val latestSceneActive by rememberUpdatedState(sceneActive)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestLearning by rememberUpdatedState(learning)
    val latestBusy by rememberUpdatedState(busy)
    val latestClick by rememberUpdatedState(onClick)
    val latestRepeat by rememberUpdatedState(onRepeat)
    val latestSelect by rememberUpdatedState(onSelectState)
    val latestUnavailable by rememberUpdatedState(onUnavailable)
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val gesture = remember(interactionSource) { RemoteKeyGesture() }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val clickHaptic = rememberPressHaptic(interactionSource, enabled && !busy && sceneActive && resumed, learning)
    val latestClickHaptic by rememberUpdatedState(clickHaptic)
    val longPressTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    val canInteract = { latestSceneActive && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    val canHold = { canInteract() && latestEnabled && !latestLearning && latestRepeat != null }
    val canRepeat = { canHold() && !latestBusy }
    val repeatAction: () -> Unit = {
        HapticHelper.performSelection(haptic, context)
        latestRepeat?.invoke()
    }
    val accessibleRepeat = rememberAccessibleRepeat(enabled && !busy && !learning && sceneActive && resumed,
        onRepeat?.let { repeatAction }, canRepeat)
    LaunchedEffect(busy) { if (busy) accessibleRepeat.cancel() }

    DisposableEffect(lifecycle, gesture, accessibleRepeat) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!resumed) {
                gesture.cancel()
                accessibleRepeat.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            gesture.cancel()
            accessibleRepeat.cancel()
        }
    }
    LaunchedEffect(sceneActive, enabled, learning) {
        gesture.cancel()
        accessibleRepeat.cancel()
    }

    val selectState: () -> Boolean = {
        if (!canInteract() || !latestEnabled || latestBusy || latestLearning || latestSelect == null) false
        else {
            HapticHelper.performSelection(haptic, context)
            latestSelect?.invoke()
            true
        }
    }
    val latestSelectState by rememberUpdatedState(selectState)
    LaunchedEffect(interactionSource, lifecycle) {
        interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    gesture.job?.cancel()
                    gesture.press = interaction
                    gesture.consumed = !canInteract() || latestBusy
                    if (canInteract() && latestEnabled && !latestBusy && !latestLearning) {
                        gesture.job = launch {
                            if (latestSelect != null) {
                                delay(longPressTimeout)
                                if (!gesture.consumed) {
                                    gesture.consumed = true
                                    latestSelectState()
                                }
                            } else if (latestRepeat != null) {
                                delay(450)
                                while (canHold()) {
                                    gesture.consumed = true
                                    if (!latestBusy) repeatAction()
                                    delay(180)
                                }
                            }
                        }
                    }
                }
                is PressInteraction.Release -> if (gesture.press === interaction.press) {
                    gesture.job?.cancel()
                    gesture.press = null
                }
                is PressInteraction.Cancel -> if (gesture.press === interaction.press) {
                    gesture.cancel()
                    gesture.press = null
                }
            }
        }
    }

    fun diagnose(immediate: Boolean): Boolean {
        if (!canInteract() || latestBusy || latestEnabled || latestUnavailable == null) return false
        val taps = gesture.unavailableTaps
        val now = SystemClock.uptimeMillis()
        while (taps.isNotEmpty() && now - taps.first() > 5_000) taps.removeFirst()
        taps.addLast(now)
        if (immediate || taps.size >= 3) {
            taps.clear()
            latestUnavailable?.invoke()
        }
        return true
    }
    val semanticsClick: () -> Boolean = {
        if (!canInteract() || latestBusy) false
        else if (!latestEnabled) diagnose(false)
        else {
            latestClickHaptic()
            latestClick()
            true
        }
    }
    return RemoteKeyController(
        hapticModifier = clickHaptic.modifier,
        click = {
            gesture.job?.cancel()
            if (!gesture.consumed) semanticsClick()
            gesture.consumed = false
        },
        semanticsClick = semanticsClick,
        diagnose = { diagnose(false) },
        showReason = { diagnose(true) },
        selectState = selectState,
        accessibleRepeat = { accessibleRepeat() }
    )
}
