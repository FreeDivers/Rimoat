package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import org.qinyan.rimoat.ui.theme.RemotePowerColors
import androidx.compose.ui.draw.clip

enum class RemoteButtonVariant { STANDARD, POWER, OUTLINED }

@Composable
fun RemoteButtonView(
    label: String,
    iconName: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onRepeat: (() -> Unit)? = null,
    isLearningMode: Boolean = false,
    variant: RemoteButtonVariant = RemoteButtonVariant.STANDARD,
    enabled: Boolean = true,
    diameter: Dp = RemoteControlSizes.RegularDiameter,
    icon: ImageVector? = null,
    accessibilityLabel: String = label,
    currentState: String? = null,
    active: Boolean? = null,
    onSelectState: (() -> Unit)? = null,
    isToggle: Boolean = active != null,
    showSelectionEntry: Boolean = false,
    onUnavailable: (() -> Unit)? = null,
    buttonId: String = "",
    builtinLabel: String? = null,
    buttonKey: ButtonKey? = null,
    labelMinHeight: Dp = RemoteControlSizes.LabelMinHeight,
    containerColor: Color? = null,
    contentColor: Color? = null,
    badge: (@Composable BoxScope.() -> Unit)? = null,
    throttleRepeat: Boolean = false,
    extraAccessibilityActions: List<CustomAccessibilityAction> = emptyList(),
    labelStyle: TextStyle? = null,
    labelTopSpacing: Dp? = null
) {
    EnsureSilentInteraction {
    ProvideStandardMotionScheme {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressProgress = remoteKeyPressProgress(isPressed && enabled)
    val pressShape = rememberInterpolatedShape(CircleShape, ExpressiveShapeTokens.KeyPressed40, pressProgress)
    val controller = rememberRemoteKeyController(
        interactionSource, enabled, isLearningMode,
        onClick = if (isLearningMode && onLongClick != null) onLongClick else onClick,
        onRepeat = onRepeat, onSelectState = onSelectState, onUnavailable = onUnavailable,
        throttleRepeat = throttleRepeat
    )
    val click = controller.click
    val spokenLabel = if (isLearningMode) stringResource(R.string.control_learn, accessibilityLabel) else accessibilityLabel
    val unavailableActionLabel = stringResource(R.string.control_unavailable_action, accessibilityLabel)
    val unavailableStateLabel = stringResource(R.string.control_unavailable)
    val reasonActionLabel = stringResource(R.string.control_show_reason)
    val toggleStateLabel = stringResource(if (active == true) R.string.control_set_on else R.string.control_set_off)
    val selectActionLabel = stringResource(R.string.control_select, accessibilityLabel)
    val repeatActionLabel = stringResource(R.string.control_repeat_action, accessibilityLabel)
    val buttonModifier = Modifier.then(controller.hapticModifier).width(diameter.coerceAtLeast(48.dp)).aspectRatio(1f)
        .remoteKeyPressScale(pressProgress)
        .clearAndSetSemantics {
            role = Role.Button
            if (!enabled && onUnavailable == null) disabled()
            contentDescription = spokenLabel
            if (enabled) onClick(action = controller.semanticsClick)
            else if (onUnavailable != null) {
                stateDescription = currentState ?: unavailableStateLabel
                onClick(unavailableActionLabel, controller.diagnose)
                customActions = listOf(CustomAccessibilityAction(reasonActionLabel, controller.showReason))
            }
            currentState?.let { stateDescription = it }
            if (active != null && !isLearningMode && isToggle) {
                role = Role.Switch
                toggleableState = ToggleableState(active)
                if (currentState == null) stateDescription = toggleStateLabel
            }
            if (enabled && !isLearningMode && onSelectState != null) {
                onLongClick(selectActionLabel, controller.selectState)
            }
            if (enabled && !isLearningMode) {
                val actions = buildList {
                    if (onRepeat != null) {
                        add(CustomAccessibilityAction(repeatActionLabel) { controller.accessibleRepeat() })
                    }
                    addAll(extraAccessibilityActions)
                }
                if (actions.isNotEmpty()) {
                    customActions = actions
                }
            }
        }
    val resolvedIcon = remember(icon, iconName, buttonKey) {
        icon ?: resolveButtonIcon(buttonKey, iconName)
    }
    val acceptsClick = enabled || onUnavailable != null
    val textKey = resolvedIcon == null
    val content: @Composable RowScope.() -> Unit = {
        RemoteKeyGlyph(label, resolvedIcon, diameter)
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        // The touch target stays square while only the visible key shape responds to pressure.
        Box(contentAlignment = Alignment.Center) {
            when {
                !enabled && onUnavailable != null -> FilledTonalButton(
                    onClick = click, modifier = buttonModifier, enabled = acceptsClick, shape = pressShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f),
                        contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)),
                    contentPadding = PaddingValues(0.dp), interactionSource = interactionSource, content = content
                )
                isLearningMode || variant == RemoteButtonVariant.OUTLINED -> OutlinedButton(
                    onClick = click, modifier = buttonModifier, enabled = enabled, shape = pressShape,
                    contentPadding = PaddingValues(0.dp), interactionSource = interactionSource, content = content
                )
                variant == RemoteButtonVariant.POWER -> Button(
                    onClick = click, modifier = buttonModifier, enabled = enabled, shape = pressShape,
                    colors = RemotePowerColors.buttonColors(),
                    contentPadding = PaddingValues(0.dp), interactionSource = interactionSource, content = content
                )
                active == true -> Button(
                    onClick = click, modifier = buttonModifier, enabled = enabled, shape = pressShape,
                    colors = if (containerColor != null || contentColor != null) {
                        ButtonDefaults.buttonColors(
                            containerColor = containerColor ?: MaterialTheme.colorScheme.primary,
                            contentColor = contentColor ?: MaterialTheme.colorScheme.onPrimary
                        )
                    } else ButtonDefaults.buttonColors(),
                    contentPadding = PaddingValues(0.dp), interactionSource = interactionSource, content = content
                )
                else -> FilledTonalButton(
                    onClick = click, modifier = buttonModifier, enabled = enabled, shape = pressShape,
                    colors = if (containerColor != null || contentColor != null) {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = containerColor ?: MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = contentColor ?: MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    } else ButtonDefaults.filledTonalButtonColors(),
                    contentPadding = PaddingValues(0.dp), interactionSource = interactionSource, content = content
                )
            }
            badge?.invoke(this)
        }
        if (!textKey && label.isNotEmpty()) {
            val compact = LocalCompactRemoteButtons.current
            val labelTopPadding = labelTopSpacing ?: RemoteControlSizes.labelTopPadding(compact)
            val resolvedLabelStyle = (labelStyle ?: MaterialTheme.typography.labelLarge)
                .copy(textDirection = TextDirection.ContentOrLtr)
            if (showSelectionEntry && onSelectState != null && enabled && !isLearningMode) {
                val selectionLabel = stringResource(R.string.control_select_current, label, accessibilityLabel)
                Box(
                    modifier = Modifier
                        .padding(top = labelTopPadding)
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { controller.selectState() }
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = selectionLabel
                            onClick(action = controller.selectState)
                        },
                    contentAlignment = Alignment.TopCenter
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            label,
                            style = resolvedLabelStyle,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f, fill = false),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            Icons.Rounded.ArrowDropDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else Box(
                Modifier.padding(top = labelTopPadding).heightIn(min = labelMinHeight),
                contentAlignment = Alignment.Center
            ) { Text(
                label,
                modifier = Modifier
                    .clearAndSetSemantics {},
                style = resolvedLabelStyle,
                textAlign = TextAlign.Center,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f),
                softWrap = true
            ) }
        }
    }
    }
    }
}

