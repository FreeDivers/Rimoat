@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.theme.StandardMotionScheme
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.components.rememberSegmentedExpressiveShape
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuGroup
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuPopup
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.cardBrandLabel
import org.qinyan.rimoat.ui.components.CategoryIconBadge
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Label
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.delay
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteCardContent(
    name: String,
    icon: ImageVector,
    room: String,
    visibleBrand: String?,
    isFavorite: Boolean,
    modifier: Modifier = Modifier,
    reserveFavoriteSpace: Boolean = true,
    textColumnModifier: Modifier = Modifier,
    titleContent: (@Composable () -> Unit)? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingAction: @Composable () -> Unit
) {
    val subtitle = when {
        room.isNotBlank() && visibleBrand != null -> stringResource(R.string.screen_remote_room_brand, room, visibleBrand)
        room.isNotBlank() -> room
        else -> visibleBrand.orEmpty()
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CategoryIconBadge(icon, highlighted = isFavorite)

        Spacer(modifier = Modifier.width(Spacing.large))

        Column(
            modifier = textColumnModifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (titleContent != null) {
                titleContent()
            } else {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = titleColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = true
                )
            }
            if (subtitle.isNotEmpty()) {
                val hasRoom = room.isNotBlank()
                val hasBrand = visibleBrand != null
                if (hasRoom && hasBrand) {
                    FlowRow(
                        modifier = Modifier.clearAndSetSemantics { contentDescription = subtitle },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.MeetingRoom, null, Modifier.size(14.dp), tint = subtitleColor)
                            Text(
                                room,
                                style = MaterialTheme.typography.bodySmall,
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Label, null, Modifier.size(14.dp), tint = subtitleColor)
                            Text(
                                visibleBrand,
                                style = MaterialTheme.typography.bodySmall,
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.clearAndSetSemantics { contentDescription = subtitle },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            if (hasRoom) Icons.Rounded.MeetingRoom else Icons.Rounded.Label,
                            null,
                            Modifier.size(14.dp),
                            tint = subtitleColor
                        )
                        Text(
                            if (hasRoom) room else visibleBrand.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = subtitleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (reserveFavoriteSpace) {
            // Keep the title column stable when the favorite state changes.
            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                if (isFavorite) Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = stringResource(R.string.screen_favorited),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.width(Spacing.small))
        }

        trailingAction()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteCard(
    remote: RemoteProfile,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onEditName: () -> Unit = {},
    onEditRoom: () -> Unit = {},
    onEditBrand: () -> Unit = {},
    onExport: () -> Unit = {},
    index: Int = 0,
    count: Int = 1,
    catalogBrand: IrBrand? = null,
    modifier: Modifier = Modifier,
    highlightLanding: Boolean = false,
    onLandingHighlightFinished: () -> Unit = {}
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cardShape = rememberSegmentedExpressiveShape(interactionSource, index, count)
    val highlightFraction = rememberLandingHighlightFraction(
        remoteId = remote.id,
        highlightLanding = highlightLanding,
        onLandingHighlightFinished = onLandingHighlightFinished
    )
    val containerColor = lerp(ExpressiveSurface.card, MaterialTheme.colorScheme.primaryContainer, highlightFraction)
    val titleColor = lerp(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onPrimaryContainer, highlightFraction)
    val subtitleColor = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onPrimaryContainer, highlightFraction)
    var showActions by remember { mutableStateOf(false) }
    // Observe in-place locale changes even when the card has no room stringResource call.
    LocalConfiguration.current
    val visibleBrand = remote.cardBrandLabel(catalogBrand, LocalContext.current)
    Card(
        onClick = onClick,
        shape = cardShape,
        interactionSource = interactionSource,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = titleColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp, pressedElevation = 0.dp,
            focusedElevation = 0.dp, hoveredElevation = 0.dp, draggedElevation = 0.dp),
        modifier = modifier.fillMaxWidth()) {
        RemoteCardContent(
            name = remote.name,
            icon = getCategoryIcon(remote),
            room = remote.room,
            visibleBrand = visibleBrand,
            isFavorite = remote.isFavorite,
            titleColor = titleColor,
            subtitleColor = subtitleColor
        ) {
            RemoteCardOverflowMenuButton(
                remoteName = remote.name,
                isFavorite = remote.isFavorite,
                expanded = showActions,
                onExpandedChange = { showActions = it },
                onToggleFavorite = onToggleFavorite,
                onEditName = onEditName,
                onEditRoom = onEditRoom,
                onEditBrand = onEditBrand,
                onExport = onExport,
                onDelete = onDelete
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteGridCardContent(
    name: String,
    icon: ImageVector,
    room: String,
    visibleBrand: String?,
    isFavorite: Boolean,
    modifier: Modifier = Modifier,
    showRoom: Boolean = true,
    showBrand: Boolean = true,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingAction: @Composable () -> Unit
) {
    val motion = AppMotion.current
    val displayedRoom = room.takeIf { showRoom && it.isNotBlank() }.orEmpty()
    val displayedBrand = visibleBrand?.takeIf { showBrand }
    val subtitle = when {
        displayedRoom.isNotEmpty() && displayedBrand != null ->
            stringResource(R.string.screen_remote_room_brand, displayedRoom, displayedBrand)
        displayedRoom.isNotEmpty() -> displayedRoom
        else -> displayedBrand.orEmpty()
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 152.dp)
            .padding(bottom = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 6.dp),
            verticalAlignment = Alignment.Top
        ) {
            CategoryIconBadge(
                icon = icon,
                highlighted = isFavorite,
                modifier = Modifier.padding(top = 10.dp)
            )
            Spacer(modifier = Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    visible = isFavorite,
                    enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(
                        animationSpec = motion.fastSpatialSpec(),
                        initialScale = 0.6f
                    ),
                    exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(
                        animationSpec = AppMotion.compactLayoutSpatialSpec(),
                        targetScale = 0.7f
                    )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = stringResource(R.string.screen_favorited),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                trailingAction()
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                softWrap = true
            )
            if (subtitle.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.clearAndSetSemantics { contentDescription = subtitle },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (displayedRoom.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.MeetingRoom, null, Modifier.size(14.dp), tint = subtitleColor)
                            Text(
                                text = displayedRoom,
                                style = MaterialTheme.typography.bodySmall,
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    displayedBrand?.let { brand ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Label, null, Modifier.size(14.dp), tint = subtitleColor)
                            Text(
                                text = brand,
                                style = MaterialTheme.typography.bodySmall,
                                color = subtitleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RemoteGridCard(
    remote: RemoteProfile,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onEditName: () -> Unit = {},
    onEditRoom: () -> Unit = {},
    onEditBrand: () -> Unit = {},
    onExport: () -> Unit = {},
    catalogBrand: IrBrand? = null,
    showRoom: Boolean = true,
    showBrand: Boolean = true,
    modifier: Modifier = Modifier,
    highlightLanding: Boolean = false,
    onLandingHighlightFinished: () -> Unit = {}
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressProgress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = StandardMotionScheme.fastSpatialSpec(),
        label = "RemoteGridCardPress"
    )
    val cardShape = rememberExpressiveShape(
        interactionSource = interactionSource,
        restingShape = ExpressiveShapeTokens.Tile20,
        pressedShape = RoundedCornerShape(ExpressiveShapeTokens.LargeContainerRadius),
        animationSpec = StandardMotionScheme.defaultSpatialSpec()
    )
    val highlightFraction = rememberLandingHighlightFraction(
        remoteId = remote.id,
        highlightLanding = highlightLanding,
        onLandingHighlightFinished = onLandingHighlightFinished
    )
    val containerColor = lerp(ExpressiveSurface.card, MaterialTheme.colorScheme.primaryContainer, highlightFraction)
    val titleColor = lerp(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onPrimaryContainer, highlightFraction)
    val subtitleColor = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onPrimaryContainer, highlightFraction)
    var showActions by remember { mutableStateOf(false) }
    val manageLabel = stringResource(R.string.screen_manage_name, remote.name)
    // Observe in-place locale changes even when the card has no room stringResource call.
    LocalConfiguration.current
    val visibleBrand = remote.cardBrandLabel(catalogBrand, context)

    Surface(
        shape = cardShape,
        color = containerColor,
        contentColor = titleColor,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val scale = lerpFloat(1f, 0.98f, pressProgress)
                scaleX = scale
                scaleY = scale
            }
            .clip(cardShape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
                onLongClickLabel = manageLabel,
                onLongClick = {
                    HapticHelper.performSelection(context = context)
                    showActions = true
                }
            )
    ) {
        RemoteGridCardContent(
            name = remote.name,
            icon = getCategoryIcon(remote),
            room = remote.room,
            visibleBrand = visibleBrand,
            isFavorite = remote.isFavorite,
            showRoom = showRoom,
            showBrand = showBrand,
            titleColor = titleColor,
            subtitleColor = subtitleColor
        ) {
            RemoteCardOverflowMenuButton(
                remoteName = remote.name,
                isFavorite = remote.isFavorite,
                expanded = showActions,
                onExpandedChange = { showActions = it },
                onToggleFavorite = onToggleFavorite,
                onEditName = onEditName,
                onEditRoom = onEditRoom,
                onEditBrand = onEditBrand,
                onExport = onExport,
                onDelete = onDelete,
                iconTint = subtitleColor
            )
        }
    }
}

@Composable
private fun rememberLandingHighlightFraction(
    remoteId: String,
    highlightLanding: Boolean,
    onLandingHighlightFinished: () -> Unit
): Float {
    val context = LocalContext.current
    val latestHighlightFinished by rememberUpdatedState(onLandingHighlightFinished)
    val highlightProgress = remember(remoteId) { Animatable(0f) }
    var highlightArmed by remember(remoteId) { mutableStateOf(false) }
    LaunchedEffect(highlightLanding) {
        if (highlightLanding) {
            val systemScale = runCatching {
                Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            }.getOrDefault(1f)
            val composeScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (systemScale == 0f || composeScale == 0f) {
                highlightProgress.snapTo(0f)
                highlightArmed = true
                latestHighlightFinished()
            } else {
                highlightProgress.snapTo(1f)
                highlightArmed = true
                try {
                    val holdMs = (320f * composeScale).roundToLong()
                    if (holdMs > 0L) delay(holdMs)
                    highlightProgress.animateTo(0f, AppMotion.highlightEffectsSpec())
                } finally {
                    latestHighlightFinished()
                }
            }
        } else {
            highlightArmed = false
            if (highlightProgress.value != 0f) highlightProgress.snapTo(0f)
        }
    }
    return when {
        !highlightLanding -> 0f
        !highlightArmed -> 1f
        else -> highlightProgress.value.coerceIn(0f, 1f)
    }
}

private val RemoteMenuShadowMargin = 16.dp
private val RemoteMenuEdgeMargin = 8.dp
private val RemoteMenuSubmenuGap = 8.dp
private val RemoteMenuVerticalGap = 4.dp
private val RemoteMenuEstimatedParentWidth = 176.dp
private val RemoteMenuEstimatedSubmenuWidth = 128.dp

private class RemoteCardCascadingMenuPositionProvider(
    private val density: Density,
    private val openAbove: Boolean,
    private val submenuOnEnd: Boolean,
    private val stackVertically: Boolean,
    private val verticalGap: Dp = RemoteMenuVerticalGap,
    private val shadowMargin: Dp = RemoteMenuShadowMargin,
    private val horizontalEdgeMargin: Dp = RemoteMenuEdgeMargin,
    private val verticalEdgeMargin: Dp = RemoteMenuEdgeMargin
) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(
        TransformOrigin(
            pivotFractionX = if (!stackVertically && submenuOnEnd) 0f else 1f,
            pivotFractionY = if (openAbove) 1f else 0f
        )
    )
        private set

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val gapPx = with(density) { verticalGap.roundToPx() }
        val shadowPx = with(density) { shadowMargin.roundToPx() }
        val horizontalMarginPx = with(density) { horizontalEdgeMargin.roundToPx() }
        val verticalMarginPx = with(density) { verticalEdgeMargin.roundToPx() }
        val estimatedParentPx = with(density) { RemoteMenuEstimatedParentWidth.roundToPx() }

        val desiredX = if (!stackVertically && submenuOnEnd) {
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right - estimatedParentPx - shadowPx
            } else {
                anchorBounds.left + estimatedParentPx + shadowPx - popupContentSize.width
            }
        } else {
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right + shadowPx - popupContentSize.width
            } else {
                anchorBounds.left - shadowPx
            }
        }
        val minX = (horizontalMarginPx - shadowPx).coerceAtLeast(0)
        val maxX = (windowSize.width - horizontalMarginPx + shadowPx - popupContentSize.width)
            .coerceAtLeast(minX)
        val x = desiredX.coerceIn(minX, maxX)

        val desiredY = if (openAbove) {
            anchorBounds.top - gapPx + shadowPx - popupContentSize.height
        } else {
            anchorBounds.bottom + gapPx - shadowPx
        }
        val minY = (verticalMarginPx - shadowPx).coerceAtLeast(0)
        val maxY = (windowSize.height - verticalMarginPx + shadowPx - popupContentSize.height)
            .coerceAtLeast(minY)
        val y = desiredY.coerceIn(minY, maxY)

        val pivotX = if (popupContentSize.width > 0) {
            ((anchorBounds.center.x - x).toFloat() / popupContentSize.width.toFloat()).coerceIn(0f, 1f)
        } else {
            if (layoutDirection == LayoutDirection.Ltr) 1f else 0f
        }
        transformOrigin = TransformOrigin(pivotX, if (openAbove) 1f else 0f)
        return IntOffset(x, y)
    }
}

@Composable
private fun RemoteCardOverflowMenuButton(
    remoteName: String,
    isFavorite: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onToggleFavorite: () -> Unit,
    onEditName: () -> Unit,
    onEditRoom: () -> Unit,
    onEditBrand: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    iconTint: Color = Color.Unspecified
) {
    val motion = AppMotion.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val popupExpanded = isLifecycleResumed() && expanded

    var actionAfterDismiss by remember { mutableStateOf<(() -> Unit)?>(null) }
    var editSubmenuOpen by remember { mutableStateOf(false) }
    var displayedSubmenuOpen by remember { mutableStateOf(false) }
    var anchorBoundsInWindow by remember { mutableStateOf<IntRect?>(null) }

    LaunchedEffect(popupExpanded) {
        if (!popupExpanded) {
            editSubmenuOpen = false
        }
    }
    if (popupExpanded) {
        displayedSubmenuOpen = editSubmenuOpen
    }

    val closeWithAction: (() -> Unit) -> Unit = { action ->
        if (expanded) {
            actionAfterDismiss = action
            onExpandedChange(false)
        }
    }

    val screenWidthDp = configuration.screenWidthDp.dp
    val screenHeightDp = configuration.screenHeightDp.dp
    val stackSubmenuVertically = screenWidthDp < 360.dp || density.fontScale >= 1.6f
    val measuredAnchor = anchorBoundsInWindow

    val submenuOnEnd = remember(measuredAnchor, screenWidthDp, layoutDirection, density, stackSubmenuVertically) {
        if (stackSubmenuVertically || measuredAnchor == null) {
            false
        } else {
            val spaceAtEnd = with(density) {
                if (layoutDirection == LayoutDirection.Ltr) {
                    screenWidthDp - measuredAnchor.right.toDp() - RemoteMenuEdgeMargin
                } else {
                    measuredAnchor.left.toDp() - RemoteMenuEdgeMargin
                }
            }
            spaceAtEnd >= RemoteMenuEstimatedSubmenuWidth + RemoteMenuSubmenuGap
        }
    }

    val openAbove = remember(measuredAnchor, screenHeightDp, density, stackSubmenuVertically) {
        if (measuredAnchor == null) {
            false
        } else {
            val spaceBelow = with(density) {
                screenHeightDp - measuredAnchor.bottom.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
            }
            val spaceAbove = with(density) {
                measuredAnchor.top.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
            }
            val neededHeight = if (stackSubmenuVertically) 420.dp else 260.dp
            spaceBelow < neededHeight && spaceAbove > spaceBelow
        }
    }

    val availableVisualWidth = remember(measuredAnchor, screenWidthDp, layoutDirection, density, stackSubmenuVertically, submenuOnEnd) {
        val rawWidth = if (stackSubmenuVertically) {
            (screenWidthDp - RemoteMenuEdgeMargin * 2).coerceAtMost(280.dp)
        } else if (measuredAnchor != null) {
            with(density) {
                if (submenuOnEnd) {
                    val leftEdge = (measuredAnchor.right.toDp() - RemoteMenuEstimatedParentWidth)
                        .coerceAtLeast(RemoteMenuEdgeMargin)
                    screenWidthDp - leftEdge - RemoteMenuEdgeMargin
                } else if (layoutDirection == LayoutDirection.Ltr) {
                    measuredAnchor.right.toDp() - RemoteMenuEdgeMargin
                } else {
                    screenWidthDp - measuredAnchor.left.toDp() - RemoteMenuEdgeMargin
                }
            }
        } else {
            screenWidthDp - RemoteMenuEdgeMargin * 2
        }
        rawWidth.coerceIn(200.dp, 400.dp)
    }

    val availableVisualHeight = remember(measuredAnchor, screenHeightDp, density, openAbove) {
        val rawHeight = if (measuredAnchor != null) {
            with(density) {
                if (openAbove) {
                    measuredAnchor.top.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
                } else {
                    screenHeightDp - measuredAnchor.bottom.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
                }
            }
        } else {
            screenHeightDp - 120.dp
        }
        rawHeight.coerceIn(200.dp, 460.dp)
    }

    val parentMaxWidth = if (stackSubmenuVertically) {
        availableVisualWidth
    } else {
        (availableVisualWidth * 0.56f).coerceAtLeast(156.dp)
    }

    val targetOpenArrowAngle = when {
        stackSubmenuVertically && openAbove -> -90f
        stackSubmenuVertically -> 90f
        submenuOnEnd -> 0f
        else -> 180f
    }

    val popupPositionProvider = remember(density, openAbove, submenuOnEnd, stackSubmenuVertically) {
        RemoteCardCascadingMenuPositionProvider(
            density = density,
            openAbove = openAbove,
            submenuOnEnd = submenuOnEnd,
            stackVertically = stackSubmenuVertically
        )
    }

    val editInteraction = remember { MutableInteractionSource() }
    val editHovered by editInteraction.collectIsHoveredAsState()
    LaunchedEffect(editHovered, popupExpanded) {
        if (popupExpanded && editHovered) {
            editSubmenuOpen = true
        }
    }
    val editArrowRotation by animateFloatAsState(
        targetValue = if (popupExpanded && editSubmenuOpen) targetOpenArrowAngle else 0f,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "RemoteEditSubmenuArrow"
    )

    val manageLabel = stringResource(R.string.screen_manage_name, remoteName)
    Box(
        modifier = Modifier.onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            val intBounds = IntRect(
                left = bounds.left.toInt(),
                top = bounds.top.toInt(),
                right = bounds.right.toInt(),
                bottom = bounds.bottom.toInt()
            )
            if (intBounds.width > 0 && intBounds.height > 0) {
                anchorBoundsInWindow = intBounds
            }
        }
    ) {
        ActionIconButton(manageLabel, onClick = { onExpandedChange(true) }) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = manageLabel,
                tint = if (iconTint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else iconTint
            )
        }
        ExpressiveDropdownMenuPopup(
            expanded = popupExpanded,
            onDismissRequest = { onExpandedChange(false) },
            popupPositionProvider = popupPositionProvider
        ) {
            // DropdownMenuPopup keeps its content alive for the exit transition.
            // Apply mutations only after it leaves composition: reordering a
            // favorite must not move the anchor or change a fading menu's text.
            DisposableEffect(Unit) {
                onDispose {
                    val action = actionAfterDismiss
                    actionAfterDismiss = null
                    action?.invoke()
                }
            }
            val popupWidth = availableVisualWidth + RemoteMenuShadowMargin * 2
            val popupHeight = availableVisualHeight + RemoteMenuShadowMargin * 2
            val submenuOrigin = when {
                stackSubmenuVertically && openAbove -> TransformOrigin(0.5f, 1f)
                stackSubmenuVertically -> TransformOrigin(0.5f, 0f)
                submenuOnEnd -> TransformOrigin(0f, if (openAbove) 1f else 0f)
                else -> TransformOrigin(1f, if (openAbove) 1f else 0f)
            }
            val contentAlignment = when {
                stackSubmenuVertically && openAbove -> Alignment.BottomEnd
                stackSubmenuVertically -> Alignment.TopEnd
                submenuOnEnd && openAbove -> Alignment.BottomStart
                submenuOnEnd -> Alignment.TopStart
                openAbove -> Alignment.BottomEnd
                else -> Alignment.TopEnd
            }

            val parentMenuColumn: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .widthIn(max = parentMaxWidth)
                        .width(IntrinsicSize.Max)
                        .pointerInput(Unit) { detectTapGestures { } },
                    verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)
                ) {
                    ExpressiveDropdownMenuGroup(index = 0, count = 2) {
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onToggleFavorite) },
                            text = { Text(if (isFavorite) stringResource(R.string.screen_unfavorite) else stringResource(R.string.screen_favorite)) },
                            index = 0,
                            count = 3,
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                                    contentDescription = null
                                )
                            }
                        )
                        ExpressiveSelectableMenuItem(
                            selected = popupExpanded && editSubmenuOpen,
                            onClick = { editSubmenuOpen = !editSubmenuOpen },
                            text = { Text(stringResource(R.string.screen_edit)) },
                            index = 1,
                            count = 3,
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                            selectedLeadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowRight,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(MenuDefaults.TrailingIconSize)
                                        .graphicsLayer { rotationZ = editArrowRotation }
                                )
                            },
                            interactionSource = editInteraction,
                            modifier = Modifier.testTag("remote_menu_edit")
                        )
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onExport) },
                            text = { Text(stringResource(R.string.screen_export_remote)) },
                            index = 2,
                            count = 3,
                            leadingIcon = { Icon(Icons.Rounded.Upload, contentDescription = null) }
                        )
                    }
                    ExpressiveDropdownMenuGroup(index = 1, count = 2) {
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onDelete) },
                            text = { Text(stringResource(R.string.screen_trash_remote)) },
                            index = 0,
                            count = 1,
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.error,
                                leadingIconColor = MaterialTheme.colorScheme.error
                            ),
                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) }
                        )
                    }
                }
            }

            val submenuAnimatedHost: @Composable (Modifier) -> Unit = { hostModifier ->
                AnimatedContent(
                    targetState = displayedSubmenuOpen,
                    modifier = hostModifier,
                    contentAlignment = contentAlignment,
                    transitionSpec = {
                        val enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(
                            initialScale = 0.92f,
                            transformOrigin = submenuOrigin,
                            animationSpec = AppMotion.menuEnterSpatialSpec()
                        )
                        val exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(
                            targetScale = 0.92f,
                            transformOrigin = submenuOrigin,
                            animationSpec = AppMotion.compactLayoutSpatialSpec()
                        )
                        (enter togetherWith exit).using(null)
                    },
                    label = "RemoteEditSubmenuTransition"
                ) { showSubmenu ->
                    if (showSubmenu) {
                        val scrollState = rememberScrollState()
                        Box(
                            modifier = Modifier
                                .padding(
                                    start = if (!stackSubmenuVertically && submenuOnEnd) RemoteMenuSubmenuGap else 0.dp,
                                    end = if (!stackSubmenuVertically && !submenuOnEnd) RemoteMenuSubmenuGap else 0.dp,
                                    top = if (stackSubmenuVertically && !openAbove) RemoteMenuSubmenuGap else 0.dp,
                                    bottom = if (stackSubmenuVertically && openAbove) RemoteMenuSubmenuGap else 0.dp
                                )
                                .pointerInput(Unit) { detectTapGestures { } }
                        ) {
                            ExpressiveDropdownMenuGroup(
                                index = 0,
                                count = 1,
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .testTag("remote_menu_edit_submenu"),
                                contentModifier = Modifier
                                    .heightIn(max = availableVisualHeight)
                                    .verticalScroll(scrollState)
                            ) {
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditName) },
                                    text = { Text(stringResource(R.string.screen_name)) },
                                    index = 0,
                                    count = 3,
                                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                    modifier = Modifier.testTag("remote_menu_edit_name")
                                )
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditRoom) },
                                    text = { Text(stringResource(R.string.screen_room)) },
                                    index = 1,
                                    count = 3,
                                    leadingIcon = { Icon(Icons.Rounded.MeetingRoom, contentDescription = null) },
                                    modifier = Modifier.testTag("remote_menu_edit_room")
                                )
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditBrand) },
                                    text = { Text(stringResource(R.string.screen_brand)) },
                                    index = 2,
                                    count = 3,
                                    leadingIcon = { Icon(Icons.Rounded.Label, contentDescription = null) },
                                    modifier = Modifier.testTag("remote_menu_edit_brand")
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.size(width = popupWidth, height = popupHeight)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { onExpandedChange(false) }
                        }
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(RemoteMenuShadowMargin),
                    contentAlignment = contentAlignment
                ) {
                    when {
                        stackSubmenuVertically && openAbove -> {
                            Column(horizontalAlignment = Alignment.End) {
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                                parentMenuColumn()
                            }
                        }
                        stackSubmenuVertically -> {
                            Column(horizontalAlignment = Alignment.End) {
                                parentMenuColumn()
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            }
                        }
                        submenuOnEnd -> {
                            Row(verticalAlignment = if (openAbove) Alignment.Bottom else Alignment.Top) {
                                parentMenuColumn()
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            }
                        }
                        else -> {
                            Row(verticalAlignment = if (openAbove) Alignment.Bottom else Alignment.Top) {
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                                parentMenuColumn()
                            }
                        }
                    }
                }
            }
        }
    }
}
