package org.qinyan.rimoat.ui.motion

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveCanvas

/** Previewed and outgoing pages must not register back handlers or perform visible-page effects. */
val LocalMotionActive = compositionLocalOf { true }

enum class MotionTransitionStyle {
    SLIDE,
    CROSSFADE,
    SHARED_AXIS_ENTER
}

private class CarriedPage<T>(
    val page: T,
    val startOffset: Float,
    val endOffset: Float,
    val onTop: Boolean
) {
    fun offset(progress: Float): Float = lerp(startOffset, endOffset, progress)
}

private class Scene<T>(
    val from: T,
    val to: T,
    val back: Boolean,
    val direction: Float,
    val style: MotionTransitionStyle = MotionTransitionStyle.SLIDE,
    private val initialProgress: Float = 0f,
    private val fromOffset: Float? = null,
    private val toOffset: Float? = null,
    val carried: List<CarriedPage<T>> = emptyList()
) {
    val progress = Animatable(initialProgress)
    var reverting = false

    fun offset(outgoing: Boolean): Float {
        if (style == MotionTransitionStyle.CROSSFADE) return 0f
        if (style == MotionTransitionStyle.SHARED_AXIS_ENTER) {
            return if (outgoing) 0f else direction * (1f - progress.value) * SHARED_AXIS_ENTER_OFFSET_FRACTION
        }
        val position = progress.value
        val start = if (outgoing) fromOffset else toOffset
        val offset = pageOffset(position, outgoing, back, direction)
        if (start == null) return offset
        val initialOffset = pageOffset(initialProgress, outgoing, back, direction)
        val remainingCorrection = if (position >= initialProgress) {
            if (initialProgress == 1f) 0f else (1f - position) / (1f - initialProgress)
        } else if (initialProgress > 0f) {
            position / initialProgress
        } else {
            1f
        }
        return offset + lerp(0f, start - initialOffset, remainingCorrection)
    }

    fun offsetFor(key: String, contentKey: (T) -> String): Float? = when (key) {
        contentKey(from) -> offset(outgoing = true)
        contentKey(to) -> offset(outgoing = false)
        else -> carried.firstOrNull { contentKey(it.page) == key }?.offset(progress.value)
    }
}

/**
 * Opaque pages move in graphics layers: progress never invalidates composition or measurement.
 * Retains the outgoing snapshot and keyed scroll/form state, including on a cancelled gesture.
 * Only a completed gesture calls onBack; previews never mutate the navigation or ViewModel.
 */
