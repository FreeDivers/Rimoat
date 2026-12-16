@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.setValue

import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.NumpadToggle

import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.ui.components.panelKey
import org.qinyan.rimoat.ui.components.remoteButtonNumber
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.stbQuickButtons
import org.qinyan.rimoat.ui.components.streamingBoxQuickButtons
import org.qinyan.rimoat.ui.components.tvStandardButtons
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.components.RemoteFunctionGrid
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.ui.components.DpadController
import org.qinyan.rimoat.ui.components.RemoteButtonView
import org.qinyan.rimoat.ui.components.rememberInterpolatedShape
import org.qinyan.rimoat.ui.components.remoteKeyPressProgress
import org.qinyan.rimoat.ui.components.remoteKeyPressScale
import org.qinyan.rimoat.ui.components.rememberRemoteKeyController
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme

/**
 * TV, Set-Top Box, IPTV, and Streaming Box Layout:
 * Power/Source/Mute -> D-Pad -> Back/Home/Menu -> Vol & Ch -> Subtype Quick Card -> Collapsible Number Pad
 */
@androidx.annotation.VisibleForTesting
fun LazyListScope.tvRemoteItems(
    profile: RemoteProfile,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)? = null,
    isLearningMode: Boolean = false,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    morePage: Boolean = false,
    inlineExtensions: Boolean = false,
    onUnavailable: ((RemoteButton) -> Unit)? = null,
    showNumberPad: Boolean? = null,
    onNumberPadChange: ((Boolean) -> Unit)? = null,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    val applianceType = profile.effectiveApplianceType()
    val isStreamingBox = applianceType == ApplianceType.STREAMING_BOX
    val standard = tvStandardButtons(profile)
    val stbQuick = stbQuickButtons(profile)
    val streamingQuick = streamingBoxQuickButtons(profile)
    val powerBtn = standard.power
    val sourceBtn = standard.source
    val muteBtn = standard.mute
    val upBtn = standard.up
    val downBtn = standard.down
    val leftBtn = standard.left
    val rightBtn = standard.right
    val okBtn = standard.ok
    val backBtn = standard.back
    val homeBtn = standard.home
    val menuBtn = standard.menu
    val volUpBtn = standard.volUp
    val volDownBtn = standard.volDown
    val chUpBtn = standard.chUp
    val chDownBtn = standard.chDown
    val dpad = standard.dpad
    if (morePage) {
        remoteItem("tv_functions") {
            RemoteFunctionGroups(
                remoteExtraButtons(profile), onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                buttonContent = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSendButton,
                        onLearnButton = onLearnButton,
                        isLearningMode = isLearningMode,
                        onRepeatButton = onRepeatButton,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton,
                        onButtonActionMenu = onButtonActionMenu
                    )
                },
                preserveOrder = profile.panelLayout.order.isNotEmpty(),
                onUnavailable = onUnavailable
            )
        }
        return
    }

    remoteItem("tv_section_0") {
        val keys = listOfNotNull(powerBtn) + listOfNotNull(sourceBtn,muteBtn).sortedBy { profile.panelLayout.rank(panelKey(it)) }
        if (keys.isNotEmpty()) {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    keys, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                    buttonContent = { button ->
                        ControlPanelGridButton(
                            profile = profile,
                            button = button,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    },
                    onUnavailable = onUnavailable
                )
            }
            Spacer(Modifier.height(Spacing.large))
        }
    }

    remoteItem("tv_section_1") {
        val visibleDpadKeys = if (isLearningMode) {
            org.qinyan.rimoat.ui.components.DpadDirection.entries.filterTo(mutableSetOf()) { direction ->
                dpad[direction] != null || panelKey(direction.placeholderId) !in profile.panelLayout.hidden
            }
        } else {
            org.qinyan.rimoat.ui.components.DpadDirection.entries.toSet()
        }
        if ((!isLearningMode && dpad.isEmpty()) || visibleDpadKeys.isEmpty()) return@remoteItem
        val dpadPlaceholders = org.qinyan.rimoat.ui.components.DpadDirection.entries.associateWith { direction ->
            dpad[direction] ?: direction.placeholderButton(stringResource(direction.labelRes))
        }
        // 2. D-Pad Controller
        DpadController(
            onUnavailable = onUnavailable?.let { explain -> { direction ->
                explain(dpadPlaceholders.getValue(direction))
            } },
            onRepeat = { direction -> dpad[direction]?.let { onRepeatButton?.invoke(it) } },
            onUp = { upBtn?.let { onSendButton(it) } },
            onDown = { downBtn?.let { onSendButton(it) } },
            onLeft = { leftBtn?.let { onSendButton(it) } },
            onRight = { rightBtn?.let { onSendButton(it) } },
            onOk = { okBtn?.takeIf { it.hasSignal }?.let(onSendButton) },
            isLearningMode = isLearningMode,
            availableKeys = dpad.filterValues { it.hasSignal }.keys,
            visibleKeys = visibleDpadKeys,
            onLearn = onLearnButton?.let { learn -> { direction ->
                learn(dpadPlaceholders.getValue(direction))
            } }
        )

        Spacer(modifier = Modifier.height(Spacing.large))

    }

    remoteItem("tv_section_2") {
        val keys = listOfNotNull(backBtn,homeBtn,menuBtn).sortedBy { profile.panelLayout.rank(panelKey(it)) }
        if (keys.isNotEmpty()) {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    keys, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                    buttonContent = { button ->
                        ControlPanelGridButton(
                            profile = profile,
                            button = button,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    },
                    onUnavailable = onUnavailable
                )
            }
            Spacer(Modifier.height(Spacing.large))
        }
    }

    remoteItem("tv_section_3") {
        val showVolumeRocker = volUpBtn != null || volDownBtn != null
        val showChannelRocker = (chUpBtn != null || chDownBtn != null) && (
            !isStreamingBox || isLearningMode || chUpBtn?.hasSignal == true || chDownBtn?.hasSignal == true
        )
        if (!showVolumeRocker && !showChannelRocker) return@remoteItem
        // 4. Dual Pill Rockers: Volume & Channel (Streaming boxes omit empty channel rockers)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)
        ) {
            if (showVolumeRocker) {
                TvRockerCard(
                    modifier = Modifier.weight(1f).widthIn(max = 148.dp),
                    profile = profile,
                    topLabel = stringResource(R.string.screen_volume_up),
                    topIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                    topButton = volUpBtn,
                    bottomLabel = stringResource(R.string.screen_volume_down),
                    bottomIcon = Icons.AutoMirrored.Rounded.VolumeDown,
                    bottomButton = volDownBtn,
                    onSendButton = onSendButton,
                    onLearnButton = onLearnButton,
                    isLearningMode = isLearningMode,
                    onRepeatButton = onRepeatButton,
                    onUnavailable = onUnavailable,
                    onInspectInvalidButton = onInspectInvalidButton,
                    onButtonActionMenu = onButtonActionMenu
                )
            }

            if (showChannelRocker) {
                TvRockerCard(
                    modifier = Modifier.weight(1f).widthIn(max = 148.dp),
                    profile = profile,
                    topLabel = stringResource(R.string.screen_channel_up),
                    topIcon = Icons.Rounded.KeyboardArrowUp,
                    topButton = chUpBtn,
                    bottomLabel = stringResource(R.string.screen_channel_down),
                    bottomIcon = Icons.Rounded.KeyboardArrowDown,
                    bottomButton = chDownBtn,
                    onSendButton = onSendButton,
                    onLearnButton = onLearnButton,
                    isLearningMode = isLearningMode,
                    onRepeatButton = onRepeatButton,
                    onUnavailable = onUnavailable,
                    onInspectInvalidButton = onInspectInvalidButton,
                    onButtonActionMenu = onButtonActionMenu
                )
            }
        }

        Spacer(modifier = Modifier.height(Spacing.large))
    }

    if (!stbQuick.isEmpty) {
        remoteItem("stb_quick_card") {
            StbQuickSectionCard(
                profile = profile,
                colorKeys = stbQuick.colorKeys,
                programQuick = stbQuick.programQuick,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(modifier = Modifier.height(Spacing.large))
        }
    }

    if (streamingQuick.isNotEmpty()) {
        remoteItem("streaming_quick_card") {
            SectionedRemoteKeyCard(
                profile = profile,
                titleRes = R.string.control_panel_group_media_transport,
                buttons = streamingQuick,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(modifier = Modifier.height(Spacing.large))
        }
    }

    // Keep every configured key accessible, including brand-specific functions.
    val numericIds = (0..9).mapNotNull { number -> profile.buttons.firstOrNull { remoteButtonNumber(it) == number }?.id }.toSet()
    val extraButtons = if (inlineExtensions) remoteExtraButtons(profile) else emptyList()
    remoteItem("tv_numpad") {
        val hasNumpad = numericIds.isNotEmpty() || isLearningMode
        if (!hasNumpad && extraButtons.isEmpty()) return@remoteItem
        if (hasNumpad) {
        var localNumberPad by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        val showNumpad = showNumberPad ?: localNumberPad
        val numpadAnchor = rememberExpandScrollAnchor()
        // 5. Collapsible Numpad Toggle
        NumpadToggle(showNumpad, modifier = Modifier.expandScrollAnchor(numpadAnchor)) {
            onNumberPadChange?.invoke(it) ?: run { localNumberPad = it }
        }
        ExpandSection(visible = showNumpad, revealOnExpand = true, anchor = numpadAnchor) {
            Surface(
                shape = ExpressiveShapeTokens.NumberPad,
                color = ExpressiveSurface.card,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val numRows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("", "0", "")
                    )
                    for (row in numRows) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            for (num in row) {
                                if (num.isNotEmpty()) {
                                    val numBtn = profile.buttons.firstOrNull { remoteButtonNumber(it) == num.toInt() }
                                        ?: RemoteButton(id = "num_$num", label = num)
                                    ControlPanelStandaloneButton(
                                        profile = profile,
                                        button = numBtn,
                                        label = num,
                                        iconName = null,
                                        onSendButton = { if (numBtn.hasSignal) onSendButton(numBtn) },
                                        onRepeatButton = onRepeatButton,
                                        onUnavailable = onUnavailable,
                                        onLearnButton = onLearnButton,
                                        onInspectInvalidButton = onInspectInvalidButton,
                                        onButtonActionMenu = onButtonActionMenu,
                                        isLearningMode = isLearningMode,
                                        modifier = Modifier.width(56.dp),
                                        diameter = 56.dp
                                    )
                                } else {
                                    Spacer(modifier = Modifier.width(56.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        if (extraButtons.isNotEmpty()) {
            if (hasNumpad) Spacer(modifier = Modifier.height(Spacing.large))
            RemoteKeyCard {
                RemoteFunctionGrid(
                    extraButtons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                    buttonContent = { button ->
                        ControlPanelGridButton(
                            profile = profile,
                            button = button,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    },
                    onUnavailable = onUnavailable
                )
            }
        }
    }

}

@Composable
internal fun TvRockerCard(
    modifier: Modifier,
    profile: RemoteProfile,
    topLabel: String,
    topIcon: ImageVector,
    topButton: RemoteButton?,
    bottomLabel: String,
    bottomIcon: ImageVector,
    bottomButton: RemoteButton?,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    EnsureSilentInteraction {
        ProvideStandardMotionScheme {
            Surface(
                shape = ExpressiveShapeTokens.Rocker,
                color = ExpressiveSurface.card,
                modifier = modifier.clip(ExpressiveShapeTokens.Rocker)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (topButton != null) {
                        TvRockerHalf(
                            profile = profile,
                            label = topLabel,
                            icon = topIcon,
                            button = topButton,
                            isTop = true,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    }
                    if (topButton != null && bottomButton != null) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 24.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                        )
                    }
                    if (bottomButton != null) {
                        TvRockerHalf(
                            profile = profile,
                            label = bottomLabel,
                            icon = bottomIcon,
                            button = bottomButton,
                            isTop = false,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    }
                }
            }
        }
    }
}

private val TvRockerTopShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp, bottomStart = 12.dp, bottomEnd = 12.dp)
private val TvRockerBottomShape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 32.dp, bottomEnd = 32.dp)

@Composable
private fun TvRockerHalf(
    profile: RemoteProfile,
    label: String,
    icon: ImageVector,
    button: RemoteButton,
    isTop: Boolean,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    val enabled = isLearningMode || button.hasSignal
    val isInvalid = !isLearningMode && button.hasSignal && profile.resolveMatchConclusion(button).isInvalid
    val acceptsClick = enabled || onUnavailable != null
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressProgress = remoteKeyPressProgress(pressed && enabled)
    val controller = rememberRemoteKeyController(
        interactionSource = interactionSource,
        enabled = enabled,
        learning = isLearningMode,
        onClick = when {
            isLearningMode && onLearnButton != null -> ({ onLearnButton(button) })
            isInvalid && onInspectInvalidButton != null -> ({ onInspectInvalidButton(button) })
            else -> ({ onSendButton(button) })
        },
        onRepeat = if (isInvalid && onInspectInvalidButton != null) null else onRepeatButton?.let { action -> { action(button) } },
        onUnavailable = onUnavailable?.let { explain -> { explain(button) } }
    )
    val spokenLabel = if (isLearningMode) stringResource(R.string.control_learn, label) else label
    val unavailableActionLabel = stringResource(R.string.control_unavailable_action, label)
    val reasonActionLabel = stringResource(R.string.control_show_reason)
    val repeatActionLabel = stringResource(R.string.control_repeat_action, label)
    val invalidStateLabel = if (isInvalid) stringResource(R.string.match_key_state_invalid) else null
    val inspectActionLabel = if (isInvalid && onInspectInvalidButton != null) {
        stringResource(R.string.match_action_inspect_key)
    } else null
    val manageActionLabel = if (!isLearningMode && onButtonActionMenu != null) {
        stringResource(R.string.button_action_menu_a11y, label)
    } else null
    val contentColor = when {
        isLearningMode -> MaterialTheme.colorScheme.primary
        enabled -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val restingShape = if (isTop) TvRockerTopShape else TvRockerBottomShape
    val pressShape = rememberInterpolatedShape(restingShape, ExpressiveShapeTokens.Tile20, pressProgress)
    Surface(
        onClick = controller.click,
        enabled = acceptsClick,
        interactionSource = interactionSource,
        shape = pressShape,
        color = Color.Transparent,
        border = if (isLearningMode) BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)) else null,
        modifier = controller.hapticModifier
            .fillMaxWidth()
            .then(if (isLearningMode) Modifier.padding(6.dp) else Modifier)
            .remoteKeyPressScale(pressProgress)
            .clearAndSetSemantics {
                role = Role.Button
                if (!enabled && onUnavailable == null) disabled()
                contentDescription = spokenLabel
                invalidStateLabel?.let { stateDescription = it }
                if (enabled) {
                    onClick(action = controller.semanticsClick)
                    val actions = buildList {
                        if (!isLearningMode && !isInvalid && onRepeatButton != null) {
                            add(CustomAccessibilityAction(repeatActionLabel) { controller.accessibleRepeat() })
                        }
                        if (inspectActionLabel != null && onInspectInvalidButton != null) {
                            add(CustomAccessibilityAction(inspectActionLabel) {
                                onInspectInvalidButton(button)
                                true
                            })
                        }
                        if (manageActionLabel != null && onButtonActionMenu != null) {
                            add(CustomAccessibilityAction(manageActionLabel) {
                                onButtonActionMenu(button)
                                true
                            })
                        }
                    }
                    if (actions.isNotEmpty()) customActions = actions
                } else if (onUnavailable != null) {
                    onClick(unavailableActionLabel, controller.diagnose)
                    val actions = buildList {
                        add(CustomAccessibilityAction(reasonActionLabel, controller.showReason))
                        if (manageActionLabel != null && onButtonActionMenu != null) {
                            add(CustomAccessibilityAction(manageActionLabel) {
                                onButtonActionMenu(button)
                                true
                            })
                        }
                    }
                    customActions = actions
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
            ) {
                Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(26.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.clearAndSetSemantics {}
                )
            }
            if (isInvalid) {
                ControlPanelInvalidKeyBadge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 8.dp, end = 8.dp)
                )
            }
        }
    }
}
