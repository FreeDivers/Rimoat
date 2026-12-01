package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/** Read the local motion scheme in composition, then use its springs in interaction callbacks. */
object AppMotion {
    val current: MotionScheme
        @Composable @ReadOnlyComposable get() = MaterialTheme.motionScheme
}

@Composable
fun FadeVisibility(visible: Boolean, content: @Composable () -> Unit) {
    val motion = AppMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.fastEffectsSpec())
    ) { content() }
}

/** Fixed-height content crossfade; variable-height transitions should use [StateSwap]. */
@Composable
fun <T> StateFade(target: T, modifier: Modifier = Modifier, contentKey: (T) -> Any? = { it }, content: @Composable (T) -> Unit) {
    val motion = AppMotion.current
    AnimatedContent(target, modifier, transitionSpec = {
        (fadeIn(motion.defaultEffectsSpec()) togetherWith
            fadeOut(motion.fastEffectsSpec())).using(null)
    }, contentKey = contentKey, label = "StateChange") { content(it) }
}

/** Variable-height content transition with theme spatial sizing so container bounds never snap. */
@Composable
fun <T> StateSwap(
    target: T,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any? = { it },
    content: @Composable (T) -> Unit
) {
    val motion = AppMotion.current
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(motion.defaultEffectsSpec()) togetherWith
                fadeOut(motion.fastEffectsSpec()))
                .using(SizeTransform { _, _ -> motion.defaultSpatialSpec() })
        },
        contentKey = contentKey,
        label = "StateSwap"
    ) { content(it) }
}

/** Smoothly expand and collapse inline notices while retaining the last non-null value on exit. */
@Composable
fun <T : Any> InlineNotice(
    value: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit
) {
    var lastValue by remember { mutableStateOf(value) }
    if (value != null) {
        lastValue = value
    }
    ExpandSection(visible = value != null, modifier = modifier) {
        lastValue?.let { content(it) }
    }
}

/** Popup host driven by a transition state so exit scale and fade finish before window removal. */
@Composable
fun <T : Any> MotionPopup(
    value: T?,
    alignment: Alignment = Alignment.TopStart,
    offset: IntOffset = IntOffset.Zero,
    onDismissRequest: (() -> Unit)? = null,
    properties: PopupProperties = PopupProperties(),
    content: @Composable (T) -> Unit
) {
    val motion = AppMotion.current
    val inspectionMode = LocalInspectionMode.current
    var lastValue by remember { mutableStateOf(value) }
    if (value != null) {
        lastValue = value
    }
    val visibleState = remember { MutableTransitionState(inspectionMode && value != null) }
    visibleState.targetState = value != null
    val activeValue = lastValue
    if (activeValue != null && (visibleState.currentState || visibleState.targetState || !visibleState.isIdle)) {
        Popup(
            alignment = alignment,
            offset = offset,
            onDismissRequest = onDismissRequest,
            properties = properties
        ) {
            val transition = rememberTransition(visibleState, label = "MotionPopup")
            val scale by transition.animateFloat(
                transitionSpec = { motion.fastSpatialSpec() },
                label = "MotionPopupScale"
            ) { shown -> if (shown) 1f else 0.9f }
            val alpha by transition.animateFloat(
                transitionSpec = { motion.fastEffectsSpec() },
                label = "MotionPopupAlpha"
            ) { shown -> if (shown) 1f else 0f }
            SoundEffectOnInteraction(enabled = false) {
                Box(
                    Modifier.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    }
                ) {
                    content(activeValue)
                }
            }
        }
    }
}

@Composable
fun Modifier.animateLayoutChange(): Modifier =
    animateContentSize(AppMotion.current.defaultSpatialSpec())
