package org.qinyan.rimoat.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.isLifecycleResumed

/** Tightens non-interactive button label padding in wide landscape decks without altering portrait layout. */
internal val LocalCompactRemoteButtons = compositionLocalOf { false }

/** Readable content width for text and list pages on wide windows. */
val ContentMaxWidth: Dp = 600.dp

/** Landscape phones, tablets and split windows: noticeably wider than tall and at least 480dp wide. */
fun isWideLayout(width: Dp, height: Dp): Boolean = width >= 480.dp && width.value > height.value * 1.2f

/** Uses window bounds so opening the IME does not switch a portrait form to two panes. */
@Composable
fun rememberWideLayout(): Boolean {
    val configuration = LocalConfiguration.current
    if (LocalInspectionMode.current) {
        return remember(configuration.screenWidthDp, configuration.screenHeightDp) {
            isWideLayout(configuration.screenWidthDp.dp, configuration.screenHeightDp.dp)
        }
    }
    val context = LocalContext.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val windowManager = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.getSystemService(WindowManager::class.java)
        } else null
    }
    val bounds = remember(windowManager, configuration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager?.currentWindowMetrics?.bounds
        } else null
    }
    if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
        return remember(configuration.screenWidthDp, configuration.screenHeightDp) {
            isWideLayout(configuration.screenWidthDp.dp, configuration.screenHeightDp.dp)
        }
    }
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val wide by remember(bounds, density, direction, safeInsets) {
        derivedStateOf {
            with(density) {
                isWideLayout(
                    (bounds.width() - safeInsets.getLeft(this, direction) - safeInsets.getRight(this, direction)).toDp(),
                    (bounds.height() - safeInsets.getTop(this) - safeInsets.getBottom(this)).toDp()
                )
            }
        }
    }
    return wide
}

/** Each bounded pane owns its scrolling and task actions. */
@Composable
fun TwoPaneLayout(
    modifier: Modifier = Modifier,
    primaryFraction: Float = .5f,
    primaryMaxWidth: Dp = Dp.Infinity,
    primaryMinWidth: Dp = 0.dp,
    contentPadding: PaddingValues? = null,
    showPrimary: Boolean = true,
    collapsePaddingWhenPrimaryHidden: Boolean = false,
    snapPrimaryTransitionKey: Any? = null,
    primary: @Composable () -> Unit,
    secondary: @Composable () -> Unit,
) {
    val motion = AppMotion.current
    val parentActive = isLifecycleResumed()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val spacing = if (maxWidth < 600.dp) 8.dp else 16.dp
        val basePadding = contentPadding ?: PaddingValues(horizontal = spacing, vertical = 8.dp)
        val direction = LocalLayoutDirection.current
        val baseStart = basePadding.calculateStartPadding(direction)
        val baseEnd = basePadding.calculateEndPadding(direction)
        val baseTop = basePadding.calculateTopPadding()
        val baseBottom = basePadding.calculateBottomPadding()
        val horizontalPadding = baseStart + baseEnd
        val available = (maxWidth - horizontalPadding - spacing).coerceAtLeast(0.dp)
        val primaryWidth = (available * primaryFraction.coerceIn(.3f, .7f))
            .coerceAtLeast(primaryMinWidth).coerceAtMost(primaryMaxWidth).coerceAtMost(available)
        val keepPadding = showPrimary || !collapsePaddingWhenPrimaryHidden
        val startPadding = rememberAnimatedPanePadding(
            targetValue = if (keepPadding) baseStart else 0.dp,
            resetKey = snapPrimaryTransitionKey,
            label = "TwoPaneStartPadding"
        )
        val endPadding = rememberAnimatedPanePadding(
            targetValue = if (keepPadding) baseEnd else 0.dp,
            resetKey = snapPrimaryTransitionKey,
            label = "TwoPaneEndPadding"
        )
        val topPadding = rememberAnimatedPanePadding(
            targetValue = if (keepPadding) baseTop else 0.dp,
            resetKey = snapPrimaryTransitionKey,
            label = "TwoPaneTopPadding"
        )
        val bottomPadding = rememberAnimatedPanePadding(
            targetValue = if (keepPadding) baseBottom else 0.dp,
            resetKey = snapPrimaryTransitionKey,
            label = "TwoPaneBottomPadding"
        )
        Row(
            Modifier
                .fillMaxSize()
                .padding(start = startPadding, top = topPadding, end = endPadding, bottom = bottomPadding)
        ) {
            key(snapPrimaryTransitionKey) {
                AnimatedVisibility(
                    visible = showPrimary,
                    enter = expandHorizontally(AppMotion.layoutSpatialSpec(), expandFrom = Alignment.End) +
                        fadeIn(motion.fastEffectsSpec()),
                    exit = shrinkHorizontally(AppMotion.layoutSpatialSpec(), shrinkTowards = Alignment.End) +
                        fadeOut(motion.fastEffectsSpec())
                ) {
                    val primaryActive = parentActive && showPrimary
                    Row(Modifier.fillMaxHeight()) {
                        Box(
                            Modifier
                                .width(primaryWidth)
                                .fillMaxHeight()
                                .testTag("two_pane_primary")
                                .focusProperties { canFocus = primaryActive }
                                .semantics { isTraversalGroup = true }
                                .then(
                                    if (primaryActive) Modifier else Modifier.pointerInput(Unit) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                            }
                                        }
                                    }
                                )
                        ) {
                            ProvideScopedLifecycle(active = primaryActive, visible = true) {
                                primary()
                            }
                        }
                        Spacer(Modifier.width(spacing))
                    }
                }
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("two_pane_secondary")
                    .semantics { isTraversalGroup = true }
            ) { secondary() }
        }
    }
}

/** Caps this element's width and centers it; the surrounding container keeps its full size. */
@Composable
private fun rememberAnimatedPanePadding(
    targetValue: Dp,
    resetKey: Any?,
    label: String
): Dp = key(resetKey) {
    val padding by animateDpAsState(
        targetValue = targetValue,
        animationSpec = AppMotion.layoutSpatialSpec(),
        label = label
    )
    padding
}

fun Modifier.contentWidth(max: Dp = ContentMaxWidth): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

/** Centers [content] and caps its width so rows do not stretch across a wide window. */
@Composable
fun CenteredContent(modifier: Modifier = Modifier, maxWidth: Dp = ContentMaxWidth, content: @Composable () -> Unit) {
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = maxWidth).fillMaxSize()) { content() }
    }
}

/** One recorded LazyColumn entry, replayed into whichever pane the key belongs to. */
internal class RecordedItem(
    val key: Any?,
    val contentType: Any?,
    val content: @Composable LazyItemScope.() -> Unit
)

/** Collects the items a [LazyListScope] builder emits so they can be split across panes. */
internal class RecordingLazyListScope : LazyListScope {
    val recorded = mutableListOf<RecordedItem>()

    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        recorded += RecordedItem(key, contentType, content)
    }

    override fun items(
        count: Int,
        key: ((index: Int) -> Any)?,
        contentType: (index: Int) -> Any?,
        itemContent: @Composable LazyItemScope.(index: Int) -> Unit
    ) {
        repeat(count) { index ->
            recorded += RecordedItem(key?.invoke(index), contentType(index)) { itemContent(index) }
        }
    }
}

internal fun recordItems(build: LazyListScope.() -> Unit): List<RecordedItem> =
    RecordingLazyListScope().apply(build).recorded

internal fun LazyListScope.replay(items: List<RecordedItem>) {
    items.forEach { item(it.key, it.contentType, it.content) }
}
