package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Commands produced by the gesture touchpad. Physical directions never mirror in RTL. */
enum class TouchpadAction { UP, DOWN, LEFT, RIGHT, OK, BACK }

/** Signals the touchpad can send, plus the compact rows kept beside it. */
data class TouchpadKeys(
    val actions: Map<TouchpadAction, RemoteButton>,
    val navigation: List<RemoteButton>,
    val volume: List<RemoteButton>
)

internal object TouchpadDefaults {
    val SwipeThreshold: Dp = 36.dp
    const val RepeatDelayMs = 450L
    const val RepeatIntervalMs = 180L
    const val BackPlaceholderId = "back"
    private const val AxisDominance = 1.15f

    /** One dominant axis beyond [threshold]; ambiguous diagonals wait for more movement. */
    fun resolveSwipe(dx: Float, dy: Float, threshold: Float): TouchpadAction? {
        val ax = abs(dx)
        val ay = abs(dy)
        return when {
            ax >= threshold && ax >= ay * AxisDominance -> if (dx > 0) TouchpadAction.RIGHT else TouchpadAction.LEFT
            ay >= threshold && ay >= ax * AxisDominance -> if (dy > 0) TouchpadAction.DOWN else TouchpadAction.UP
            else -> null
        }
    }
}

fun RemoteProfile.supportsTouchpad(): Boolean = touchpadKeys(this) != null

/**
 * Any remote panel with all four cardinal directions (TV, set-top box, IPTV, streaming box,
 * projector, amplifier, DVD, etc.) qualifies when at least one direction carries a signal.
 * [remote] supplies every saved signal; [presentation] decides which quick keys stay visible
 * after panel editing.
 */
fun touchpadKeys(remote: RemoteProfile, presentation: RemoteProfile = remote): TouchpadKeys? {
    val standard = tvStandardButtons(remote)
    val generic = genericDirectionButtons(remote.buttons)
    val directions = DpadDirection.entries.mapNotNull { direction ->
        (standard.dpadButton(direction) ?: generic[direction])?.let { direction to it }
    }.toMap()
    if (!directions.keys.containsAll(DpadDirection.cardinal) || directions.values.none { it.hasSignal }) return null
    val actions = buildMap {
        put(TouchpadAction.UP, directions.getValue(DpadDirection.UP))
        put(TouchpadAction.DOWN, directions.getValue(DpadDirection.DOWN))
        put(TouchpadAction.LEFT, directions.getValue(DpadDirection.LEFT))
        put(TouchpadAction.RIGHT, directions.getValue(DpadDirection.RIGHT))
        directions[DpadDirection.OK]?.let { put(TouchpadAction.OK, it) }
        standard.back?.let { put(TouchpadAction.BACK, it) }
    }
    val visible = tvStandardButtons(presentation)
    return TouchpadKeys(
        actions = actions,
        navigation = listOfNotNull(visible.back, visible.home, visible.menu),
        volume = listOfNotNull(visible.volDown, visible.mute, visible.volUp)
    )
}

private class TouchpadFlashState {
    var action by mutableStateOf<TouchpadAction?>(null)
    var missing by mutableStateOf(false)
    var serial by mutableIntStateOf(0)
    val glow = Animatable(0f)

    fun trigger(action: TouchpadAction, missing: Boolean) {
        this.action = action
        this.missing = missing
        serial++
    }
}

private class TouchpadRepeatHolder {
    var job: Job? = null
    fun cancel() {
        job?.cancel()
        job = null
    }
}

/**
 * Large blind-operation surface: single-finger swipe = one direction step (hold after the swipe
 * to repeat), quick tap = OK, resting finger = nothing, two-finger tap or left swipe = Back.
 */
