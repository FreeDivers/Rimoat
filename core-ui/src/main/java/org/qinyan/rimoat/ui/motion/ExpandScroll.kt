package org.qinyan.rimoat.ui.motion

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlin.math.abs

/**
 * Coordinates frame-by-frame scrolling for [ExpandSection] instances inside a scrollable container:
 * - On user-triggered expand, scrolls down just enough to reveal the expanding block while keeping
 *   its anchor (typically the controlling toggle row) visible near the top of the viewport.
 * - On collapse, restores the pre-expand scroll position in sync with the shrink spring unless the
 *   user manually scrolled in the meantime.
 */
@Stable
class ExpandScrollHost internal constructor(
    internal val backend: ExpandScrollBackend,
    topMarginPx: Float,
    bottomMarginPx: Float
) {
    internal var topMarginPx: Float = topMarginPx
    internal var bottomMarginPx: Float = bottomMarginPx
    internal var viewportCoordinates: LayoutCoordinates? = null
    private val listeners = LinkedHashSet<() -> Unit>()

    internal fun viewportBoundsInRoot(): Rect? =
        viewportCoordinates?.takeIf { it.isAttached }?.unclippedBoundsInRoot()

    internal fun addUserScrollListener(listener: () -> Unit) {
        listeners += listener
    }

    internal fun removeUserScrollListener(listener: () -> Unit) {
        listeners -= listener
    }

    internal fun notifyUserDragStarted() {
        listeners.toList().forEach { it() }
    }
}

/** Tracks the anchor element (such as a fold toggle row) that must remain visible during expansion. */
@Stable
class ExpandScrollAnchor {
    internal var coordinates: LayoutCoordinates? = null

    internal fun topInRoot(): Float? =
        coordinates?.takeIf { it.isAttached }?.positionInRoot()?.y
}

private fun LayoutCoordinates.unclippedBoundsInRoot(): Rect {
    val topLeft = positionInRoot()
    return Rect(
        left = topLeft.x,
        top = topLeft.y,
        right = topLeft.x + size.width,
        bottom = topLeft.y + size.height
    )
}

@Composable
fun rememberExpandScrollAnchor(): ExpandScrollAnchor = remember { ExpandScrollAnchor() }

fun Modifier.expandScrollAnchor(anchor: ExpandScrollAnchor): Modifier =
    onGloballyPositioned { anchor.coordinates = it }

/**
 * Registers the visible scroll viewport for [host].
 * For `Column.verticalScroll(state)`, apply this modifier BEFORE `verticalScroll` so it measures
 * the clipped viewport rather than the full inner content. For `LazyColumn`, apply it directly on
 * the `LazyColumn`.
 */
fun Modifier.expandScrollViewport(host: ExpandScrollHost): Modifier =
    onGloballyPositioned { host.viewportCoordinates = it }

val LocalExpandScrollHost = compositionLocalOf<ExpandScrollHost?> { null }

@Composable
fun ProvideExpandScrollHost(host: ExpandScrollHost, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExpandScrollHost provides host, content = content)
}

@Composable
fun rememberExpandScrollHost(
    scrollState: ScrollState,
    topMargin: Dp = 8.dp,
    bottomMargin: Dp = 12.dp
): ExpandScrollHost {
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    val host = remember(scrollState) {
        ExpandScrollHost(ScrollStateBackend(scrollState), topPx, bottomPx)
    }
    host.topMarginPx = topPx
    host.bottomMarginPx = bottomPx
    ObserveUserDrag(host)
    return host
}

@Composable
fun rememberExpandScrollHost(
    listState: LazyListState,
    topMargin: Dp = 8.dp,
    bottomMargin: Dp = 12.dp
): ExpandScrollHost {
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    val host = remember(listState) {
        ExpandScrollHost(LazyListBackend(listState), topPx, bottomPx)
    }
    host.topMarginPx = topPx
    host.bottomMarginPx = bottomPx
    ObserveUserDrag(host)
    return host
}

@Composable
private fun ObserveUserDrag(host: ExpandScrollHost) {
    LaunchedEffect(host) {
        host.backend.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                host.notifyUserDragStarted()
            }
        }
    }
}

