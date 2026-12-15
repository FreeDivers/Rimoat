@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.tooling.preview.Preview
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import org.qinyan.rimoat.ui.viewmodel.AcControlState
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.Spacing

internal data class RemotePaneButtons(
    val primary: List<RemoteButton>,
    val common: List<RemoteButton>,
    val numbers: List<RemoteButton>,
    val extensions: List<RemoteButton>
)

/** Every configured key has one location; missing standard controls use the existing key order. */
internal fun remotePaneButtons(profile: RemoteProfile): RemotePaneButtons {
    val buttons = profile.buttons.distinctBy { it.id }
    val numeric = buttons.filter { remoteButtonNumber(it) != null }
    if (profile.category == DeviceCategory.TV) {
        val standard = tvStandardButtons(profile)
        val primary = (standard.dpadButtons +
            standard.navigation.sortedBy { profile.panelLayout.rank(panelKey(it)) }).distinctBy { it.id }
        val primaryIds = primary.map { it.id }.toSet()
        val common = (listOfNotNull(standard.power) +
            listOfNotNull(standard.source, standard.mute).sortedBy { profile.panelLayout.rank(panelKey(it)) } +
            standard.rockers).distinctBy { it.id }.filter { it.id !in primaryIds }
        val commonIds = common.map { it.id }.toSet()
        val numbers = numeric.filter { it.id !in primaryIds && it.id !in commonIds }
        val used = primaryIds + commonIds + numbers.map { it.id }
        if (primary.isNotEmpty()) return RemotePaneButtons(primary, common, numbers, buttons.filter { it.id !in used })
    } else {
        val power = buttons.firstOrNull { it.isPowerKey() }
        val directions = genericDirectionButtons(buttons)
        val primary = if (profile.category == DeviceCategory.FAN) {
            listOfNotNull(
                power,
                buttons.firstOrNull {
                    it != power && (it.key in setOf(ButtonKey.FAN_SPEED, ButtonKey.AIRFLOW) ||
                        (it.key == null && "speed" in it.id.lowercase()))
                }
            )
        } else listOfNotNull(power) + if (directions.keys.containsAll(DpadDirection.cardinal)) directions.values else emptyList()
        if (primary.isNotEmpty()) {
            val remaining = buttons.filter { it !in primary && it !in numeric }
            return RemotePaneButtons(
                primary.distinctBy { it.id },
                remaining.take(MAIN_PANEL_KEY_COUNT),
                numeric.filter { it !in primary },
                remaining.drop(MAIN_PANEL_KEY_COUNT)
            )
        }
    }
    val nonNumeric = buttons.filter { it !in numeric }
    val split = ((nonNumeric.size + 1) / 2).coerceAtLeast(1)
    return RemotePaneButtons(nonNumeric.take(split), emptyList(), numeric, nonNumeric.drop(split))
}