/** Icon-only remote controls retain the same haptic and learning behavior. */
@Composable
fun RemoteIconButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLearningMode: Boolean = false,
    onLearn: (() -> Unit)? = null,
    onRepeat: (() -> Unit)? = null,
    onUnavailable: (() -> Unit)? = null,
    unavailableDescription: String? = null,
    throttleRepeat: Boolean = false,
    subdued: Boolean = false
) {
    EnsureSilentInteraction {
    ProvideStandardMotionScheme {
    val interactionSource = remember { MutableInteractionSource() }
    val keyEnabled = enabled && (!isLearningMode || onLearn != null)
    val diagnostic = onUnavailable.takeUnless { isLearningMode && onLearn == null }
    val controller = rememberRemoteKeyController(
        interactionSource, keyEnabled, isLearningMode,
        onClick = if (isLearningMode) onLearn ?: {} else onClick,
        onRepeat = onRepeat, onUnavailable = diagnostic, throttleRepeat = throttleRepeat
    )
    val pressed by interactionSource.collectIsPressedAsState()
    val pressProgress = remoteKeyPressProgress(pressed && keyEnabled)
    val pressShape = rememberInterpolatedShape(CircleShape, ExpressiveShapeTokens.KeyPressed40, pressProgress)
    val spokenLabel = if (isLearningMode) stringResource(R.string.control_learn, label) else label
    val unavailableActionLabel = stringResource(R.string.control_unavailable_action, spokenLabel)
    val reasonActionLabel = stringResource(R.string.control_show_reason)
    val reasonDescription = unavailableDescription ?: stringResource(R.string.control_reason_unknown)
    val repeatActionLabel = stringResource(R.string.control_repeat_action, spokenLabel)
    val accessibleModifier = modifier.then(controller.hapticModifier).size(56.dp).clearAndSetSemantics {
        contentDescription = spokenLabel
        role = Role.Button
        if (keyEnabled) {
            onClick(action = controller.semanticsClick)
            if (!isLearningMode && onRepeat != null) {
                customActions = listOf(CustomAccessibilityAction(repeatActionLabel, controller.accessibleRepeat))
            }
        } else if (diagnostic != null) {
            stateDescription = reasonDescription
            onClick(unavailableActionLabel, controller.diagnose)
            customActions = listOf(CustomAccessibilityAction(reasonActionLabel, controller.showReason))
        } else disabled()
    }
    val content: @Composable () -> Unit = {
        Box(accessibleModifier, contentAlignment = Alignment.Center) {
            val keyModifier = Modifier.size(56.dp).remoteKeyPressScale(pressProgress)
            if (isLearningMode) OutlinedIconButton(onClick = controller.click, enabled = keyEnabled,
                modifier = keyModifier, shape = pressShape, interactionSource = interactionSource) {
                Icon(icon, contentDescription = null)
            } else FilledTonalIconButton(onClick = controller.click, enabled = keyEnabled,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = if (subdued) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (subdued) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSecondaryContainer
                ),
                modifier = keyModifier, shape = pressShape, interactionSource = interactionSource) {
                Icon(icon, contentDescription = null)
            }
            if (!keyEnabled && diagnostic != null) {
                Box(Modifier.matchParentSize().clip(CircleShape).clickable(
                    interactionSource = interactionSource, indication = null, onClick = controller.click))
            }
        }
    }
    HoldTooltip(spokenLabel, pressed, content = content)
    }
    }
}