@Composable
fun RemoteTouchpad(
    keys: TouchpadKeys,
    onSend: (RemoteButton) -> Unit,
    onRepeat: (RemoteButton) -> Unit,
    onUnavailable: (RemoteButton) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestKeys by rememberUpdatedState(keys)
    val latestSend by rememberUpdatedState(onSend)
    val latestRepeat by rememberUpdatedState(onRepeat)
    val latestUnavailable by rememberUpdatedState(onUnavailable)
    val flash = remember { TouchpadFlashState() }
    val repeat = remember { TouchpadRepeatHolder() }
    val unavailableTaps = remember { ArrayDeque<Long>() }

    val labels = mapOf(
        TouchpadAction.UP to stringResource(R.string.control_up),
        TouchpadAction.DOWN to stringResource(R.string.control_down),
        TouchpadAction.LEFT to stringResource(R.string.control_left),
        TouchpadAction.RIGHT to stringResource(R.string.control_right),
        TouchpadAction.OK to stringResource(R.string.control_ok),
        TouchpadAction.BACK to stringResource(R.string.control_back)
    )
    val latestLabels by rememberUpdatedState(labels)

    val canInteract = { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }

    fun placeholder(action: TouchpadAction): RemoteButton = when (action) {
        TouchpadAction.UP -> DpadDirection.UP.placeholderButton(latestLabels.getValue(action))
        TouchpadAction.DOWN -> DpadDirection.DOWN.placeholderButton(latestLabels.getValue(action))
        TouchpadAction.LEFT -> DpadDirection.LEFT.placeholderButton(latestLabels.getValue(action))
        TouchpadAction.RIGHT -> DpadDirection.RIGHT.placeholderButton(latestLabels.getValue(action))
        TouchpadAction.OK -> DpadDirection.OK.placeholderButton(latestLabels.getValue(action))
        TouchpadAction.BACK -> RemoteButton(
            id = TouchpadDefaults.BackPlaceholderId,
            label = latestLabels.getValue(action),
            builtinLabel = ButtonKey.BACK.name,
            key = ButtonKey.BACK
        )
    }

    /** Returns true when a signal was dispatched, false when the key is missing. */
    fun fire(action: TouchpadAction, immediateReason: Boolean = false): Boolean {
        if (!canInteract()) return false
        val button = latestKeys.actions[action]
        if (button != null && button.hasSignal) {
            unavailableTaps.clear()
            when (action) {
                TouchpadAction.UP, TouchpadAction.DOWN, TouchpadAction.LEFT, TouchpadAction.RIGHT ->
                    HapticHelper.performSelection(haptic, context)
                TouchpadAction.OK, TouchpadAction.BACK ->
                    HapticHelper.performRemoteClick(haptic, context)
            }
            latestSend(button)
            flash.trigger(action, missing = false)
            return true
        }
        HapticHelper.performBoundaryReject(haptic, context)
        flash.trigger(action, missing = true)
        val now = SystemClock.uptimeMillis()
        while (unavailableTaps.isNotEmpty() && now - unavailableTaps.first() > 5_000) unavailableTaps.removeFirst()
        unavailableTaps.addLast(now)
        if (immediateReason || unavailableTaps.size >= 3) {
            unavailableTaps.clear()
            latestUnavailable(button ?: placeholder(action))
        }
        return false
    }

    fun repeatStep(action: TouchpadAction): Boolean {
        val button = latestKeys.actions[action]?.takeIf { it.hasSignal } ?: return false
        if (!canInteract()) return false
        HapticHelper.performSelection(haptic, context)
        latestRepeat(button)
        flash.trigger(action, missing = false)
        return true
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) repeat.cancel()
        }
        lifecycle.addObserver(observer)
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) repeat.cancel()
        onDispose {
            lifecycle.removeObserver(observer)
            repeat.cancel()
        }
    }

    val motion = AppMotion.current
    val glowIn = motion.fastEffectsSpec<Float>()
    val glowOut = motion.slowEffectsSpec<Float>()
    LaunchedEffect(flash.serial) {
        if (flash.serial == 0) return@LaunchedEffect
        flash.glow.animateTo(1f, glowIn)
        flash.glow.animateTo(0f, glowOut)
    }

    val areaLabel = stringResource(R.string.control_touchpad_area)
    val colors = MaterialTheme.colorScheme
    val idleTint = colors.onSurfaceVariant.copy(alpha = 0.26f)
    val ringColor = colors.onSurfaceVariant.copy(alpha = 0.18f)
    val accent = if (flash.missing) colors.error else colors.primary

    val backActionButton = keys.actions[TouchpadAction.BACK]

    SoundEffectOnInteraction(enabled = false) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = ExpressiveSurface.card
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag(TOUCHPAD_TEST_TAG)
                    .clearAndSetSemantics {
                        contentDescription = areaLabel
                        onClick(label = labels.getValue(TouchpadAction.OK)) { fire(TouchpadAction.OK); true }
                        customActions = listOf(
                            TouchpadAction.UP, TouchpadAction.DOWN, TouchpadAction.LEFT,
                            TouchpadAction.RIGHT, TouchpadAction.BACK
                        ).map { action ->
                            CustomAccessibilityAction(labels.getValue(action)) { fire(action); true }
                        }
                    }
                    .drawBehind {
                        val strength = flash.glow.value.coerceIn(0f, 1f)
                        val action = flash.action
                        if (strength <= 0f || action == null) return@drawBehind
                        val center = when (action) {
                            TouchpadAction.UP -> Offset(size.width / 2f, 0f)
                            TouchpadAction.DOWN -> Offset(size.width / 2f, size.height)
                            TouchpadAction.LEFT -> Offset(0f, size.height / 2f)
                            TouchpadAction.RIGHT -> Offset(size.width, size.height / 2f)
                            TouchpadAction.OK, TouchpadAction.BACK -> Offset(size.width / 2f, size.height / 2f)
                        }
                        val radius = max(1f, min(size.width, size.height) * 0.62f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(accent.copy(alpha = 0.24f * strength), Color.Transparent),
                                center = center,
                                radius = radius
                            ),
                            radius = radius,
                            center = center
                        )
                    }
                    .pointerInput(Unit) {
                        val threshold = TouchpadDefaults.SwipeThreshold.toPx()
                        val tapSlop = viewConfiguration.touchSlop
                        val longPress = viewConfiguration.longPressTimeoutMillis
                        val pointerScope = this
                        coroutineScope {
                            val jobs = this
                            pointerScope.awaitEachGesture {
                                val first = awaitFirstDown(requireUnconsumed = false)
                                first.consume()
                                val primaryId = first.id
                                val start = first.position
                                val downTime = first.uptimeMillis
                                var fired = false
                                var multi = false
                                var multiStart = Offset.Zero
                                var multiDownTime = 0L
                                var multiMaxTravel = 0f
                                var singleMaxTravel = 0f
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val pressed = event.changes.filter { it.pressed }
                                        if (!fired && !multi && pressed.size >= 2) {
                                            multi = true
                                            multiStart = pressed.centroid()
                                            multiDownTime = pressed.maxOf { it.uptimeMillis }
                                        }
                                        if (multi) {
                                            if (!fired && pressed.size >= 2) {
                                                val delta = pressed.centroid() - multiStart
                                                multiMaxTravel = max(multiMaxTravel, hypot(delta.x, delta.y))
                                                if (TouchpadDefaults.resolveSwipe(delta.x, delta.y, threshold) == TouchpadAction.LEFT) {
                                                    fired = true
                                                    fire(TouchpadAction.BACK)
                                                }
                                            }
                                        } else if (!fired) {
                                            val primary = event.changes.firstOrNull { it.id == primaryId }
                                            if (primary != null && primary.pressed) {
                                                val delta = primary.position - start
                                                singleMaxTravel = max(singleMaxTravel, hypot(delta.x, delta.y))
                                                val direction = TouchpadDefaults.resolveSwipe(delta.x, delta.y, threshold)
                                                if (direction != null) {
                                                    fired = true
                                                    if (fire(direction)) {
                                                        repeat.cancel()
                                                        repeat.job = jobs.launch {
                                                            delay(TouchpadDefaults.RepeatDelayMs)
                                                            while (isActive && repeatStep(direction)) {
                                                                delay(TouchpadDefaults.RepeatIntervalMs)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        if (fired && !multi && event.changes.none { it.id == primaryId && it.pressed }) {
                                            repeat.cancel()
                                        }
                                        event.changes.forEach { it.consume() }
                                        if (pressed.isEmpty()) {
                                            if (!fired) {
                                                val upTime = event.changes.maxOf { it.uptimeMillis }
                                                if (multi) {
                                                    if (multiMaxTravel < tapSlop * 2 && upTime - multiDownTime < longPress) {
                                                        fire(TouchpadAction.BACK)
                                                    }
                                                } else if (singleMaxTravel < tapSlop && upTime - downTime < longPress) {
                                                    fire(TouchpadAction.OK)
                                                }
                                            }
                                            break
                                        }
                                    }
                                } finally {
                                    repeat.cancel()
                                }
                            }
                        }
                    }
            ) {
                val activeAction = flash.action
                val glow = flash.glow.value.coerceIn(0f, 1f)
                fun tintFor(action: TouchpadAction): Color =
                    if (activeAction == action) lerp(idleTint, accent, glow) else idleTint
                TouchpadChevron(Icons.Rounded.KeyboardArrowUp, tintFor(TouchpadAction.UP), Modifier.align(Alignment.TopCenter))
                TouchpadChevron(Icons.Rounded.KeyboardArrowDown, tintFor(TouchpadAction.DOWN), Modifier.align(Alignment.BottomCenter))
                TouchpadChevron(Icons.Rounded.KeyboardArrowLeft, tintFor(TouchpadAction.LEFT), Modifier.align(AbsoluteAlignment.CenterLeft))
                TouchpadChevron(Icons.Rounded.KeyboardArrowRight, tintFor(TouchpadAction.RIGHT), Modifier.align(AbsoluteAlignment.CenterRight))
                val centerGlow = if (activeAction != null) glow else 0f
                val okGlow = if (activeAction == TouchpadAction.OK) glow else 0f
                val centerIcon = when (activeAction) {
                    TouchpadAction.UP -> Icons.Rounded.KeyboardArrowUp
                    TouchpadAction.DOWN -> Icons.Rounded.KeyboardArrowDown
                    TouchpadAction.LEFT -> Icons.Rounded.KeyboardArrowLeft
                    TouchpadAction.RIGHT -> Icons.Rounded.KeyboardArrowRight
                    TouchpadAction.BACK -> Icons.AutoMirrored.Rounded.ArrowBack
                    TouchpadAction.OK, null -> null
                }
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(56.dp)
                        .drawBehind {
                            if (centerGlow > 0f) {
                                drawCircle(accent.copy(alpha = (if (activeAction == TouchpadAction.OK) 0.28f else 0.14f) * centerGlow))
                            }
                            if (okGlow > 0f) {
                                drawCircle(accent.copy(alpha = 0.85f * okGlow), radius = size.minDimension * 0.16f)
                            }
                        }
                        .border(1.5.dp, lerp(ringColor, accent, centerGlow), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (centerIcon != null && centerGlow > 0f) {
                        Icon(
                            centerIcon,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier
                                .size(28.dp)
                                .graphicsLayer {
                                    alpha = centerGlow
                                    val scale = 0.86f + 0.14f * centerGlow
                                    scaleX = scale
                                    scaleY = scale
                                }
                        )
                    }
                }
            }
            if (backActionButton != null) {
                TouchpadBackCornerButton(
                    label = labels.getValue(TouchpadAction.BACK),
                    hasSignal = backActionButton.hasSignal,
                    isFlashing = flash.action == TouchpadAction.BACK,
                    glow = flash.glow.value.coerceIn(0f, 1f),
                    accent = accent,
                    onClick = { fire(TouchpadAction.BACK) },
                    onShowReason = { fire(TouchpadAction.BACK, immediateReason = true) },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(12.dp)
                        .testTag(TOUCHPAD_BACK_TEST_TAG)
                )
            }
        }
    }
    }
}