@Composable
fun <T : Any> MotionContent(
    targetState: T,
    contentKey: (T) -> String,
    isBack: (T, T) -> Boolean,
    modifier: Modifier = Modifier,
    backTarget: T? = null,
    onBack: () -> Unit = {},
    retain: (T) -> Boolean = { false },
    discardSavedStateOnExit: (T) -> Boolean = { false },
    discardSavedStateOnBack: Boolean = true,
    retainedSavedStateKeys: ((T) -> Set<String>)? = null,
    transitionStyle: (T, T) -> MotionTransitionStyle = { _, _ -> MotionTransitionStyle.SLIDE },
    opaqueWhenSettled: Boolean = true,
    content: @Composable (T) -> Unit
) {
    val motion = AppMotion.current
    val active = LocalMotionActive.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val latestTarget by rememberUpdatedState(targetState)
    val latestBack by rememberUpdatedState(backTarget)
    val latestOnBack by rememberUpdatedState(onBack)
    val latestContentKey by rememberUpdatedState(contentKey)
    val latestIsBack by rememberUpdatedState(isBack)
    val latestRetain by rememberUpdatedState(retain)
    val latestDiscardOnExit by rememberUpdatedState(discardSavedStateOnExit)
    val latestDiscardOnBack by rememberUpdatedState(discardSavedStateOnBack)
    val latestRetainedKeys by rememberUpdatedState(retainedSavedStateKeys)
    val savedState = rememberSaveableStateHolder()
    val savedKeys = rememberSaveable(
        saver = listSaver<MutableSet<String>, String>(
            save = { it.toList() },
            restore = { it.toMutableSet() }
        )
    ) { mutableSetOf() }
    var settled by remember { mutableStateOf(targetState) }
    var scene by remember { mutableStateOf<Scene<T>?>(null) }
    var pendingBack by remember { mutableStateOf<Scene<T>?>(null) }
    var retained by remember { mutableStateOf<List<T>>(emptyList()) }
    val targetKey = contentKey(targetState)

    SideEffect {
        if (scene == null && contentKey(settled) == targetKey) settled = targetState
        if (retain(targetState) && retained.none { contentKey(it) == targetKey }) {
            retained = retained + targetState
        }
    }

    LaunchedEffect(targetKey, active) {
        val pending = pendingBack
        if (pending != null && scene === pending && !pending.reverting && contentKey(pending.to) == targetKey) {
            settled = latestTarget
            scene = null
            pendingBack = null
            return@LaunchedEffect
        }
        if (pending != null) pendingBack = null
        val interrupted = scene
        if (!active || (interrupted == null && contentKey(settled) == targetKey)) {
            settled = latestTarget
            scene = null
            return@LaunchedEffect
        }
        val origin = when {
            interrupted == null -> settled
            contentKey(interrupted.to) == targetKey -> interrupted.from
            else -> interrupted.to
        }
        val originKey = contentKey(origin)
        val style = transitionStyle(origin, latestTarget)
        val carriedPages = if (
            interrupted != null &&
            style == MotionTransitionStyle.SLIDE &&
            interrupted.style == MotionTransitionStyle.SLIDE
        ) {
            buildList {
                interrupted.carried.forEach { prior ->
                    val priorKey = contentKey(prior.page)
                    if (priorKey != originKey && priorKey != targetKey) {
                        val currentOffset = prior.offset(interrupted.progress.value)
                        if (abs(currentOffset) < 1f) {
                            add(CarriedPage(prior.page, currentOffset, prior.endOffset, prior.onTop))
                        }
                    }
                }
                val droppedKey = contentKey(interrupted.from)
                if (droppedKey != originKey && droppedKey != targetKey && none { contentKey(it.page) == droppedKey }) {
                    val droppedOffset = interrupted.offset(outgoing = true)
                    if (abs(droppedOffset) < 1f) {
                        val onTop = interrupted.back
                        val endOffset = if (onTop) interrupted.direction else -0.25f * interrupted.direction
                        add(CarriedPage(interrupted.from, droppedOffset, endOffset, onTop))
                    }
                }
            }
        } else {
            emptyList()
        }
        val next = Scene(
            origin, latestTarget, isBack(origin, latestTarget), direction, style = style,
            fromOffset = interrupted?.offsetFor(originKey, contentKey),
            toOffset = interrupted?.offsetFor(targetKey, contentKey),
            carried = carriedPages
        )
        scene = next
        val spec = if (style == MotionTransitionStyle.CROSSFADE) {
            motion.defaultEffectsSpec<Float>()
        } else {
            AppMotion.pageSpatialSpec<Float>()
        }
        next.progress.animateTo(1f, spec)
        if (scene === next) {
            settled = latestTarget
            scene = null
        }
    }

    LaunchedEffect(pendingBack) {
        val pending = pendingBack ?: return@LaunchedEffect
        // Wait two frames so synchronous or flow-collected state updates from onBack() recompose first.
        withFrameNanos { }
        withFrameNanos { }
        if (scene !== pending || pendingBack !== pending) return@LaunchedEffect
        if (!active || contentKey(latestTarget) == contentKey(pending.to)) {
            if (contentKey(latestTarget) == contentKey(pending.to)) settled = latestTarget
            scene = null
            pendingBack = null
            return@LaunchedEffect
        }
        pending.reverting = true
        try {
            pending.progress.animateTo(0f, AppMotion.pageRevertSpatialSpec())
        } finally {
            if (scene === pending) scene = null
            if (pendingBack === pending) pendingBack = null
        }
    }

    // Register before child content so a step, dialog or sheet can take precedence.
    PredictiveBackHandler(enabled = active && backTarget != null) { events ->
        val destination = latestBack
        if (destination == null) {
            events.collect { }
        } else {
            val origin = latestTarget
            var preview: Scene<T>? = null
            var gestureStartProgress = 0f
            try {
                events.collect { event ->
                    if (preview == null && contentKey(latestTarget) == contentKey(origin) &&
                        latestBack?.let(contentKey) == contentKey(destination)
                    ) {
                        val interrupted = scene
                        val swipeDirection = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                        // Continue from the visible page, even when the new gesture uses the opposite edge.
                        gestureStartProgress = (interrupted?.offsetFor(contentKey(origin), contentKey) ?: 0f) / swipeDirection
                        preview = Scene(
                            origin, destination, true, swipeDirection,
                            initialProgress = gestureStartProgress,
                            toOffset = interrupted?.offsetFor(contentKey(destination), contentKey)
                        )
                        settled = origin
                        pendingBack = null
                        scene = preview
                        interrupted?.progress?.stop()
                    }
                    if (scene === preview) preview?.progress?.snapTo(
                        gestureStartProgress + (1f - gestureStartProgress) * event.progress.coerceIn(0f, 1f)
                    )
                }
                val stillValid = contentKey(latestTarget) == contentKey(origin) &&
                    latestBack?.let(contentKey) == contentKey(destination)
                if (preview == null) {
                    // Three-button navigation and toolbar back use the same ordinary transition.
                    if (stillValid) latestOnBack()
                } else if (scene === preview) {
                    val progress = checkNotNull(preview).progress
                    if (stillValid) {
                        progress.animateTo(1f, AppMotion.pageSpatialSpec())
                        if (scene === preview && contentKey(latestTarget) == contentKey(origin) &&
                            latestBack?.let(contentKey) == contentKey(destination)
                        ) {
                            pendingBack = preview
                            latestOnBack()
                        } else if (scene === preview) {
                            progress.animateTo(0f, AppMotion.pageRevertSpatialSpec())
                            if (scene === preview) scene = null
                        }
                    } else {
                        progress.animateTo(0f, AppMotion.pageRevertSpatialSpec())
                        if (scene === preview) scene = null
                    }
                }
            } catch (cancelled: CancellationException) {
                val cancelledScene = preview
                if (cancelledScene != null && scene === cancelledScene && pendingBack !== cancelledScene) {
                    withContext(NonCancellable) {
                        cancelledScene.progress.animateTo(0f, AppMotion.pageRevertSpatialSpec())
                    }
                }
                throw cancelled
            } finally {
                if (preview != null && scene === preview && pendingBack !== preview) scene = null
            }
        }
    }

    val currentScene = scene
    val isSettled = currentScene == null && contentKey(settled) == targetKey
    LaunchedEffect(targetKey, isSettled, active) {
        if (!active || !isSettled) return@LaunchedEffect
        val allowedKeys = latestRetainedKeys?.invoke(latestTarget) ?: return@LaunchedEffect
        val activePageKeys = retained.map(latestContentKey).toSet() + targetKey
        savedKeys.toList().forEach { key ->
            if (key !in allowedKeys && key !in activePageKeys) {
                savedState.removeState(key)
                savedKeys.remove(key)
            }
        }
    }
    val visiblePages = if (currentScene == null) {
        listOf(settled)
    } else {
        currentScene.carried.map { it.page } + listOf(currentScene.from, currentScene.to)
    }
    val pages = (retained + visiblePages).distinctBy(contentKey)
    Box(modifier.fillMaxSize().clipToBounds()) {
        if (currentScene?.style == MotionTransitionStyle.SHARED_AXIS_ENTER) {
            Box(
                Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .background(ExpressiveSurface.canvas)
            )
        }
        for (page in pages) {
            val pageKey = contentKey(page)
            val currentPage = if (pageKey == targetKey) targetState else page
            val visible = visiblePages.any { contentKey(it) == pageKey }
            val carriedIndex = currentScene?.carried?.indexOfFirst { contentKey(it.page) == pageKey } ?: -1
            val carried = if (carriedIndex >= 0) currentScene?.carried?.get(carriedIndex) else null
            val outgoing = currentScene != null && (carried != null || pageKey == contentKey(currentScene.from))
            val interactive = active && visible && currentScene == null && pageKey == targetKey
            key(pageKey) {
                val latestPage by rememberUpdatedState(currentPage)
                SideEffect { savedKeys.add(pageKey) }
                var pageHasFocus by remember { mutableStateOf(false) }
                val isPageTarget = pageKey == targetKey
                LaunchedEffect(isPageTarget, pageHasFocus) {
                    if (!isPageTarget && pageHasFocus) {
                        keyboardController?.hide()
                        focusManager.clearFocus(force = true)
                    }
                }
                DisposableEffect(pageKey) {
                    onDispose {
                        val destination = latestTarget
                        val destinationKey = latestContentKey(destination)
                        if (destinationKey != pageKey) {
                            val exitingPage = latestPage
                            val allowedKeys = latestRetainedKeys?.invoke(destination)
                            val shouldDiscard = !latestRetain(exitingPage) && (
                                latestDiscardOnExit(exitingPage) ||
                                (latestDiscardOnBack && latestIsBack(exitingPage, destination)) ||
                                (allowedKeys != null && pageKey !in allowedKeys)
                            )
                            if (shouldDiscard) {
                                savedState.removeState(pageKey)
                                savedKeys.remove(pageKey)
                            }
                        }
                    }
                }
                Box(
                    motionPageModifier(
                        visible = visible,
                        outgoing = outgoing,
                        interactive = interactive,
                        scene = currentScene,
                        carried = carried,
                        carriedIndex = carriedIndex,
                        paintBackground = opaqueWhenSettled || currentScene != null
                    ) {
                        pageHasFocus = it
                    }
                ) {
                    savedState.SaveableStateProvider(pageKey) {
                        CompositionLocalProvider(LocalMotionActive provides interactive) {
                            content(currentPage)
                        }
                    }
                }
            }
        }
        if (currentScene != null) {
            // Prevent a second click on either moving page; predictive back itself is system input.
            Box(Modifier.fillMaxSize().zIndex(4f).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            })
        }
    }
}

