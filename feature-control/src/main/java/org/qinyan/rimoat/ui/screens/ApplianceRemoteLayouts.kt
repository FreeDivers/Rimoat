@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.ApplianceControlSection
import org.qinyan.rimoat.ui.components.DpadController
import org.qinyan.rimoat.ui.components.DpadDirection
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.NumpadToggle
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.RemoteControlSizes
import org.qinyan.rimoat.ui.components.RemoteEmptyState
import org.qinyan.rimoat.ui.components.RemoteFunctionGrid
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.groupedApplianceButtons
import org.qinyan.rimoat.ui.components.isPowerKey
import org.qinyan.rimoat.ui.components.lightApplianceButtons
import org.qinyan.rimoat.ui.components.mediaApplianceButtons
import org.qinyan.rimoat.ui.components.projectorApplianceButtons
import org.qinyan.rimoat.ui.components.remoteButtonNumber
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing

/** Dispatches non-AC static remote panels by resolved [ApplianceType]. */
internal fun LazyListScope.dispatchStaticRemoteItems(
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
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    when (profile.effectiveApplianceType()) {
        ApplianceType.TV,
        ApplianceType.SET_TOP_BOX,
        ApplianceType.IPTV,
        ApplianceType.STREAMING_BOX -> tvRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            showNumberPad = showNumberPad,
            onNumberPadChange = onNumberPadChange,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
        ApplianceType.AUDIO,
        ApplianceType.DVD -> mediaRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            showNumberPad = showNumberPad,
            onNumberPadChange = onNumberPadChange,
            onStartLearning = onStartLearning,
            onEdit = onEdit,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
        ApplianceType.PROJECTOR -> projectorRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            showNumberPad = showNumberPad,
            onNumberPadChange = onNumberPadChange,
            onStartLearning = onStartLearning,
            onEdit = onEdit,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
        ApplianceType.LIGHT -> lightRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            showNumberPad = showNumberPad,
            onNumberPadChange = onNumberPadChange,
            onStartLearning = onStartLearning,
            onEdit = onEdit,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
        ApplianceType.FAN,
        ApplianceType.AIR_PURIFIER,
        ApplianceType.WATER_HEATER,
        ApplianceType.ROBOT_VACUUM -> groupedApplianceRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            showNumberPad = showNumberPad,
            onNumberPadChange = onNumberPadChange,
            onStartLearning = onStartLearning,
            onEdit = onEdit,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
        ApplianceType.AC,
        ApplianceType.CAMERA,
        ApplianceType.CUSTOM -> genericRemoteItems(
            profile = profile,
            onSendButton = onSendButton,
            onLearnButton = onLearnButton,
            isLearningMode = isLearningMode,
            onRepeatButton = onRepeatButton,
            morePage = morePage,
            inlineExtensions = inlineExtensions,
            onUnavailable = onUnavailable,
            onStartLearning = onStartLearning,
            onEdit = onEdit,
            onInspectInvalidButton = onInspectInvalidButton,
            onButtonActionMenu = onButtonActionMenu
        )
    }
}

