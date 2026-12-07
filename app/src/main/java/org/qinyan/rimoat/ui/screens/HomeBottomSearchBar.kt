@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.os.Build
import android.view.View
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
    properties: DialogProperties = DialogProperties(),
    onInputFocusChanged: (Boolean) -> Unit = {},
    inlineAccessory: (@Composable () -> Unit)? = null,
    inputField: @Composable (isImeOpen: () -> Boolean) -> Unit,
    content: @Composable (
        topInsetPadding: PaddingValues,
        isInlineAccessoryDocked: Boolean,
        isImeOpen: () -> Boolean
    ) -> Unit
) {
    if (state.currentValue != SearchBarValue.Expanded) return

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
                window.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT
                )
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window.setDimAmount(0f)
                window.setBackgroundDrawableResource(android.R.color.transparent)
                window.setWindowAnimations(0)
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setSoftInputMode(
                    if (Build.VERSION.SDK_INT >= 30) {
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    }
                )
                WindowCompat.getInsetsController(window, dialogView).apply {
                    isAppearanceLightStatusBars = !isDark
                    isAppearanceLightNavigationBars = !isDark
                }
            }
        }

        SoundEffectOnInteraction(enabled = false) {
            BottomSearchBarLayout(
                state = state,
                collapsedBoundsProvider = collapsedBoundsProvider,
                containerColor = containerColor,
                contentAlphaProvider = contentAlphaProvider,
                modifier = modifier,
                inlineAccessory = inlineAccessory,
                onInputFocusChanged = onInputFocusChanged,
                inputField = { inputField(isImeOpen) },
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
    containerColor: Color,
    contentAlphaProvider: () -> Float,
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

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
        }
        val outerMaxWidth = maxWidth
        val outerMaxHeight = maxHeight
        val isInlineAccessoryDocked by remember(
            outerMaxWidth,
            outerMaxHeight,
            inlineAccessory != null,
            density,
            layoutDirection
        ) {
            derivedStateOf {
                if (inlineAccessory == null) {
                    false
                } else {
                    val topDp = with(density) { topSafeInsets.getTop(this).toDp() }
                    val bottomDp = with(density) { bottomSafeInsets.getBottom(this).toDp() }
                    val startDp = with(density) { horizontalSafeInsets.getLeft(this, layoutDirection).toDp() }
                    val endDp = with(density) { horizontalSafeInsets.getRight(this, layoutDirection).toDp() }
                    val availableHeight = outerMaxHeight - topDp - bottomDp
                    val availableWidth = outerMaxWidth - startDp - endDp - BottomSearchHorizontalMargin * 2
                    availableHeight < BottomSearchCompactHeightThreshold &&
                        availableWidth >= BottomSearchInlineMinWidth
                }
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
            val progress = state.progress.coerceIn(0f, 1f)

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
            val expandedInputHeight = maxOf(
                SearchBarDefaults.InputFieldHeight.roundToPx(),
                (16.sp.toPx() * 1.5f + 20.dp.toPx()).roundToInt()
            ).coerceAtMost(maxSafeInputHeight)

            val inlineAccessoryMeasurable = measurables.fastFirstOrNull { it.layoutId == LayoutIdInlineAccessory }
            val inlineGapPx = BottomSearchInlineAccessoryGap.roundToPx()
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
                            maxHeight = expandedInputHeight
                        )
                    )
                } else {
                    null
                }
            }

            val expandedInputWidth = if (inlineAccessoryPlaceable != null && inlineAccessoryPlaceable.width > 0) {
                (expandedRowWidth - inlineAccessoryPlaceable.width - inlineGapPx)
                    .coerceAtLeast(48.dp.roundToPx().coerceAtMost(expandedRowWidth))
            } else {
                expandedRowWidth
            }
            val isRtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
            val expandedInputLeft = if (isRtl && inlineAccessoryPlaceable != null && inlineAccessoryPlaceable.width > 0) {
                startInsetPx + horizontalMarginPx + inlineAccessoryPlaceable.width + inlineGapPx
            } else {
                startInsetPx + horizontalMarginPx
            }
            val expandedInputTop = (maxHeight - bottomInsetPx - bottomMarginPx - expandedInputHeight)
                .coerceAtLeast(topInsetPx)

            val collapsed = collapsedBoundsProvider()
            val collapsedWidth = collapsed?.width?.takeIf { it > 0 } ?: expandedInputWidth
            val collapsedHeight = collapsed?.height?.takeIf { it > 0 } ?: 48.dp.roundToPx()
            val collapsedLeft = collapsed?.left ?: expandedInputLeft
            val collapsedTop = collapsed?.top ?: (maxHeight - bottomInsetPx - bottomMarginPx - collapsedHeight)

            val currentInputWidth = lerp(collapsedWidth, expandedInputWidth, progress).coerceIn(1, maxWidth.coerceAtLeast(1))
            val currentInputHeight = lerp(collapsedHeight, expandedInputHeight, progress).coerceIn(1, maxHeight.coerceAtLeast(1))
            val currentInputLeft = lerp(collapsedLeft, expandedInputLeft, progress)
            val currentInputTop = lerp(collapsedTop, expandedInputTop, progress)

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

            val expandedFraction = ((progress - 0.02f) / 0.98f).coerceIn(0f, 1f)
            val isCollapsing = state.targetValue == SearchBarValue.Collapsed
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
                inputFieldPlaceable.placeWithLayer(currentInputLeft, currentInputTop) {
                    shadowElevation = inputShadowPx
                    shape = CircleShape
                    clip = true
                }
            }
        }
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
