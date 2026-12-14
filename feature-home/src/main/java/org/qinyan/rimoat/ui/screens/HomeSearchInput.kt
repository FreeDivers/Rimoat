@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import org.qinyan.rimoat.ui.components.ActionIconButton

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpandedHomeSearchInputField(
    searchBarState: SearchBarState,
    textFieldState: TextFieldState,
    searchPlaceholder: String,
    clearSearchLabel: String,
    collapsedCapsuleColor: Color,
    expandedCapsuleColor: Color,
    expandedStartInset: Dp,
    endTextPadding: Dp,
    expandedInputHeightPx: () -> Int,
    currentInputHeightPx: () -> Float,
    collapsedMetricsProvider: () -> CollapsedSearchMetrics?,
    isExitingSearchForNavigation: Boolean,
    isImeOpen: () -> Boolean,
    onBackClick: (SoftwareKeyboardController?, View, () -> Boolean) -> Unit
) {
    val backLabel = stringResource(R.string.screen_back)
    val dialogKeyboard = LocalSoftwareKeyboardController.current
    val dialogView = LocalView.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dirSign = if (isRtl) -1f else 1f
    val fieldMetrics = remember(density, expandedStartInset) {
        object {
            var rootCoords: LayoutCoordinates? = null
            var iconCenterOffsetPx: Float = with(density) { 28.dp.toPx() }
            var placeholderStartOffsetPx: Float = with(density) { expandedStartInset.toPx() }
        }
    }

    LaunchedEffect(searchBarState.targetValue) {
        if (searchBarState.targetValue == SearchBarValue.Collapsed) {
            // Hide IME on the Dialog's own window while keeping the text input session intact;
            // clearing focus early tears down InputConnection mid-hide and flickers the IME.
            hideDialogKeyboard(dialogKeyboard, dialogView)
        }
    }

    val transparentInputFieldColors = SearchBarDefaults.inputFieldColors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent
    )
    val hiddenCursorInputFieldColors = SearchBarDefaults.inputFieldColors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        cursorColor = Color.Transparent
    )
    val showCursor by remember(searchBarState, isExitingSearchForNavigation) {
        derivedStateOf {
            !isExitingSearchForNavigation &&
                searchBarState.targetValue == SearchBarValue.Expanded &&
                searchBarState.progress >= 0.85f
        }
    }
    val isCollapsingWithQuery by remember(searchBarState, textFieldState) {
        derivedStateOf {
            searchBarState.targetValue == SearchBarValue.Collapsed &&
                textFieldState.text.isNotEmpty()
        }
    }
    val effectiveColors = when {
        isCollapsingWithQuery -> {
            val queryAlpha = collapsingQueryTextAlpha(
                searchBarExpandedFraction(searchBarState.progress)
            )
            SearchBarDefaults.inputFieldColors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedTextColor = transparentInputFieldColors.focusedTextColor.copy(alpha = queryAlpha),
                unfocusedTextColor = transparentInputFieldColors.unfocusedTextColor.copy(alpha = queryAlpha),
                cursorColor = Color.Transparent
            )
        }
        showCursor -> transparentInputFieldColors
        else -> hiddenCursorInputFieldColors
    }

    Box(
        modifier = Modifier.drawBehind {
            val fraction = searchBarExpandedFraction(searchBarState.progress)
            val radius = size.height / 2f
            drawRoundRect(
                color = lerpColor(collapsedCapsuleColor, expandedCapsuleColor, fraction),
                cornerRadius = CornerRadius(radius, radius)
            )
        },
        propagateMinConstraints = true
    ) {
        Layout(
            modifier = Modifier.onGloballyPositioned { fieldMetrics.rootCoords = it },
            content = {
                SearchBarDefaults.InputField(
                    textFieldState = textFieldState,
                    searchBarState = searchBarState,
                    onSearch = { hideDialogKeyboard(dialogKeyboard, dialogView) },
                    modifier = Modifier.testTag("home_search_expanded_input"),
                    colors = effectiveColors,
                    placeholder = {
                        Box(
                            modifier = Modifier
                                .wrapContentHeight(unbounded = true)
                                .onGloballyPositioned { coords ->
                                    val root = fieldMetrics.rootCoords?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                    if (coords.isAttached) {
                                        val pos = root.localPositionOf(coords, Offset.Zero)
                                        fieldMetrics.placeholderStartOffsetPx = if (isRtl) {
                                            root.size.width - (pos.x + coords.size.width)
                                        } else {
                                            pos.x
                                        }
                                    }
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = searchPlaceholder,
                                modifier = Modifier
                                    .graphicsLayer {
                                        val f = searchBarExpandedFraction(searchBarState.progress)
                                        val collapsedMetrics = collapsedMetricsProvider()
                                        val targetStart = collapsedMetrics?.placeholderStartOffsetPx
                                        if (targetStart != null) {
                                            translationX = lerp(
                                                (targetStart - fieldMetrics.placeholderStartOffsetPx) * dirSign,
                                                0f,
                                                f
                                            )
                                        } else if (collapsedMetrics != null) {
                                            alpha = f
                                        }
                                    }
                                    .testTag("home_search_expanded_placeholder"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    leadingIcon = {
                        ActionIconButton(
                            label = backLabel,
                            onClick = {
                                onBackClick(dialogKeyboard, dialogView, isImeOpen)
                            }
                        ) {
                            Box(
                                modifier = Modifier.onGloballyPositioned { coords ->
                                    val root = fieldMetrics.rootCoords?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                    if (coords.isAttached) {
                                        val pos = root.localPositionOf(coords, Offset.Zero)
                                        val cx = pos.x + coords.size.width / 2f
                                        fieldMetrics.iconCenterOffsetPx = if (isRtl) root.size.width - cx else cx
                                    }
                                },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        val f = searchBarExpandedFraction(searchBarState.progress)
                                        val collapsedIconCenter = collapsedMetricsProvider()?.iconCenterOffsetPx
                                        if (collapsedIconCenter != null) {
                                            translationX = lerp(
                                                (collapsedIconCenter - fieldMetrics.iconCenterOffsetPx) * dirSign,
                                                0f,
                                                f
                                            )
                                        }
                                        val iconScale = lerp(20f / 24f, 1f, f)
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.graphicsLayer {
                                            val f = searchBarExpandedFraction(searchBarState.progress)
                                            alpha = (1f - f * 2f).coerceIn(0f, 1f)
                                            rotationZ = lerp(0f, 24f, f)
                                        }
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = null,
                                        modifier = Modifier.graphicsLayer {
                                            val f = searchBarExpandedFraction(searchBarState.progress)
                                            alpha = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
                                            rotationZ = lerp(-24f, 0f, f)
                                        }
                                    )
                                }
                            }
                        }
                    },
                    trailingIcon = if (textFieldState.text.isNotEmpty()) {
                        {
                            ActionIconButton(
                                label = clearSearchLabel,
                                modifier = Modifier.graphicsLayer {
                                    val fraction = searchBarExpandedFraction(searchBarState.progress)
                                    alpha = if (isCollapsingWithQuery) {
                                        collapsingQueryTextAlpha(fraction)
                                    } else {
                                        fraction
                                    }
                                },
                                onClick = { textFieldState.clearText() }
                            ) {
                                Icon(Icons.Rounded.Clear, contentDescription = null)
                            }
                        }
                    } else {
                        null
                    }
                )
                if (isCollapsingWithQuery) {
                    val startPaddingDp = with(density) { fieldMetrics.placeholderStartOffsetPx.toDp() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startPaddingDp, end = endTextPadding)
                            .clearAndSetSemantics {}
                            .graphicsLayer {
                                val f = searchBarExpandedFraction(searchBarState.progress)
                                val collapsedMetrics = collapsedMetricsProvider()
                                val targetStart = collapsedMetrics?.placeholderStartOffsetPx
                                if (targetStart != null) {
                                    translationX = lerp(
                                        (targetStart - fieldMetrics.placeholderStartOffsetPx) * dirSign,
                                        0f,
                                        f
                                    )
                                }
                                alpha = if (collapsedMetrics != null && targetStart == null) {
                                    collapsingPlaceholderAlpha(f) * f
                                } else {
                                    collapsingPlaceholderAlpha(f)
                                }
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = searchPlaceholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = transparentInputFieldColors.unfocusedPlaceholderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        ) { measurables, constraints ->
            val targetHeight = maxOf(constraints.maxHeight, expandedInputHeightPx()).coerceAtLeast(1)
            val childConstraints = Constraints.fixed(constraints.maxWidth, targetHeight)
            val placeables = measurables.map { it.measure(childConstraints) }
            val capsuleHeight = currentInputHeightPx().takeIf { it > 0f } ?: constraints.maxHeight.toFloat()
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEach { placeable ->
                    val exactY = (capsuleHeight - placeable.height) / 2f
                    val placedY = exactY.roundToInt()
                    placeable.placeRelativeWithLayer(0, placedY) {
                        translationY = exactY - placedY
                    }
                }
            }
        }
    }
}

private fun searchBarExpandedFraction(progress: Float): Float =
    ((progress - SEARCH_BAR_EXPANDED_THRESHOLD) / (1f - SEARCH_BAR_EXPANDED_THRESHOLD)).coerceIn(0f, 1f)

private fun collapsingQueryTextAlpha(expandedFraction: Float): Float =
    ((expandedFraction - 0.45f) / 0.55f).coerceIn(0f, 1f)

private fun collapsingPlaceholderAlpha(expandedFraction: Float): Float =
    ((0.55f - expandedFraction) / 0.55f).coerceIn(0f, 1f)