internal sealed interface ScrollPosition {
    data class Exact(val value: Int) : ScrollPosition
    data class Lazy(val index: Int, val offset: Int) : ScrollPosition
}

internal interface ExpandScrollBackend {
    val scrollableState: ScrollableState
    val interactionSource: InteractionSource
    fun capturePosition(): ScrollPosition
    fun currentOffsetFrom(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    ): Float
    fun hasDriftedFrom(settledPosition: ScrollPosition, tolerancePx: Float): Boolean
    suspend fun finalizeRestore(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    )
}

private class ScrollStateBackend(private val state: ScrollState) : ExpandScrollBackend {
    override val scrollableState: ScrollableState get() = state
    override val interactionSource: InteractionSource get() = state.interactionSource

    override fun capturePosition(): ScrollPosition = ScrollPosition.Exact(state.value)

    override fun currentOffsetFrom(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    ): Float = (state.value - (anchorPosition as ScrollPosition.Exact).value).toFloat()

    override fun hasDriftedFrom(settledPosition: ScrollPosition, tolerancePx: Float): Boolean =
        abs(state.value - (settledPosition as ScrollPosition.Exact).value) > tolerancePx

    override suspend fun finalizeRestore(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    ) {
        val target = (anchorPosition as ScrollPosition.Exact).value
        val residual = abs(state.value - target)
        if (residual in 1..4) {
            state.scrollTo(target)
        }
    }
}

private class LazyListBackend(private val state: LazyListState) : ExpandScrollBackend {
    override val scrollableState: ScrollableState get() = state
    override val interactionSource: InteractionSource get() = state.interactionSource

    override fun capturePosition(): ScrollPosition =
        ScrollPosition.Lazy(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)

    override fun currentOffsetFrom(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    ): Float {
        if (anchorInitialTopInViewport != null && currentAnchorTopInViewport != null) {
            return anchorInitialTopInViewport - currentAnchorTopInViewport
        }
        val lazy = anchorPosition as ScrollPosition.Lazy
        if (state.firstVisibleItemIndex == lazy.index) {
            return (state.firstVisibleItemScrollOffset - lazy.offset).toFloat()
        }
        return 0f
    }

    override fun hasDriftedFrom(settledPosition: ScrollPosition, tolerancePx: Float): Boolean {
        val settled = settledPosition as ScrollPosition.Lazy
        return state.firstVisibleItemIndex != settled.index ||
            abs(state.firstVisibleItemScrollOffset - settled.offset) > tolerancePx
    }

    override suspend fun finalizeRestore(
        anchorPosition: ScrollPosition,
        anchorInitialTopInViewport: Float?,
        currentAnchorTopInViewport: Float?
    ) {
        val lazy = anchorPosition as ScrollPosition.Lazy
        val offset = currentOffsetFrom(anchorPosition, anchorInitialTopInViewport, currentAnchorTopInViewport)
        if ((state.firstVisibleItemIndex != lazy.index || state.firstVisibleItemScrollOffset != lazy.offset) &&
            abs(offset) <= 4f
        ) {
            state.scrollToItem(lazy.index, lazy.offset)
        }
    }
}

internal enum class ExpandScrollPhase { IDLE, EXPANDING, COLLAPSING }