/**
 * Keep conditional modifier composition outside the saved page's composition path. In Compose 1.8,
 * inlining it at the Box call changed nested saveable keys between an entering and a settled page.
 */
@Composable
private fun motionPageModifier(
    visible: Boolean,
    outgoing: Boolean,
    interactive: Boolean,
    scene: Scene<*>?,
    carried: CarriedPage<*>?,
    carriedIndex: Int,
    paintBackground: Boolean = true,
    onFocusChanged: (Boolean) -> Unit
): Modifier = Modifier.fillMaxSize()
    .layout { measurable, constraints ->
        if (!visible && constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            layout(constraints.maxWidth, constraints.maxHeight) {}
        } else {
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                if (visible) placeable.place(0, 0)
            }
        }
    }
    .zIndex(
        when {
            !visible -> -1f
            carried != null && scene != null -> {
                val count = scene.carried.size
                if (carried.onTop) 3f + (count - 1 - carriedIndex) * 0.01f else carriedIndex * 0.01f
            }
            scene != null && scene.style == MotionTransitionStyle.CROSSFADE -> if (outgoing) 2f else 1f
            scene != null && scene.style == MotionTransitionStyle.SHARED_AXIS_ENTER -> if (outgoing) 0f else 2f
            scene != null && outgoing == scene.back -> 2f
            else -> 1f
        }
    )
    .then(
        if (scene != null) {
            Modifier.graphicsLayer {
                when {
                    carried != null -> {
                        translationX = carried.offset(scene.progress.value) * size.width
                        alpha = 1f
                    }
                    scene.style == MotionTransitionStyle.CROSSFADE -> {
                        translationX = 0f
                        val progress = scene.progress.value.coerceIn(0f, 1f)
                        alpha = if (outgoing) 1f - progress else 1f
                    }
                    scene.style == MotionTransitionStyle.SHARED_AXIS_ENTER -> {
                        translationX = if (outgoing) 0f else scene.offset(outgoing = false) * size.width
                        alpha = if (outgoing) 0f else 1f
                    }
                    else -> {
                        translationX = scene.offset(outgoing) * size.width
                        alpha = 1f
                    }
                }
            }
        } else {
            Modifier
        }
    )
    .then(
        if (paintBackground) {
            Modifier.background(if (LocalExpressiveCanvas.current) ExpressiveSurface.canvas else MaterialTheme.colorScheme.background)
        } else {
            Modifier
        }
    )
    .focusProperties { canFocus = visible && !outgoing }
    .onFocusChanged { onFocusChanged(it.hasFocus) }
    .then(if (interactive) Modifier else Modifier.clearAndSetSemantics { })

internal const val SHARED_AXIS_ENTER_OFFSET_FRACTION = 0.08f

internal fun pageOffset(
    progress: Float,
    outgoing: Boolean,
    back: Boolean,
    direction: Float
): Float = direction * when {
    back && outgoing -> progress
    back -> (progress - 1f) * 0.25f
    outgoing -> -progress * 0.25f
    else -> 1f - progress
}