@Composable
private fun tvLearningProfile(profile: RemoteProfile): RemoteProfile {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(profile, configuration) {
        val standard = tvStandardButtons(profile)
        val directions = DpadDirection.entries
            .filter { direction -> standard.dpadButton(direction) == null && panelKey(direction.placeholderId) !in profile.panelLayout.hidden }
            .map { direction -> direction.placeholderButton(context.getString(direction.labelRes)) }
        val numbers = (0..9).mapNotNull { number ->
            if (profile.buttons.any { remoteButtonNumber(it) == number } || "key:num_$number" in profile.panelLayout.hidden ||
                "key:tv_num_$number" in profile.panelLayout.hidden) null
            else RemoteButton("num_$number", "$number")
        }
        profile.copy(buttons = profile.buttons + directions + numbers)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LandscapeRemotePanel(
    profile: RemoteProfile,
    acState: AcControlState,
    isDemonstrating: Boolean,
    availableAcActions: Set<AcAction>,
    unavailableReasons: Map<AcAction, AcUnavailableReason>,
    isLearningMode: Boolean,
    isTransmitting: Boolean,
    selectedPage: Int,
    onPageSelected: (Int) -> Unit,
    showNumberPad: Boolean,
    onNumberPadChange: (Boolean) -> Unit,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: (RemoteButton) -> Unit,
    onRepeatButton: (RemoteButton) -> Unit,
    onUnavailable: (RemoteButton, AcUnavailableReason) -> Unit,
    onTogglePower: () -> Unit,
    onTempUp: () -> Unit,
    onTempDown: () -> Unit,
    onCycleMode: () -> Unit,
    onCycleWind: () -> Unit,
    onAction: (AcAction, Int) -> Unit,
    onLoadChoices: suspend (AcAction) -> List<AcStateChoice>,
    onSelectChoice: (AcStateChoice) -> Unit,
    onResend: () -> Unit,
    onPreset: (AcSettings) -> Unit,
    transmitterType: TransmitterType,
    singleConfiguredKey: Boolean = profile.buttons.size == 1,
    primaryScroll: ScrollState = rememberScrollState(),
    secondaryScroll: ScrollState = rememberScrollState(),
    controls: AcPanelControls = rememberAcPanelControls(profile, availableAcActions, isLearningMode),
    onStartLearning: () -> Unit = {},
    onEdit: () -> Unit = {},
    onOverlayOpenChanged: (Boolean) -> Unit = {},
    isPendingConfirmation: Boolean = false,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    resolvedAcState: ResolvedAcControlState? = null,
    onOpenAcSyncSheet: (() -> Unit)? = null,
    onRetryPendingAcSave: (() -> Unit)? = null
) {
    val acPanel = profile.hasAcControlPanel()
    val dynamicAc = acPanel && !profile.useStaticAcButtons && profile.acProtocolId != null
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val explain: (RemoteButton) -> Unit = { onUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) }
    val acContent: @Composable (AcLayoutPart) -> Unit = { part ->
        AcRemoteLayout(
            profile = profile, controls = controls, acState = acState, isDemonstrating = isDemonstrating,
            onTogglePower = onTogglePower, onTempUp = onTempUp, onTempDown = onTempDown,
            onCycleMode = onCycleMode, onCycleWind = onCycleWind, availableActions = availableAcActions,
            onAction = onAction, onSendButton = onSendButton, onLoadChoices = onLoadChoices,
            onSelectChoice = onSelectChoice, onLearnButton = onLearnButton, isLearningMode = isLearningMode,
            isTransmitting = isTransmitting,
            onRepeatButton = onRepeatButton, part = part, unavailableReasons = unavailableReasons,
            onUnavailable = onUnavailable,
            onOverlayOpenChanged = onOverlayOpenChanged,
            isPendingConfirmation = isPendingConfirmation,
            onInspectInvalidButton = onInspectInvalidButton,
            resolvedAcState = resolvedAcState,
            onOpenSyncSheet = onOpenAcSyncSheet,
            onRetryPendingSave = onRetryPendingAcSave
        )
    }
    CompositionLocalProvider(LocalCompactRemoteButtons provides true) {
        if (acPanel) {
            TwoPaneLayout(primary = {
                PanelScroll("remote_primary", primaryScroll) {
                    acContent(AcLayoutPart.TEMPERATURE)
                    if (dynamicAc && !isLearningMode) AcPresetCard(profile, onResend, onPreset)
                }
            }, secondary = {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val availableHeight = maxHeight
                    val paneWidth = maxWidth
                    val mainActions = remember(controls) {
                        val main = setOf(AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION)
                        controls.actions.filter { it in main }
                    }
                    val mainItems = remember(mainActions, dynamicAc, configuration) {
                        mainActions.map { action ->
                            ExtensionLayoutItem(
                                label = context.getString(action.labelRes),
                                hasSelectionEntry = dynamicAc && AcStateChoice.forAction(action).isNotEmpty()
                            )
                        }
                    }
                    val extensionItems = remember(profile, controls, dynamicAc, configuration) {
                        val main = setOf(AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION)
                        controls.actions.filter { it !in main }.map { action ->
                            ExtensionLayoutItem(
                                label = context.getString(action.labelRes),
                                hasSelectionEntry = dynamicAc && AcStateChoice.forAction(action).isNotEmpty()
                            )
                        } + acRawExtensionButtons(profile).map {
                            ExtensionLayoutItem(localizedAcRawButtonLabel(it, context))
                        }
                    }
                    val commonHeight = compactCardHeight(mainItems, paneWidth)
                    val remainingHeight = (availableHeight - commonHeight - 16.dp).coerceAtLeast(0.dp)
                    val inline = extensionItems.isNotEmpty() &&
                        compactExtensionsFit(listOf(extensionItems), paneWidth, remainingHeight)
                    PanelScroll("remote_secondary", secondaryScroll) {
                        if (extensionItems.isEmpty() || inline) {
                            acContent(AcLayoutPart.FUNCTIONS)
                            if (extensionItems.isNotEmpty()) {
                                acContent(AcLayoutPart.EXTENSIONS)
                            }
                        } else {
                            PanelTabs(selectedPage, onPageSelected)
                            StateSwap(selectedPage) { page ->
                                if (page == 0) acContent(AcLayoutPart.FUNCTIONS)
                                else acContent(AcLayoutPart.EXTENSIONS)
                            }
                        }
                    }
                }
            })
        } else if (profile.buttons.isEmpty() && !(isLearningMode && profile.category == DeviceCategory.TV)) {
            CenteredRemotePanel(primaryScroll) { RemoteEmptyState(onStartLearning, onEdit, isLearningMode) }
        } else if (singleConfiguredKey && !(isLearningMode && profile.category == DeviceCategory.TV)) {
            CenteredRemotePanel(primaryScroll) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = ExpressiveSurface.card,
                    modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Spacing.small, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(Spacing.small)
                        ) {
                            Text(
                                profile.name,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.align(Alignment.CenterVertically).semantics { heading() }
                            )
                            if (transmitterType == TransmitterType.MOCK) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                ) {
                                    Text(
                                        stringResource(R.string.control_simulation_mode),
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        if (profile.room.isNotBlank()) {
                            Text(
                                profile.room,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val button = profile.buttons.single()
                        ControlPanelStandaloneButton(
                            profile = profile,
                            button = button,
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = explain,
                            onInspectInvalidButton = onInspectInvalidButton,
                            diameter = 72.dp,
                            variant = if (button.isPowerKey()) RemoteButtonVariant.POWER else RemoteButtonVariant.STANDARD
                        )
                    }
                }
            }
        } else {
            val paneProfile = if (isLearningMode && profile.category == DeviceCategory.TV) tvLearningProfile(profile) else profile
            val split = remember(paneProfile, isLearningMode) { remotePaneButtons(paneProfile) }
            val extensionItems = remember(split.extensions, configuration) {
                split.extensions.map { it.extensionLayoutItem(localizedButtonLabel(it, context)) }
            }
            TwoPaneLayout(primary = {
                PanelScroll("remote_primary", primaryScroll) {
                    if (split.primary.isEmpty()) RemoteIdentity(profile, transmitterType)
                    else PrimaryRemoteControls(paneProfile, split.primary, onSendButton, onLearnButton, isLearningMode, onRepeatButton, explain, onInspectInvalidButton)
                }
            }, secondary = {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val availableHeight = maxHeight
                    PanelScroll("remote_secondary", secondaryScroll) {
                        if ((split.common + split.numbers + split.extensions).isEmpty()) RemoteIdentity(profile, transmitterType)
                        MeasuredPanelSections(availableHeight, hasCommon = split.common.isNotEmpty(), common = {
                            if (split.common.isNotEmpty()) {
                                RemoteKeyCard {
                                    RemoteFunctionGrid(
                                        split.common, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                                        buttonContent = { button ->
                                            ControlPanelGridButton(
                                                profile = paneProfile,
                                                button = button,
                                                onSendButton = onSendButton,
                                                onLearnButton = onLearnButton,
                                                isLearningMode = isLearningMode,
                                                onRepeatButton = onRepeatButton,
                                                onUnavailable = explain,
                                                onInspectInvalidButton = onInspectInvalidButton
                                            )
                                        },
                                        onUnavailable = explain
                                    )
                                }
                            }
                        }) { remainingHeight ->
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                val inline = compactExtensionsFit(listOf(extensionItems), maxWidth, remainingHeight)
                                val tabs = split.extensions.isNotEmpty() && !inline && (split.common.isNotEmpty() || split.numbers.isNotEmpty())
                                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                    if (tabs) {
                                        PanelTabs(selectedPage, onPageSelected)
                                        StateSwap(selectedPage) { page ->
                                            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                                if (split.numbers.isNotEmpty() && page == 0) {
                                                    val numpadAnchor = rememberExpandScrollAnchor()
                                                    Column(Modifier.fillMaxWidth()) {
                                                        NumpadToggle(
                                                            showNumberPad,
                                                            modifier = Modifier.expandScrollAnchor(numpadAnchor),
                                                            onCheckedChange = onNumberPadChange
                                                        )
                                                        ExpandSection(visible = showNumberPad, revealOnExpand = true, anchor = numpadAnchor) {
                                                            Box(Modifier.padding(top = 16.dp)) {
                                                                NumberGrid(paneProfile, split.numbers, onSendButton, onLearnButton, isLearningMode, onRepeatButton, explain, onInspectInvalidButton)
                                                            }
                                                        }
                                                    }
                                                }
                                                if (page == 1) {
                                                    RemoteFunctionGroups(
                                                        split.extensions, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                                                        buttonContent = { button ->
                                                            ControlPanelGridButton(
                                                                profile = paneProfile,
                                                                button = button,
                                                                onSendButton = onSendButton,
                                                                onLearnButton = onLearnButton,
                                                                isLearningMode = isLearningMode,
                                                                onRepeatButton = onRepeatButton,
                                                                onUnavailable = explain,
                                                                onInspectInvalidButton = onInspectInvalidButton
                                                            )
                                                        },
                                                        preserveOrder = profile.panelLayout.order.isNotEmpty(),
                                                        onUnavailable = explain
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        if (split.numbers.isNotEmpty()) {
                                            val numpadAnchor = rememberExpandScrollAnchor()
                                            Column(Modifier.fillMaxWidth()) {
                                                NumpadToggle(
                                                    showNumberPad,
                                                    modifier = Modifier.expandScrollAnchor(numpadAnchor),
                                                    onCheckedChange = onNumberPadChange
                                                )
                                                ExpandSection(visible = showNumberPad, revealOnExpand = true, anchor = numpadAnchor) {
                                                    Box(Modifier.padding(top = 16.dp)) {
                                                        NumberGrid(paneProfile, split.numbers, onSendButton, onLearnButton, isLearningMode, onRepeatButton, explain, onInspectInvalidButton)
                                                    }
                                                }
                                            }
                                        }
                                        RemoteFunctionGroups(
                                            split.extensions, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                                            buttonContent = { button ->
                                                ControlPanelGridButton(
                                                    profile = paneProfile,
                                                    button = button,
                                                    onSendButton = onSendButton,
                                                    onLearnButton = onLearnButton,
                                                    isLearningMode = isLearningMode,
                                                    onRepeatButton = onRepeatButton,
                                                    onUnavailable = explain,
                                                    onInspectInvalidButton = onInspectInvalidButton
                                                )
                                            },
                                            preserveOrder = profile.panelLayout.order.isNotEmpty(),
                                            onUnavailable = explain
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            })
        }
    }
}


/** Measure the common controls before budgeting extensions, without a state write between frames. */
@Composable
private fun MeasuredPanelSections(
    availableHeight: Dp,
    hasCommon: Boolean = true,
    common: @Composable () -> Unit,
    extensions: @Composable (Dp) -> Unit
) {
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minHeight = 0)
        val commonPlaceable = if (hasCommon) subcompose("common") {
            Box(Modifier.fillMaxWidth()) { common() }
        }.single().measure(loose) else null
        val commonHeight = commonPlaceable?.height ?: 0
        val remaining = (availableHeight - commonHeight.toDp() - 16.dp).coerceAtLeast(0.dp)
        val extra = subcompose("extensions") {
            Box(Modifier.fillMaxWidth()) { extensions(remaining) }
        }.single().measure(loose)
        val gap = if (hasCommon) 16.dp.roundToPx() else 0
        layout(constraints.maxWidth, commonHeight + gap + extra.height) {
            commonPlaceable?.placeRelative(0, 0)
            extra.placeRelative(0, commonHeight + gap)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CenteredRemotePanel(state: ScrollState, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().verticalScroll(state).heightIn(min = maxHeight).padding(Spacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.medium, Alignment.CenterVertically), content = content)
    }
}

@Composable
private fun PanelScroll(tag: String, state: ScrollState, content: @Composable ColumnScope.() -> Unit) {
    val expandScrollHost = rememberExpandScrollHost(state, topMargin = 8.dp, bottomMargin = 12.dp)
    Column(
        Modifier.fillMaxSize().testTag(tag).expandScrollViewport(expandScrollHost)
            .then(if (tag == "remote_secondary") Modifier.scrollEdgeFade(state, vertical = true, fadeColor = ExpressiveSurface.canvas) else Modifier).verticalScroll(state).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ProvideExpandScrollHost(expandScrollHost) {
            content()
        }
    }
}

@Composable
private fun PanelTabs(selected: Int, onSelect: (Int) -> Unit) {
    ExpressivePageSwitcher(
        labels = listOf(stringResource(R.string.control_regular_page), stringResource(R.string.control_more_page)),
        selectedIndex = selected,
        onSelect = onSelect
    )
}

@Composable
private fun RemoteIdentity(profile: RemoteProfile, transmitterType: TransmitterType) {
    Surface(
        shape = ExpressiveShapeTokens.FunctionCard,
        color = ExpressiveSurface.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(profile.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.fillMaxWidth().semantics { heading() })
            if (profile.room.isNotBlank()) Text(profile.room, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            val category = when (profile.category) {
                DeviceCategory.TV -> R.string.screen_category_tv
                DeviceCategory.AC -> R.string.screen_category_ac
                DeviceCategory.FAN -> R.string.screen_category_fan
                DeviceCategory.AUDIO -> R.string.screen_category_audio
                DeviceCategory.PROJECTOR -> R.string.screen_category_projector
                DeviceCategory.CUSTOM -> R.string.screen_category_custom
            }
            Text(stringResource(category), style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(transmitterType.displayName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PrimaryRemoteControls(profile: RemoteProfile, buttons: List<RemoteButton>, onSend: (RemoteButton) -> Unit,
    onLearn: (RemoteButton) -> Unit, learning: Boolean, onRepeat: (RemoteButton) -> Unit, onUnavailable: (RemoteButton) -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null) {
    val directions = if (profile.category == DeviceCategory.TV) tvStandardButtons(profile).dpad
    else genericDirectionButtons(buttons)
    val useDpad = directions.isNotEmpty() && (profile.category == DeviceCategory.TV || directions.keys.containsAll(DpadDirection.cardinal))
    val dpadKeys = if (useDpad) directions.values.map { it.id }.toSet() else emptySet()
    if (useDpad) {
        val dpadPlaceholders = DpadDirection.entries.associateWith {
            directions[it] ?: it.placeholderButton(stringResource(it.labelRes))
        }
        DpadController(
            onUp = { directions[DpadDirection.UP]?.let(onSend) },
            onDown = { directions[DpadDirection.DOWN]?.let(onSend) },
            onLeft = { directions[DpadDirection.LEFT]?.let(onSend) },
            onRight = { directions[DpadDirection.RIGHT]?.let(onSend) },
            onOk = { directions[DpadDirection.OK]?.let(onSend) },
            availableKeys = directions.filterValues { it.hasSignal }.keys,
            isLearningMode = learning,
            onRepeat = { direction -> directions[direction]?.let(onRepeat) },
            onLearn = { direction -> onLearn(dpadPlaceholders.getValue(direction)) },
            onUnavailable = { direction -> onUnavailable(dpadPlaceholders.getValue(direction)) },
            visibleKeys = if (learning && profile.category == DeviceCategory.TV) directions.keys else DpadDirection.entries.toSet()
        )
    }
    val remaining = buttons.filter { it.id !in dpadKeys }
    if (remaining.isNotEmpty()) {
        RemoteKeyCard {
            RemoteFunctionGrid(
                remaining, onSend, onLearn, learning, onRepeat,
                buttonContent = { button ->
                    ControlPanelGridButton(
                        profile = profile,
                        button = button,
                        onSendButton = onSend,
                        onLearnButton = onLearn,
                        isLearningMode = learning,
                        onRepeatButton = onRepeat,
                        onUnavailable = onUnavailable,
                        onInspectInvalidButton = onInspectInvalidButton
                    )
                },
                onUnavailable = onUnavailable
            )
        }
    }
}

@Composable
private fun NumberGrid(profile: RemoteProfile, buttons: List<RemoteButton>, onSend: (RemoteButton) -> Unit, onLearn: (RemoteButton) -> Unit,
    learning: Boolean, onRepeat: (RemoteButton) -> Unit, onUnavailable: (RemoteButton) -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null) {
    Surface(
        shape = ExpressiveShapeTokens.NumberPad,
        color = ExpressiveSurface.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(Spacing.medium)) {
            val columns = ((maxWidth.value + 16) / 72).toInt().coerceIn(1, 3)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons.sortedBy { if (remoteButtonNumber(it) == 0) 10 else remoteButtonNumber(it) ?: 0 }.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                        row.forEach { button ->
                            ControlPanelStandaloneButton(
                                profile = profile,
                                button = button,
                                onSendButton = onSend,
                                onLearnButton = onLearn,
                                isLearningMode = learning,
                                onRepeatButton = onRepeat,
                                onUnavailable = onUnavailable,
                                onInspectInvalidButton = onInspectInvalidButton,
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

@Preview(showBackground = true, widthDp = 480, heightDp = 320)
@Preview(showBackground = true, widthDp = 891, heightDp = 411)
@Preview(showBackground = true, widthDp = 640, heightDp = 360, uiMode = Configuration.UI_MODE_NIGHT_YES, fontScale = 2f)
@Composable
private fun LandscapeAcPanelPreview() {
    IrRemoteTheme(dynamicColor = false) {
        LandscapePanelPreviewContent(RemoteProfile("preview_ac", stringResource(R.string.screen_category_ac),
            category = DeviceCategory.AC, acProtocolId = 670))
    }
}

@Preview(showBackground = true, widthDp = 480, heightDp = 320)
@Preview(showBackground = true, widthDp = 891, heightDp = 411, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun LandscapeTvPanelPreview() {
    val keys = listOf(
        "power" to ButtonKey.POWER,
        "tv_up" to ButtonKey.UP,
        "tv_down" to ButtonKey.DOWN,
        "tv_left" to ButtonKey.LEFT,
        "tv_right" to ButtonKey.RIGHT,
        "tv_ok" to ButtonKey.OK,
        "back" to ButtonKey.BACK,
        "vol_up" to ButtonKey.VOLUME_UP,
        "vol_down" to ButtonKey.VOLUME_DOWN
    ).map { (id, key) ->
        RemoteButton(id, stringResource(key.labelRes), builtinLabel = key.name, key = key, rawPattern = listOf(9000, 4500, 560))
    }
    IrRemoteTheme(dynamicColor = false) {
        LandscapePanelPreviewContent(RemoteProfile("preview_tv", stringResource(R.string.screen_category_tv), category = DeviceCategory.TV, buttons = keys))
    }
}

@Composable
private fun LandscapePanelPreviewContent(profile: RemoteProfile) {
    LandscapeRemotePanel(profile, AcSettings(), false, AcAction.entries.toSet(), emptyMap(), false, false, 0, {}, false, {},
        {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, { _, _ -> }, { emptyList() }, {}, {}, {}, TransmitterType.MOCK)
}