@Stable
internal class ExpandScrollController(
    private val host: ExpandScrollHost
) {
    private var initialized = false
    private var lastVisible = false
    private var lastRevealKey: Any? = null

    internal var phase: ExpandScrollPhase = ExpandScrollPhase.IDLE
        private set
    internal var sessionToken by mutableIntStateOf(0)
        private set

    private var hasRestoreAnchor = false
    private var anchorPosition: ScrollPosition? = null
    private var anchorInitialTopInViewport: Float? = null
    private var settledExpandedPosition: ScrollPosition? = null
    private var collapseStartOffset = 0f
    private var collapseStartHeight = 0f
    private var peakExpandedHeight = 0f
    private var userInterrupted = false
    private var expectInnerHeightChange = false

    internal var contentCoordinates: LayoutCoordinates? = null
    internal var anchor: ExpandScrollAnchor? = null

    internal fun onStateObserved(visible: Boolean, revealKey: Any?) {
        if (!initialized) {
            initialized = true
            lastVisible = visible
            lastRevealKey = revealKey
            return
        }
        val visibilityChanged = visible != lastVisible
        val keyChanged = revealKey != lastRevealKey
        if (!visibilityChanged && !keyChanged) return

        lastVisible = visible
        lastRevealKey = revealKey

        if (visible) {
            if (!hasRestoreAnchor) {
                anchorPosition = host.backend.capturePosition()
                anchorInitialTopInViewport = currentAnchorTopInViewport()
                hasRestoreAnchor = true
                peakExpandedHeight = 0f
            }
            settledExpandedPosition = null
            userInterrupted = false
            expectInnerHeightChange = !visibilityChanged && keyChanged
            phase = ExpandScrollPhase.EXPANDING
            sessionToken++
        } else {
            val settled = settledExpandedPosition
            if (settled != null && host.backend.hasDriftedFrom(settled, tolerancePx = 4f)) {
                invalidateRestoreAnchor()
            }
            val restorePos = anchorPosition
            if (hasRestoreAnchor && !userInterrupted && restorePos != null) {
                val currentOffset = host.backend.currentOffsetFrom(
                    restorePos,
                    anchorInitialTopInViewport,
                    currentAnchorTopInViewport()
                )
                val currentHeight = currentContentHeight().takeIf { it > 0.5f } ?: peakExpandedHeight
                if (currentOffset > 0.5f) {
                    collapseStartOffset = currentOffset
                    collapseStartHeight = currentHeight
                    phase = ExpandScrollPhase.COLLAPSING
                    sessionToken++
                } else {
                    clearRestoreAnchor()
                    phase = ExpandScrollPhase.IDLE
                    sessionToken++
                }
            } else {
                clearRestoreAnchor()
                phase = ExpandScrollPhase.IDLE
                sessionToken++
            }
        }
    }

    internal fun onUserDragStarted() {
        userInterrupted = true
        clearRestoreAnchor()
        phase = ExpandScrollPhase.IDLE
    }

    private fun invalidateRestoreAnchor() {
        clearRestoreAnchor()
    }

    private fun clearRestoreAnchor() {
        hasRestoreAnchor = false
        anchorPosition = null
        anchorInitialTopInViewport = null
        settledExpandedPosition = null
        collapseStartOffset = 0f
        collapseStartHeight = 0f
        peakExpandedHeight = 0f
    }

    private fun currentContentBounds(): Rect? =
        contentCoordinates?.takeIf { it.isAttached }?.unclippedBoundsInRoot()

    private fun currentContentHeight(): Float =
        contentCoordinates?.takeIf { it.isAttached }?.size?.height?.toFloat() ?: 0f

    private fun currentAnchorTopInRoot(): Float? =
        anchor?.topInRoot() ?: currentContentBounds()?.top

    private fun currentAnchorTopInViewport(): Float? {
        val viewportTop = host.viewportBoundsInRoot()?.top ?: return null
        val anchorTop = currentAnchorTopInRoot() ?: return null
        return anchorTop - viewportTop
    }

    private fun computeExpandScrollDelta(): Float {
        val viewport = host.viewportBoundsInRoot() ?: return 0f
        val content = currentContentBounds() ?: return 0f
        val anchorTop = currentAnchorTopInRoot() ?: content.top
        val overflowBottom = content.bottom + host.bottomMarginPx - viewport.bottom
        if (overflowBottom <= 0.5f) return 0f
        val availableHeadroom = (anchorTop - host.topMarginPx - viewport.top).coerceAtLeast(0f)
        return overflowBottom.coerceAtMost(availableHeadroom)
    }

    internal suspend fun runActiveSession(isTransitionIdle: () -> Boolean) {
        when (phase) {
            ExpandScrollPhase.IDLE -> Unit
            ExpandScrollPhase.EXPANDING -> runExpandLoop(isTransitionIdle)
            ExpandScrollPhase.COLLAPSING -> runCollapseLoop(isTransitionIdle)
        }
    }

    private suspend fun runExpandLoop(isTransitionIdle: () -> Boolean) {
        var idleFrames = 0
        var lastHeight = currentContentHeight()
        val requiredIdleFrames = if (expectInnerHeightChange) 3 else 1

        try {
            while (true) {
                withFrameNanos { }
                if (userInterrupted || phase != ExpandScrollPhase.EXPANDING) return
                val height = currentContentHeight()
                if (height > peakExpandedHeight) peakExpandedHeight = height
                val delta = computeExpandScrollDelta()
                val heightChanged = abs(height - lastHeight) > 0.5f
                lastHeight = height
                val transitionIdle = isTransitionIdle()
                if (delta > 0.5f) {
                    if (host.backend.scrollableState.isScrollInProgress) {
                        onUserDragStarted()
                        return
                    }
                    var consumed = 0f
                    host.backend.scrollableState.scroll(MutatePriority.Default) {
                        consumed = scrollBy(delta)
                    }
                    if (abs(consumed) > 0.5f) {
                        idleFrames = 0
                        continue
                    }
                }
                if (transitionIdle && !heightChanged) {
                    idleFrames++
                    if (idleFrames >= requiredIdleFrames) {
                        break
                    }
                } else {
                    idleFrames = 0
                }
            }
            if (!userInterrupted && phase == ExpandScrollPhase.EXPANDING) {
                onExpandSettled()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    private fun onExpandSettled() {
        phase = ExpandScrollPhase.IDLE
        expectInnerHeightChange = false
        if (!userInterrupted && hasRestoreAnchor) {
            val pos = anchorPosition
            val offset = if (pos != null) {
                host.backend.currentOffsetFrom(pos, anchorInitialTopInViewport, currentAnchorTopInViewport())
            } else 0f
            if (offset > 0.5f) {
                settledExpandedPosition = host.backend.capturePosition()
            } else {
                clearRestoreAnchor()
            }
        }
    }

    private suspend fun runCollapseLoop(isTransitionIdle: () -> Boolean) {
        val targetPos = anchorPosition ?: return
        var idleFrames = 0
        try {
            while (true) {
                withFrameNanos { }
                if (userInterrupted || phase != ExpandScrollPhase.COLLAPSING) return
                val currentHeight = currentContentHeight()
                val transitionSettled = isTransitionIdle() && currentHeight <= 0.5f
                val height = if (transitionSettled) 0f else currentHeight
                val fraction = if (collapseStartHeight > 0.5f) {
                    (height / collapseStartHeight).coerceIn(0f, 1f)
                } else 0f
                val targetOffset = collapseStartOffset * fraction
                val currentOffset = host.backend.currentOffsetFrom(
                    targetPos,
                    anchorInitialTopInViewport,
                    currentAnchorTopInViewport()
                )
                val delta = targetOffset - currentOffset
                if (delta < -0.5f) {
                    if (host.backend.scrollableState.isScrollInProgress) {
                        onUserDragStarted()
                        return
                    }
                    var consumed = 0f
                    host.backend.scrollableState.scroll(MutatePriority.Default) {
                        consumed = scrollBy(delta)
                    }
                    if (abs(consumed) > 0.5f) {
                        idleFrames = 0
                        continue
                    }
                }
                if (transitionSettled) {
                    idleFrames++
                    if (idleFrames >= 1) break
                } else {
                    idleFrames = 0
                }
            }
            if (!userInterrupted && phase == ExpandScrollPhase.COLLAPSING) {
                host.backend.finalizeRestore(
                    targetPos,
                    anchorInitialTopInViewport,
                    currentAnchorTopInViewport()
                )
                phase = ExpandScrollPhase.IDLE
                clearRestoreAnchor()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }
}

@Composable
internal fun rememberExpandScrollController(
    host: ExpandScrollHost,
    anchor: ExpandScrollAnchor?
): ExpandScrollController {
    val controller = remember(host) { ExpandScrollController(host) }
    controller.anchor = anchor
    DisposableEffect(host, controller) {
        val listener = { controller.onUserDragStarted() }
        host.addUserScrollListener(listener)
        onDispose { host.removeUserScrollListener(listener) }
    }
    return controller
}