@Composable
private fun TouchpadBackCornerButton(
    label: String,
    hasSignal: Boolean,
    isFlashing: Boolean,
    glow: Float,
    accent: Color,
    onClick: () -> Unit,
    onShowReason: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val shape = if (hasSignal) {
        rememberExpressiveShape(interactionSource, CircleShape, ExpressiveShapeTokens.KeyPressed40)
    } else {
        CircleShape
    }
    val flashStrength = if (isFlashing) glow else 0f
    val baseContainer = when {
        !hasSignal -> colors.onSurface.copy(alpha = 0.10f)
        ExpressiveSurface.isDark -> colors.surfaceContainerHighest
        else -> colors.surfaceContainerHigh
    }
    val baseContent = if (hasSignal) colors.onSurfaceVariant else colors.onSurface.copy(alpha = 0.38f)
    val containerColor = lerp(baseContainer, accent.copy(alpha = 0.22f), flashStrength)
    val contentColor = lerp(baseContent, accent, flashStrength)
    val borderColor = lerp(
        colors.outlineVariant.copy(alpha = if (hasSignal) 0.45f else 0.22f),
        accent,
        flashStrength
    )
    val unavailableLabel = stringResource(R.string.control_unavailable_action, label)
    val reasonLabel = stringResource(R.string.control_show_reason)
    val currentRipple = LocalRippleConfiguration.current
    CompositionLocalProvider(
        LocalRippleConfiguration provides if (hasSignal) currentRipple else null
    ) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, borderColor),
            interactionSource = interactionSource,
            modifier = modifier
                .size(48.dp)
                .focusProperties { canFocus = hasSignal }
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = label
                    if (hasSignal) {
                        onClick(label = label) { onClick(); true }
                    } else {
                        disabled()
                        onClick(label = unavailableLabel) { onClick(); true }
                        customActions = listOf(
                            CustomAccessibilityAction(reasonLabel) { onShowReason(); true }
                        )
                    }
                }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun TouchpadChevron(icon: ImageVector, tint: Color, modifier: Modifier) {
    Icon(icon, contentDescription = null, tint = tint, modifier = modifier.padding(12.dp).size(32.dp))
}

private fun List<PointerInputChange>.centroid(): Offset {
    var x = 0f
    var y = 0f
    forEach { x += it.position.x; y += it.position.y }
    return Offset(x / size, y / size)
}

@androidx.annotation.VisibleForTesting
const val TOUCHPAD_TEST_TAG = "remote_touchpad"

@androidx.annotation.VisibleForTesting
const val TOUCHPAD_BACK_TEST_TAG = "remote_touchpad_back"
