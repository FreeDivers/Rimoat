@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastFirst
import androidx.compose.ui.util.fastFirstOrNull
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

private class ExpandedInputHeightState(
    var heightPx: Int = 0,
    var exactCurrentHeightPx: Float = 0f
)

private const val LayoutIdSurface = "bottom_search_surface"
private const val LayoutIdContent = "bottom_search_content"
private const val LayoutIdInputField = "bottom_search_input_field"
private const val LayoutIdInlineAccessory = "bottom_search_inline_accessory"

internal val BottomSearchHorizontalMargin = 16.dp
internal val BottomSearchBarBottomMargin = 12.dp
private val BottomSearchBarCompactBottomMargin = 6.dp
private val BottomSearchInlineAccessoryGap = 10.dp
private val BottomSearchCompactHeightThreshold = 240.dp
private val BottomSearchInlineMinWidth = 440.dp
private val BottomSearchMinInputWidthWithAccessory = 200.dp
private val BottomSearchBarElevation = 2.dp
private const val BottomSearchExpandedThreshold = 0.02f

/**
 * Full-screen bottom-anchored MD3 Expressive search overlay for one-handed ergonomics.
 *
 * Results and filter chips occupy the upper area above a bottom-docked pill [inputField] that
 * expands in place from [collapsedBoundsProvider] and rides directly above the IME (or system
 * navigation bar when the IME is hidden or floating).
 *
 * When vertical space above the IME becomes tight on wide/landscape screens, [inlineAccessory]
 * (e.g. filter chips) automatically moves inline beside [inputField] on the same row so results
 * keep readable browsing height, while strictly respecting status bar and horizontal IME insets.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BottomExpandedFullScreenSearchBar(
    state: SearchBarState,
    collapsedBoundsProvider: () -> IntRect?,
    onBackDismiss: (SoftwareKeyboardController?, View, () -> Boolean) -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = ExpressiveSurface.canvas,
    contentAlphaProvider: () -> Float = { 1f },
    isExiting: Boolean = false,
    properties: DialogProperties = DialogProperties(),
    onInputFocusChanged: (Boolean) -> Unit = {},
    inlineAccessory: (@Composable () -> Unit)? = null,
    inputField: @Composable (
        isImeOpen: () -> Boolean,
        expandedInputHeightPx: () -> Int,
        currentInputHeightPx: () -> Float
    ) -> Unit,
    content: @Composable (
        topInsetPadding: PaddingValues,
        isInlineAccessoryDocked: Boolean,
        isImeOpen: () -> Boolean
    ) -> Unit
) {
    if (state.currentValue != SearchBarValue.Expanded) return

    val hostView = LocalView.current
    val hostHolder = remember {
        object {
            var keyboard: SoftwareKeyboardController? = null
            var view: View? = null
            var isImeOpen: () -> Boolean = { false }
        }
    }

    Dialog(
        onDismissRequest = {
            val view = hostHolder.view ?: return@Dialog
            onBackDismiss(hostHolder.keyboard, view, hostHolder.isImeOpen)
        },
        properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = properties.securePolicy
        )
    ) {
        val dialogView = LocalView.current
        val dialogKeyboard = LocalSoftwareKeyboardController.current
        val imeInsets = WindowInsets.ime
        val imeVisible by rememberUpdatedState(WindowInsets.isImeVisible)
        val density = LocalDensity.current
        val isDark = ExpressiveSurface.isDark
        val latestIsDark by rememberUpdatedState(isDark)
        val dialogWindow = remember(dialogView) { dialogView.findBottomSearchDialogWindow() }
        val isImeOpen: () -> Boolean = remember(imeInsets, density) {
            { imeInsets.getBottom(density) > 0 || imeVisible }
        }

        hostHolder.keyboard = dialogKeyboard
        hostHolder.view = dialogView
        hostHolder.isImeOpen = isImeOpen

        SilenceWindowClickSounds()
        SideEffect {
            dialogWindow?.let { window ->
                configureBottomSearchDialogWindow(window, dialogView, isDark)
            }
        }
        DisposableEffect(dialogWindow, dialogView) {
            val window = dialogWindow ?: return@DisposableEffect onDispose {}
            val decorView = window.decorView
            val applyNow = {
                configureBottomSearchDialogWindow(window, dialogView, latestIsDark)
            }
            val attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    applyNow()
                    v.post(applyNow)
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            }
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) {
                    applyNow()
                }
            }
            decorView.addOnAttachStateChangeListener(attachListener)
            decorView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            if (decorView.isAttachedToWindow) {
                applyNow()
                decorView.post(applyNow)
            }
            onDispose {
                decorView.removeOnAttachStateChangeListener(attachListener)
                if (decorView.viewTreeObserver.isAlive) {
                    decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                }
            }
        }

        SoundEffectOnInteraction(enabled = false) {
            val expandedInputHeightState = remember { ExpandedInputHeightState() }
            BottomSearchBarLayout(
                state = state,
                collapsedBoundsProvider = collapsedBoundsProvider,
                hostView = hostView,
                dialogView = dialogView,
                containerColor = containerColor,
                contentAlphaProvider = contentAlphaProvider,
                isExiting = isExiting,
                expandedInputHeightState = expandedInputHeightState,
                modifier = modifier,
                inlineAccessory = inlineAccessory,
                onInputFocusChanged = onInputFocusChanged,
                inputField = {
                    inputField(
                        isImeOpen,
                        { expandedInputHeightState.heightPx },
                        { expandedInputHeightState.exactCurrentHeightPx }
                    )
                },
                content = { topInsetPadding, isInlineAccessoryDocked ->
                    content(topInsetPadding, isInlineAccessoryDocked, isImeOpen)
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BottomSearchBarLayout(
    state: SearchBarState,
    collapsedBoundsProvider: () -> IntRect?,
    hostView: View,
    dialogView: View,
    containerColor: Color,
    contentAlphaProvider: () -> Float,
    isExiting: Boolean,
    expandedInputHeightState: ExpandedInputHeightState,
    modifier: Modifier = Modifier,
    inlineAccessory: (@Composable () -> Unit)?,
    onInputFocusChanged: (Boolean) -> Unit,
    inputField: @Composable () -> Unit,
    content: @Composable (topInsetPadding: PaddingValues, isInlineAccessoryDocked: Boolean) -> Unit
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val topSafeInsets = WindowInsets.statusBars.union(
        WindowInsets.displayCutout.only(WindowInsetsSides.Top)
    )
    val horizontalSafeInsets = WindowInsets.displayCutout
        .union(WindowInsets.navigationBars)
        .union(WindowInsets.ime)
        .only(WindowInsetsSides.Horizontal)
    val bottomSafeInsets = WindowInsets.ime.union(WindowInsets.navigationBars)

    val topAndHorizontalSafePadding = topSafeInsets
        .union(horizontalSafeInsets)
        .asPaddingValues()
    val topSafePaddingValues = PaddingValues(
        start = topAndHorizontalSafePadding.calculateStartPadding(layoutDirection),
        top = topAndHorizontalSafePadding.calculateTopPadding(),
        end = topAndHorizontalSafePadding.calculateEndPadding(layoutDirection)
    )

    val isCollapsingLayout = isExiting || state.targetValue == SearchBarValue.Collapsed

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        val outerMaxWidth = maxWidth
        val outerMaxHeight = maxHeight
        val dockedLatch = remember {
            object {
                var sizeKey: Pair<Any, Any>? = null
                var docked: Boolean = false
            }
        }
        val isInlineAccessoryDocked by remember(
            outerMaxWidth,
            outerMaxHeight,
            inlineAccessory != null,
            density,
            layoutDirection,
            isCollapsingLayout
        ) {
            derivedStateOf {
                val sizeKey = outerMaxWidth to outerMaxHeight
                if (inlineAccessory == null) {
                    dockedLatch.sizeKey = sizeKey
                    dockedLatch.docked = false
                    false
                } else if (isCollapsingLayout && dockedLatch.sizeKey == sizeKey) {
                    dockedLatch.docked
                } else {
                    val topDp = with(density) { topSafeInsets.getTop(this).toDp() }
                    val bottomDp = with(density) { bottomSafeInsets.getBottom(this).toDp() }
                    val startDp = with(density) { horizontalSafeInsets.getLeft(this, layoutDirection).toDp() }
                    val endDp = with(density) { horizontalSafeInsets.getRight(this, layoutDirection).toDp() }
                    val availableHeight = outerMaxHeight - topDp - bottomDp
                    val availableWidth = outerMaxWidth - startDp - endDp - BottomSearchHorizontalMargin * 2
                    val computed = availableHeight < BottomSearchCompactHeightThreshold &&
                        availableWidth >= BottomSearchInlineMinWidth
                    dockedLatch.sizeKey = sizeKey
                    dockedLatch.docked = computed
                    computed
                }
            }
        }

        val measureSnapshot = remember {
            object {
                var windowSize: IntSize = IntSize.Zero
                var hasSnapshot: Boolean = false
                var expandedInputWidth: Int = 0
                var expandedInputHeight: Int = 0
                var expandedInputLeft: Int = 0
                var expandedInputTop: Int = 0
                var hasInlineAccessory: Boolean = false
            }
        }

        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Surface(
                    modifier = Modifier.layoutId(LayoutIdSurface),
                    shape = RectangleShape,
                    color = containerColor,
                    contentColor = contentColorFor(containerColor),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    content = {}
                )

                Box(
                    modifier = Modifier.layoutId(LayoutIdContent),
                    propagateMinConstraints = true
                ) {
                    content(topSafePaddingValues, isInlineAccessoryDocked)
                }

                if (isInlineAccessoryDocked && inlineAccessory != null) {
                    Box(modifier = Modifier.layoutId(LayoutIdInlineAccessory)) {
                        inlineAccessory()
                    }
                }

                Box(
                    modifier = Modifier
                        .layoutId(LayoutIdInputField)
                        .focusRequester(focusRequester)
                        .onFocusChanged { onInputFocusChanged(it.hasFocus) },
                    propagateMinConstraints = true
                ) {
                    inputField()
                }
            }
        ) { measurables, constraints ->
            val maxWidth = constraints.maxWidth
            val maxHeight = constraints.maxHeight
            val currentSize = IntSize(maxWidth, maxHeight)
            val progress = state.progress.coerceIn(0f, 1f)
            val expandedFraction = ((progress - BottomSearchExpandedThreshold) / (1f - BottomSearchExpandedThreshold))
                .coerceIn(0f, 1f)
            val isCollapsing = isExiting || state.targetValue == SearchBarValue.Collapsed

            val topInsetPx = topSafeInsets.getTop(this)
            val startInsetPx = horizontalSafeInsets.getLeft(this, layoutDirection)
            val endInsetPx = horizontalSafeInsets.getRight(this, layoutDirection)
            val bottomInsetPx = bottomSafeInsets.getBottom(this)
            val horizontalMarginPx = BottomSearchHorizontalMargin.roundToPx()
            val availableHeightPx = (maxHeight - topInsetPx - bottomInsetPx).coerceAtLeast(0)
            val isTightHeight = availableHeightPx < BottomSearchCompactHeightThreshold.roundToPx()
            val bottomMarginPx = if (isTightHeight) {
                BottomSearchBarCompactBottomMargin.roundToPx()
            } else {
                BottomSearchBarBottomMargin.roundToPx()
            }

            val expandedRowWidth = (maxWidth - startInsetPx - endInsetPx - horizontalMarginPx * 2)
                .coerceAtLeast(48.dp.roundToPx().coerceAtMost(maxWidth))
            val maxSafeInputHeight = (maxHeight - topInsetPx - bottomInsetPx - bottomMarginPx)
                .coerceAtLeast(1)
            val liveExpandedInputHeight = maxOf(
                SearchBarDefaults.InputFieldHeight.roundToPx(),
                (16.sp.toPx() * 1.5f + 20.dp.toPx()).roundToInt()
            ).coerceAtMost(maxSafeInputHeight)

            val inlineAccessoryMeasurable = measurables.fastFirstOrNull { it.layoutId == LayoutIdInlineAccessory }
            val inlineGapPx = BottomSearchInlineAccessoryGap.roundToPx()
            val inlineMeasureHeight = if (isCollapsing && measureSnapshot.hasSnapshot && measureSnapshot.windowSize == currentSize) {
                measureSnapshot.expandedInputHeight
            } else {
                liveExpandedInputHeight
            }
            val inlineAccessoryPlaceable = inlineAccessoryMeasurable?.let { measurable ->
                val maxAccessoryWidth = (expandedRowWidth - BottomSearchMinInputWidthWithAccessory.roundToPx() - inlineGapPx)
                    .coerceAtMost((expandedRowWidth * 0.45f).roundToInt())
                    .coerceAtLeast(0)
                if (maxAccessoryWidth > 0) {
                    measurable.measure(
                        Constraints(
                            minWidth = 0,
                            maxWidth = maxAccessoryWidth,
                            minHeight = 0,
                            maxHeight = inlineMeasureHeight
                        )
                    )
                } else {
                    null
                }
            }

            val liveExpandedInputWidth = if (inlineAccessoryPlaceable != null && inlineAccessoryPlaceable.width > 0) {
                (expandedRowWidth - inlineAccessoryPlaceable.width - inlineGapPx)
                    .coerceAtLeast(48.dp.roundToPx().coerceAtMost(expandedRowWidth))
            } else {
                expandedRowWidth
            }
            val isRtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
            val liveExpandedInputLeft = if (isRtl && inlineAccessoryPlaceable != null && inlineAccessoryPlaceable.width > 0) {
                startInsetPx + horizontalMarginPx + inlineAccessoryPlaceable.width + inlineGapPx
            } else {
                startInsetPx + horizontalMarginPx
            }
            val liveExpandedInputTop = (maxHeight - bottomInsetPx - bottomMarginPx - liveExpandedInputHeight)
                .coerceAtLeast(topInsetPx)

            if (!isCollapsing || !measureSnapshot.hasSnapshot || measureSnapshot.windowSize != currentSize) {
                measureSnapshot.windowSize = currentSize
                measureSnapshot.hasSnapshot = true
                measureSnapshot.expandedInputWidth = liveExpandedInputWidth
                measureSnapshot.expandedInputHeight = liveExpandedInputHeight
                measureSnapshot.expandedInputLeft = liveExpandedInputLeft
                measureSnapshot.expandedInputTop = liveExpandedInputTop
                measureSnapshot.hasInlineAccessory = inlineAccessoryPlaceable != null && inlineAccessoryPlaceable.width > 0
            }

            val expandedInputWidth = measureSnapshot.expandedInputWidth
            val expandedInputHeight = measureSnapshot.expandedInputHeight
            val expandedInputLeft = measureSnapshot.expandedInputLeft
            val expandedInputTop = measureSnapshot.expandedInputTop

            // Write active expanded height before measuring LayoutIdInputField so InputField never
            // crushes its text vertically while the outer capsule shrinks to 48dp during collapse.
            expandedInputHeightState.heightPx = expandedInputHeight

            val collapsed = collapsedBoundsProvider()?.let { raw ->
                val hostLoc = IntArray(2)
                val dialogLoc = IntArray(2)
                hostView.getLocationOnScreen(hostLoc)
                dialogView.getLocationOnScreen(dialogLoc)
                val dx = hostLoc[0] - dialogLoc[0]
                val dy = hostLoc[1] - dialogLoc[1]
                if (dx == 0 && dy == 0) raw else IntRect(raw.left + dx, raw.top + dy, raw.right + dx, raw.bottom + dy)
            }
            val collapsedWidth = collapsed?.width?.takeIf { it > 0 } ?: expandedInputWidth
            val collapsedHeight = collapsed?.height?.takeIf { it > 0 } ?: 48.dp.roundToPx()
            val collapsedLeft = collapsed?.left ?: expandedInputLeft
            val collapsedTop = collapsed?.top ?: (maxHeight - bottomInsetPx - bottomMarginPx - collapsedHeight)

            val exactInputWidth = lerp(collapsedWidth.toFloat(), expandedInputWidth.toFloat(), expandedFraction)
            val exactInputHeight = lerp(collapsedHeight.toFloat(), expandedInputHeight.toFloat(), expandedFraction)
            val exactInputLeft = lerp(collapsedLeft.toFloat(), expandedInputLeft.toFloat(), expandedFraction)
            val exactInputTop = lerp(collapsedTop.toFloat(), expandedInputTop.toFloat(), expandedFraction)
            val currentInputWidth = exactInputWidth.roundToInt().coerceIn(1, maxWidth.coerceAtLeast(1))
            val currentInputHeight = exactInputHeight.roundToInt().coerceIn(1, maxHeight.coerceAtLeast(1))
            expandedInputHeightState.exactCurrentHeightPx = exactInputHeight
            val anchorInputLeft = if (isRtl) {
                val collapsedRight = (collapsedLeft + collapsedWidth).toFloat()
                val expandedRight = (expandedInputLeft + expandedInputWidth).toFloat()
                lerp(collapsedRight, expandedRight, expandedFraction) - currentInputWidth
            } else {
                exactInputLeft
            }
            val placedInputLeft = anchorInputLeft.roundToInt()
            val placedInputTop = exactInputTop.roundToInt()
            val residualInputX = anchorInputLeft - placedInputLeft
            val residualInputY = exactInputTop - placedInputTop

            val surfacePlaceable = measurables
                .fastFirst { it.layoutId == LayoutIdSurface }
                .measure(Constraints.fixed(maxWidth, maxHeight))

            val contentHeight = expandedInputTop.coerceAtLeast(0)
            val contentPlaceable = measurables
                .fastFirst { it.layoutId == LayoutIdContent }
                .measure(Constraints.fixed(maxWidth, contentHeight))

            val inputFieldPlaceable = measurables
                .fastFirst { it.layoutId == LayoutIdInputField }
                .measure(Constraints.fixed(currentInputWidth, currentInputHeight))

            val surfaceAlpha = if (isCollapsing) {
                (expandedFraction / 0.70f).coerceIn(0f, 1f)
            } else {
                (expandedFraction / 0.65f).coerceIn(0f, 1f)
            }
            val contentFadeFraction = if (isCollapsing) {
                ((expandedFraction - 0.50f) / 0.50f).coerceIn(0f, 1f)
            } else {
                ((expandedFraction - 0.20f) / 0.80f).coerceIn(0f, 1f)
            }
            val contentAlpha = contentFadeFraction * contentAlphaProvider().coerceIn(0f, 1f)

            layout(maxWidth, maxHeight) {
                surfacePlaceable.placeWithLayer(0, 0) {
                    alpha = surfaceAlpha
                }
                contentPlaceable.placeWithLayer(0, 0) {
                    alpha = contentAlpha
                }
                if (inlineAccessoryPlaceable != null) {
                    val accessoryX = if (isRtl) {
                        startInsetPx + horizontalMarginPx
                    } else {
                        expandedInputLeft + expandedInputWidth + inlineGapPx
                    }
                    val accessoryY = expandedInputTop + (expandedInputHeight - inlineAccessoryPlaceable.height) / 2
                    inlineAccessoryPlaceable.placeWithLayer(accessoryX, accessoryY) {
                        alpha = contentAlpha
                    }
                }
                val inputShadowPx = (BottomSearchBarElevation * expandedFraction).toPx()
                inputFieldPlaceable.placeWithLayer(placedInputLeft, placedInputTop) {
                    translationX = residualInputX
                    translationY = residualInputY
                    shadowElevation = inputShadowPx
                    shape = CircleShape
                    clip = true
                }
            }
        }
    }
}

private fun configureBottomSearchDialogWindow(
    window: Window,
    dialogView: View,
    isDark: Boolean
) {
    window.setLayout(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT
    )
    window.clearFlags(
        WindowManager.LayoutParams.FLAG_DIM_BEHIND or
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
    )
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    window.setDimAmount(0f)
    window.setBackgroundDrawableResource(android.R.color.transparent)
    window.setWindowAnimations(0)
    window.setElevation(0f)
    window.decorView.elevation = 0f
    dialogView.elevation = 0f
    WindowCompat.setDecorFitsSystemWindows(window, false)
    @Suppress("DEPRECATION")
    run {
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O && !isDark) {
            android.graphics.Color.argb(0x80, 0x1b, 0x1b, 0x1b)
        } else {
            android.graphics.Color.TRANSPARENT
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val attrs = window.attributes
        val cutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (attrs.layoutInDisplayCutoutMode != cutoutMode) {
            attrs.layoutInDisplayCutoutMode = cutoutMode
            window.attributes = attrs
        }
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }
    window.setSoftInputMode(
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
    )
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !isDark
        isAppearanceLightNavigationBars = !isDark
    }
}

private fun View.findBottomSearchDialogWindow(): Window? {
    var current: Any? = this
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = (current as? View)?.parent
    }
    return null
}