@Composable
internal fun StbQuickSectionCard(
    profile: RemoteProfile,
    colorKeys: List<RemoteButton>,
    programQuick: List<RemoteButton>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    if (colorKeys.isEmpty() && programQuick.isEmpty()) return
    RemoteKeyCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (colorKeys.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        text = stringResource(R.string.control_panel_group_color_keys),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    AdaptiveColorKeyGrid(
                        profile = profile,
                        buttons = colorKeys,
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
            if (colorKeys.isNotEmpty() && programQuick.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
            if (programQuick.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        text = stringResource(R.string.control_panel_group_program_quick),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    RemoteFunctionGrid(
                        programQuick, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
}

/** Displays 4 STB color keys in one row when space permits, wrapping smoothly on 320dp or 200% font scale. */
@Composable
private fun AdaptiveColorKeyGrid(
    profile: RemoteProfile,
    buttons: List<RemoteButton>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    val labels = buttons.map { localizedButtonLabel(it) }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minCell = remember(labels, style, density.density, density.fontScale, measurer) {
            labels.maxOfOrNull { label ->
                with(density) { measurer.measure(label, style, maxLines = 1).size.width.toDp() }
            }?.coerceAtLeast(RemoteControlSizes.RegularDiameter) ?: RemoteControlSizes.RegularDiameter
        }
        val gap = RemoteControlSizes.ColumnGap
        val columns = (minOf(4, buttons.size) downTo 1).firstOrNull { count ->
            (maxWidth - gap * (count - 1)) / count >= minCell + 4.dp
        } ?: 1
        Column(verticalArrangement = Arrangement.spacedBy(RemoteControlSizes.RowGap)) {
            buttons.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    row.forEach { button ->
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
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun SectionedRemoteKeyCard(
    profile: RemoteProfile,
    @StringRes titleRes: Int,
    buttons: List<RemoteButton>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    if (buttons.isEmpty()) return
    RemoteKeyCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader(
                text = stringResource(titleRes),
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            RemoteFunctionGrid(
                buttons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

@Composable
internal fun MultiSectionRemoteKeyCard(
    profile: RemoteProfile,
    sections: List<ApplianceControlSection>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    val nonEmpty = sections.filter { it.buttons.isNotEmpty() }
    if (nonEmpty.isEmpty()) return
    RemoteKeyCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            nonEmpty.forEachIndexed { index, section ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(
                        text = stringResource(section.titleRes),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    RemoteFunctionGrid(
                        section.buttons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
}

@Composable
internal fun ApplianceDpad(
    directions: Map<DpadDirection, RemoteButton>,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?
) {
    val dpadPlaceholders = DpadDirection.entries.associateWith { direction ->
        directions[direction] ?: direction.placeholderButton(stringResource(direction.labelRes))
    }
    DpadController(
        onUnavailable = onUnavailable?.let { explain -> { direction -> explain(dpadPlaceholders.getValue(direction)) } },
        onRepeat = { direction -> directions[direction]?.let { onRepeatButton?.invoke(it) } },
        onUp = { directions[DpadDirection.UP]?.let(onSendButton) },
        onDown = { directions[DpadDirection.DOWN]?.let(onSendButton) },
        onLeft = { directions[DpadDirection.LEFT]?.let(onSendButton) },
        onRight = { directions[DpadDirection.RIGHT]?.let(onSendButton) },
        onOk = { directions[DpadDirection.OK]?.let(onSendButton) },
        isLearningMode = isLearningMode,
        availableKeys = directions.filterValues { it.hasSignal }.keys,
        onLearn = onLearnButton?.let { learn -> { direction -> learn(dpadPlaceholders.getValue(direction)) } }
    )
}

@Composable
internal fun CollapsibleNumberPadCard(
    profile: RemoteProfile,
    numbers: List<RemoteButton>,
    showNumberPad: Boolean?,
    onNumberPadChange: ((Boolean) -> Unit)?,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: ((RemoteButton) -> Unit)?,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    if (numbers.isEmpty()) return
    val sortedNumbers = remember(numbers) {
        numbers.sortedBy { remoteButtonNumber(it)?.let { n -> if (n == 0) 10 else n } ?: 99 }
    }
    var localExpanded by rememberSaveable(profile.id) { mutableStateOf(false) }
    val expanded = showNumberPad ?: localExpanded
    val anchor = rememberExpandScrollAnchor()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        NumpadToggle(expanded, modifier = Modifier.expandScrollAnchor(anchor)) {
            onNumberPadChange?.invoke(it) ?: run { localExpanded = it }
        }
        ExpandSection(visible = expanded, revealOnExpand = true, anchor = anchor) {
            Surface(
                shape = ExpressiveShapeTokens.NumberPad,
                color = ExpressiveSurface.card,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            ) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(Spacing.medium)) {
                    val columns = ((maxWidth.value + 16f) / 72f).toInt().coerceIn(1, 3)
                    val trailingZero = columns == 3 && sortedNumbers.size == 10 &&
                        remoteButtonNumber(sortedNumbers.last()) == 0
                    val rows: List<List<RemoteButton?>> = if (trailingZero) {
                        sortedNumbers.dropLast(1).chunked(3) + listOf(listOf(null, sortedNumbers.last(), null))
                    } else {
                        sortedNumbers.chunked(columns)
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        rows.forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                                row.forEach { button ->
                                    if (button == null) {
                                        Spacer(Modifier.width(56.dp))
                                    } else {
                                        ControlPanelStandaloneButton(
                                            profile = profile,
                                            button = button,
                                            onSendButton = onSendButton,
                                            onLearnButton = onLearnButton,
                                            isLearningMode = isLearningMode,
                                            onRepeatButton = onRepeatButton,
                                            onUnavailable = onUnavailable,
                                            onInspectInvalidButton = onInspectInvalidButton,
                                            onButtonActionMenu = onButtonActionMenu,
                                            modifier = Modifier.width(56.dp),
                                            diameter = 56.dp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Audio / Amplifier and DVD dedicated portrait layout. */
internal fun LazyListScope.mediaRemoteItems(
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
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("media_more") {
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
    if (profile.buttons.isEmpty()) {
        remoteItem("media_empty") { RemoteEmptyState(onStartLearning, onEdit, isLearningMode) }
        return
    }

    val media = mediaApplianceButtons(profile)
    if (media.header.isNotEmpty()) {
        remoteItem("media_header") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    media.header, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

    if (media.volUp != null || media.volDown != null) {
        remoteItem("media_volume") {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TvRockerCard(
                    modifier = Modifier.widthIn(min = 128.dp, max = 160.dp),
                    profile = profile,
                    topLabel = stringResource(R.string.screen_volume_up),
                    topIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                    topButton = media.volUp,
                    bottomLabel = stringResource(R.string.screen_volume_down),
                    bottomIcon = Icons.AutoMirrored.Rounded.VolumeDown,
                    bottomButton = media.volDown,
                    onSendButton = onSendButton,
                    onLearnButton = onLearnButton,
                    isLearningMode = isLearningMode,
                    onRepeatButton = onRepeatButton,
                    onUnavailable = onUnavailable,
                    onInspectInvalidButton = onInspectInvalidButton,
                    onButtonActionMenu = onButtonActionMenu
                )
            }
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (media.transport.isNotEmpty()) {
        remoteItem("media_transport") {
            SectionedRemoteKeyCard(
                profile = profile,
                titleRes = R.string.control_panel_group_media_transport,
                buttons = media.transport,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (media.hasFullDpad) {
        remoteItem("media_dpad") {
            ApplianceDpad(
                directions = media.dpad,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (media.navigation.isNotEmpty()) {
        remoteItem("media_nav") {
            SectionedRemoteKeyCard(
                profile = profile,
                titleRes = R.string.control_navigation_group,
                buttons = media.navigation,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (media.fallbackMain.isNotEmpty()) {
        remoteItem("media_fallback") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    media.fallbackMain, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

    if (media.numbers.isNotEmpty()) {
        remoteItem("media_numbers") {
            CollapsibleNumberPadCard(
                profile = profile,
                numbers = media.numbers,
                showNumberPad = showNumberPad,
                onNumberPadChange = onNumberPadChange,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    val extras = if (inlineExtensions) remoteExtraButtons(profile) else emptyList()
    if (extras.isNotEmpty()) {
        remoteItem("media_inline_extras") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    extras, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

/** Projector dedicated portrait layout with Focus +/- and Zoom/Picture adjustment card. */
internal fun LazyListScope.projectorRemoteItems(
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
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("projector_more") {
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
    if (profile.buttons.isEmpty()) {
        remoteItem("projector_empty") { RemoteEmptyState(onStartLearning, onEdit, isLearningMode) }
        return
    }

    val pjt = projectorApplianceButtons(profile)
    if (pjt.header.isNotEmpty()) {
        remoteItem("projector_header") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    pjt.header, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

    if (pjt.focus.isNotEmpty() || pjt.zoomAndPicture.isNotEmpty()) {
        remoteItem("projector_optics") {
            val opticSections = buildList {
                if (pjt.focus.isNotEmpty()) {
                    add(ApplianceControlSection(R.string.control_panel_group_focus, pjt.focus))
                }
                if (pjt.zoomAndPicture.isNotEmpty()) {
                    add(ApplianceControlSection(R.string.control_panel_group_zoom_picture, pjt.zoomAndPicture))
                }
            }
            MultiSectionRemoteKeyCard(
                profile = profile,
                sections = opticSections,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (pjt.hasFullDpad) {
        remoteItem("projector_dpad") {
            ApplianceDpad(
                directions = pjt.dpad,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (pjt.navigation.isNotEmpty()) {
        remoteItem("projector_nav") {
            SectionedRemoteKeyCard(
                profile = profile,
                titleRes = R.string.control_navigation_group,
                buttons = pjt.navigation,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (pjt.volUp != null || pjt.volDown != null) {
        remoteItem("projector_volume") {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TvRockerCard(
                    modifier = Modifier.widthIn(min = 128.dp, max = 160.dp),
                    profile = profile,
                    topLabel = stringResource(R.string.screen_volume_up),
                    topIcon = Icons.AutoMirrored.Rounded.VolumeUp,
                    topButton = pjt.volUp,
                    bottomLabel = stringResource(R.string.screen_volume_down),
                    bottomIcon = Icons.AutoMirrored.Rounded.VolumeDown,
                    bottomButton = pjt.volDown,
                    onSendButton = onSendButton,
                    onLearnButton = onLearnButton,
                    isLearningMode = isLearningMode,
                    onRepeatButton = onRepeatButton,
                    onUnavailable = onUnavailable,
                    onInspectInvalidButton = onInspectInvalidButton,
                    onButtonActionMenu = onButtonActionMenu
                )
            }
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (pjt.fallbackMain.isNotEmpty()) {
        remoteItem("projector_fallback") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    pjt.fallbackMain, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

    if (pjt.numbers.isNotEmpty()) {
        remoteItem("projector_numbers") {
            CollapsibleNumberPadCard(
                profile = profile,
                numbers = pjt.numbers,
                showNumberPad = showNumberPad,
                onNumberPadChange = onNumberPadChange,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    val extras = if (inlineExtensions) remoteExtraButtons(profile) else emptyList()
    if (extras.isNotEmpty()) {
        remoteItem("projector_inline_extras") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    extras, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

/** Light / Switch dedicated portrait layout highlighting power switch, dimming, and mode/color. */
internal fun LazyListScope.lightRemoteItems(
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
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("light_more") {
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
    if (profile.buttons.isEmpty()) {
        remoteItem("light_empty") { RemoteEmptyState(onStartLearning, onEdit, isLearningMode) }
        return
    }

    val light = lightApplianceButtons(profile)
    if (light.power.isNotEmpty()) {
        remoteItem("light_power") {
            RemoteKeyCard {
                if (light.power.size == 1) {
                    val onlyPower = light.power.single()
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ControlPanelStandaloneButton(
                            profile = profile,
                            button = onlyPower,
                            iconName = "power",
                            onSendButton = onSendButton,
                            onUnavailable = onUnavailable,
                            onRepeatButton = onRepeatButton,
                            onLearnButton = onLearnButton,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu,
                            isLearningMode = isLearningMode,
                            variant = RemoteButtonVariant.POWER,
                            diameter = RemoteControlSizes.PowerDiameter
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionHeader(
                            text = stringResource(R.string.control_panel_group_light_power),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        RemoteFunctionGrid(
                            light.power, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (light.brightness.isNotEmpty() || light.modeAndColor.isNotEmpty()) {
        remoteItem("light_adjust") {
            val sections = buildList {
                if (light.brightness.isNotEmpty() && light.modeAndColor.isNotEmpty()) {
                    add(ApplianceControlSection(R.string.control_brightness, light.brightness))
                    add(ApplianceControlSection(R.string.control_mode_group, light.modeAndColor))
                } else {
                    add(
                        ApplianceControlSection(
                            R.string.control_panel_group_light_adjust,
                            light.brightness + light.modeAndColor
                        )
                    )
                }
            }
            MultiSectionRemoteKeyCard(
                profile = profile,
                sections = sections,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (light.hasFullDpad) {
        remoteItem("light_dpad") {
            ApplianceDpad(
                directions = light.dpad,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (light.fallbackMain.isNotEmpty()) {
        remoteItem("light_fallback") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    light.fallbackMain, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

    if (light.numbers.isNotEmpty()) {
        remoteItem("light_numbers") {
            CollapsibleNumberPadCard(
                profile = profile,
                numbers = light.numbers,
                showNumberPad = showNumberPad,
                onNumberPadChange = onNumberPadChange,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    val extras = if (inlineExtensions) remoteExtraButtons(profile) else emptyList()
    if (extras.isNotEmpty()) {
        remoteItem("light_inline_extras") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    extras, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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

/**
 * Functional grouped portrait layout for Fan, Air Purifier, Water Heater, and Robot Vacuum.
 */
internal fun LazyListScope.groupedApplianceRemoteItems(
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
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    if (morePage) {
        remoteItem("grouped_more") {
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
    if (profile.buttons.isEmpty()) {
        remoteItem("grouped_empty") { RemoteEmptyState(onStartLearning, onEdit, isLearningMode) }
        return
    }

    val grouped = groupedApplianceButtons(profile)
    val extras = if (inlineExtensions) remoteExtraButtons(profile) else emptyList()

    if (grouped.power.isNotEmpty()) {
        remoteItem("grouped_power") {
            RemoteKeyCard {
                if (grouped.power.size == 1 && grouped.power.single().isPowerKey()) {
                    val onlyPower = grouped.power.single()
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ControlPanelStandaloneButton(
                            profile = profile,
                            button = onlyPower,
                            iconName = "power",
                            onSendButton = onSendButton,
                            onUnavailable = onUnavailable,
                            onRepeatButton = onRepeatButton,
                            onLearnButton = onLearnButton,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu,
                            isLearningMode = isLearningMode,
                            variant = RemoteButtonVariant.POWER,
                            diameter = RemoteControlSizes.PowerDiameter
                        )
                    }
                } else {
                    RemoteFunctionGrid(
                        grouped.power, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
            if (grouped.hasFullDpad || grouped.sections.isNotEmpty() || grouped.fallbackMain.isNotEmpty() ||
                grouped.numbers.isNotEmpty() || extras.isNotEmpty()
            ) {
                Spacer(Modifier.height(Spacing.large))
            }
        }
    }

    if (grouped.hasFullDpad) {
        remoteItem("grouped_dpad") {
            ApplianceDpad(
                directions = grouped.dpad,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable
            )
            Spacer(Modifier.height(Spacing.large))
        }
    }

    if (grouped.sections.isNotEmpty()) {
        remoteItem("grouped_sections") {
            MultiSectionRemoteKeyCard(
                profile = profile,
                sections = grouped.sections,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            if (grouped.numbers.isNotEmpty() || extras.isNotEmpty()) {
                Spacer(Modifier.height(Spacing.large))
            }
        }
    } else if (grouped.fallbackMain.isNotEmpty()) {
        remoteItem("grouped_fallback") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    grouped.fallbackMain, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
            if (grouped.numbers.isNotEmpty() || extras.isNotEmpty()) {
                Spacer(Modifier.height(Spacing.large))
            }
        }
    }

    if (grouped.numbers.isNotEmpty()) {
        remoteItem("grouped_numbers") {
            CollapsibleNumberPadCard(
                profile = profile,
                numbers = grouped.numbers,
                showNumberPad = showNumberPad,
                onNumberPadChange = onNumberPadChange,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                isLearningMode = isLearningMode,
                onRepeatButton = onRepeatButton,
                onUnavailable = onUnavailable,
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            if (extras.isNotEmpty()) Spacer(Modifier.height(Spacing.large))
        }
    }

    if (extras.isNotEmpty()) {
        remoteItem("grouped_inline_extras") {
            RemoteKeyCard {
                RemoteFunctionGrid(
                    extras, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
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
