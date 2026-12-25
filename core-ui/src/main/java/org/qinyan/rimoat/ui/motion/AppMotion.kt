package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

/** Read the local motion scheme in composition, then use its springs in interaction callbacks. */
object AppMotion {
    val current: MotionScheme
        @Composable @ReadOnlyComposable get() = MaterialTheme.motionScheme

    fun <T> pageSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 1000f)
    fun <T> pageRevertSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 1400f)
    fun <T> layoutSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 700f)
    fun <T> compactLayoutSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 1400f)
    fun layoutSizeSpatialSpec() = spring(
        dampingRatio = 1.0f,
        stiffness = 700f,
        visibilityThreshold = IntSize.VisibilityThreshold
    )
    fun compactLayoutSizeSpatialSpec() = spring(
        dampingRatio = 1.0f,
        stiffness = 1400f,
        visibilityThreshold = IntSize.VisibilityThreshold
    )
    fun <T> highlightEffectsSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 350f)

    /**
     * Critically damped motion scheme for text fields so Material 3's internal floating-label
     * progress (`FastSpatial`) converges smoothly with zero overshoot or height jitter.
     */
    @Composable
    fun textFieldMotionScheme(): MotionScheme {
        val base = MaterialTheme.motionScheme
        return remember(base) {
            object : MotionScheme {
                override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = layoutSpatialSpec()
                override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = compactLayoutSpatialSpec()
                override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = pageSpatialSpec()
                override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = base.defaultEffectsSpec()
                override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = base.fastEffectsSpec()
                override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = base.slowEffectsSpec()
            }
        }
    }

    /**
     * Critically damped motion scheme for Material 3 `DropdownMenuPopup` hosts so menu open/close
     * scaling (`FastSpatial`) settles crisply without expressive bounce overshoot.
     */
    @Composable
    fun menuPopupMotionScheme(): MotionScheme {
        val base = MaterialTheme.motionScheme
        return remember(base) {
            object : MotionScheme {
                override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = base.defaultSpatialSpec()
                override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = menuEnterSpatialSpec()
                override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = base.slowSpatialSpec()
                override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = base.defaultEffectsSpec()
                override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = base.fastEffectsSpec()
                override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = base.slowEffectsSpec()
            }
        }
    }

    fun <T> menuEnterSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 1000f)
    internal fun <T> cardReturnSpatialSpec() = spring<T>(dampingRatio = 0.85f, stiffness = 700f)
    internal fun <T> dialogEnterSpatialSpec() = spring<T>(dampingRatio = 1.0f, stiffness = 1000f)
    fun cardFlightSpatialSpec() = spring<Float>(dampingRatio = 0.9f, stiffness = 450f)
    fun panelTileDragSpatialSpec() = spring<Float>(dampingRatio = 0.8f, stiffness = 800f)
}

@Composable
fun FadeVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enterSpec: FiniteAnimationSpec<Float> = AppMotion.current.defaultEffectsSpec(),
    exitSpec: FiniteAnimationSpec<Float> = AppMotion.current.fastEffectsSpec(),
    content: @Composable () -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(enterSpec),
        exit = fadeOut(exitSpec)
    ) { content() }
}

/** Fixed-height crossfade. Use fast effects for small elements and slow effects for full pages. */
@Composable
fun <T> StateFade(
    target: T,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any? = { it },
    enterSpec: FiniteAnimationSpec<Float> = AppMotion.current.defaultEffectsSpec(),
    exitSpec: FiniteAnimationSpec<Float> = enterSpec,
    content: @Composable (T) -> Unit
) {
    AnimatedContent(target, modifier, transitionSpec = {
        (fadeIn(enterSpec) togetherWith fadeOut(exitSpec)).using(null)
    }, contentKey = contentKey, label = "StateChange") { content(it) }
}

/** Animate size while fading between states. A direct handoff keeps incoming content readable. */
@Composable
fun <T> StateSwap(
    target: T,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any? = { it },
    enterSpec: FiniteAnimationSpec<Float> = AppMotion.current.defaultEffectsSpec(),
    exitSpec: FiniteAnimationSpec<Float> = enterSpec,
    crossfade: Boolean = true,
    compact: Boolean = false,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable (T) -> Unit
) {
    val sizeSpec = if (compact) AppMotion.compactLayoutSizeSpatialSpec() else AppMotion.layoutSizeSpatialSpec()
    if (!crossfade) {
        val activeKey = contentKey(target)
        val inspectionMode = LocalInspectionMode.current
        var initialized by remember { mutableStateOf(false) }
        val alphaAnim = remember(activeKey) {
            Animatable(if (initialized && !inspectionMode) 0.88f else 1f)
        }
        LaunchedEffect(activeKey) {
            initialized = true
            if (alphaAnim.value < 1f) {
                alphaAnim.animateTo(1f, enterSpec)
            }
        }
        Box(
            modifier = modifier
                .animateContentSize(sizeSpec, alignment = contentAlignment)
                .graphicsLayer { alpha = alphaAnim.value },
            contentAlignment = contentAlignment
        ) {
            key(activeKey) {
                content(target)
            }
        }
        return
    }
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        contentAlignment = contentAlignment,
        transitionSpec = {
            (fadeIn(enterSpec) togetherWith fadeOut(exitSpec)).using(SizeTransform { _, _ -> sizeSpec })
        },
        contentKey = contentKey,
        label = "StateSwap"
    ) { state ->
        content(state)
    }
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
    ExpandSection(visible = value != null, modifier = modifier, compact = true) {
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
    val lastValueRef = remember { PopupValueRef(value) }
    val activeValue = value ?: lastValueRef.value
    SideEffect {
        if (value != null) {
            lastValueRef.value = value
        }
    }
    val visibleState = remember { MutableTransitionState(inspectionMode && value != null) }
    visibleState.targetState = value != null
    if (activeValue != null && (visibleState.currentState || visibleState.targetState || !visibleState.isIdle)) {
        Popup(
            alignment = alignment,
            offset = offset,
            onDismissRequest = onDismissRequest,
            properties = properties
        ) {
            SilenceWindowClickSounds()
            val transition = rememberTransition(visibleState, label = "MotionPopup")
            val scale by transition.animateFloat(
                transitionSpec = {
                    AppMotion.compactLayoutSpatialSpec()
                },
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

private class PopupValueRef<T>(var value: T)

fun Modifier.animateLayoutChange(): Modifier =
    animateContentSize(AppMotion.layoutSizeSpatialSpec())
