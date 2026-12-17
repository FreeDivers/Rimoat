package org.qinyan.rimoat

import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import kotlin.math.abs
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveCanvas

/** Visual displacement threshold below which an entering transition is stationary to the eye. */
internal const val NAV_TRANSITION_TAIL_SETTLE_THRESHOLD_DP = 4f

/**
 * Tracks whether a newly entering NavEntry (`CREATED -> STARTED -> RESUMED`) has already arrived
 * inside the imperceptible tail-end spring settling window while keeping exiting (`RESUMED -> STARTED`),
 * backgrounded (`< STARTED`), and host-paused entries strictly blocked.
 */
internal class NavEntryTailSettlingTracker(
    private val settleThresholdPx: Float
) {
    private var wasResumed = false
    private var observedMotionWhileEntering = false
    private var settledInTail = false

    val isEnteringTailSettled: Boolean
        get() = settledInTail

    fun onLifecycleState(state: Lifecycle.State, hostResumed: Boolean): Boolean {
        when {
            state.isAtLeast(Lifecycle.State.RESUMED) -> {
                wasResumed = true
                observedMotionWhileEntering = false
                settledInTail = false
            }
            !state.isAtLeast(Lifecycle.State.STARTED) -> {
                wasResumed = false
                observedMotionWhileEntering = false
                settledInTail = false
            }
            else -> {
                if (wasResumed || !hostResumed) {
                    observedMotionWhileEntering = false
                    settledInTail = false
                }
            }
        }
        return state.isAtLeast(Lifecycle.State.RESUMED) || settledInTail
    }

    fun onPositionInRoot(
        state: Lifecycle.State,
        hostResumed: Boolean,
        offsetX: Float,
        offsetY: Float
    ): Boolean {
        if (state != Lifecycle.State.STARTED || wasResumed || !hostResumed) {
            settledInTail = false
            return state.isAtLeast(Lifecycle.State.RESUMED)
        }
        val withinTail = abs(offsetX) <= settleThresholdPx && abs(offsetY) <= settleThresholdPx
        if (!withinTail) {
            observedMotionWhileEntering = true
            settledInTail = false
        } else if (observedMotionWhileEntering) {
            settledInTail = true
        }
        return settledInTail
    }
}

private class GuardLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    init {
        syncState(initialState)
    }

    fun syncState(target: Lifecycle.State) {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        if (target == Lifecycle.State.DESTROYED && registry.currentState == Lifecycle.State.INITIALIZED) {
            return
        }
        if (registry.currentState != target) {
            registry.currentState = target
        }
    }
}

private tailrec fun Context.findLifecycleOwner(): LifecycleOwner? = when (this) {
    is LifecycleOwner -> this
    is ContextWrapper -> baseContext.findLifecycleOwner()
    else -> null
}

/**
 * Container-level interaction guard driven by each NavEntry's standard [LocalLifecycleOwner].
 * Exiting, backgrounded, host-paused, and visibly sliding entries block pointer bleed, focus
 * retention, IME persistence, and accessibility semantics; once an entering entry visually
 * settles inside the imperceptible spring tail window, interaction unlocks immediately so the
 * user's first button tap is never swallowed.
 */
@Composable
internal fun rememberNavEntryInteractionGuardDecorator(): NavEntryDecorator<NavKey> = remember {
    NavEntryDecorator { entry ->
        val entryState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val context = LocalContext.current
        val hostOwner = remember(context) { context.findLifecycleOwner() }
        val hostState = hostOwner?.lifecycle?.currentStateAsState()?.value ?: Lifecycle.State.RESUMED
        val hostResumed = hostState.isAtLeast(Lifecycle.State.RESUMED)
        val settleThresholdPx = with(LocalDensity.current) { NAV_TRANSITION_TAIL_SETTLE_THRESHOLD_DP.dp.toPx() }
        val tailTracker = remember(settleThresholdPx) { NavEntryTailSettlingTracker(settleThresholdPx) }
        var tailSettled by remember(tailTracker) { mutableStateOf(false) }

        val lifecycleInteractive = tailTracker.onLifecycleState(entryState, hostResumed)
        val effectiveTailSettled = tailSettled && tailTracker.isEnteringTailSettled
        val interactive = lifecycleInteractive || effectiveTailSettled
        val effectiveLifecycleState = if (interactive && entryState == Lifecycle.State.STARTED) {
            Lifecycle.State.RESUMED
        } else {
            entryState
        }

        val guardLifecycleOwner = remember { GuardLifecycleOwner(effectiveLifecycleState) }
        SideEffect {
            guardLifecycleOwner.syncState(effectiveLifecycleState)
            if (tailSettled != tailTracker.isEnteringTailSettled) {
                tailSettled = tailTracker.isEnteringTailSettled
            }
        }
        DisposableEffect(guardLifecycleOwner) {
            onDispose {
                guardLifecycleOwner.syncState(Lifecycle.State.DESTROYED)
            }
        }

        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var pageHasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(interactive, pageHasFocus) {
            if (!interactive && pageHasFocus) {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coordinates ->
                    val pos = coordinates.positionInRoot()
                    val nowSettled = tailTracker.onPositionInRoot(entryState, hostResumed, pos.x, pos.y) &&
                        tailTracker.isEnteringTailSettled
                    if (tailSettled != nowSettled) {
                        tailSettled = nowSettled
                    }
                }
                .background(
                    if (LocalExpressiveCanvas.current) ExpressiveSurface.canvas
                    else MaterialTheme.colorScheme.background
                )
                .focusProperties { canFocus = interactive }
                .onFocusChanged { pageHasFocus = it.hasFocus }
                .then(if (interactive) Modifier else Modifier.clearAndSetSemantics { })
        ) {
            CompositionLocalProvider(LocalLifecycleOwner provides guardLifecycleOwner) {
                entry.Content()
            }
            if (!interactive) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        }
                )
            }
        }
    }
}
