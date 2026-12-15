@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.setValue

import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens

import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.ui.components.acButtonForAction
import org.qinyan.rimoat.ui.components.acRawExtensionButtons
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.AcUnavailableReason
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettingProvenance
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import org.qinyan.rimoat.ui.components.LocalTimerNowMillis
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.controlAppearance
import org.qinyan.rimoat.ui.components.defaultTimerNowMillis
import org.qinyan.rimoat.ui.components.RemoteButtonView
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.viewmodel.AcControlState

/**
 * Air Conditioner Layout: Status Screen -> Power/Temp -> Modes & Fan Controls
 */
enum class AcLayoutPart { ALL, TEMPERATURE, FUNCTIONS, EXTENSIONS }

private val AcMainActionSet = setOf(
    AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION
)
private val AcStatusChipActions = listOf(
    AcAction.TIMER, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.SLEEP
)

internal data class AcPanelControls(
    val actions: List<AcAction>,
    val buttons: Map<AcAction, RemoteButton>
)

@Composable
internal fun rememberAcPanelControls(
    profile: RemoteProfile,
    availableActions: Set<AcAction>,
    learning: Boolean
): AcPanelControls = remember(profile, availableActions, learning) {
    fun key(action: AcAction): RemoteButton {
        val bound = acButtonForAction(profile, action)
            ?: if (action == AcAction.POWER_OFF) profile.buttons.firstOrNull {
                it.key == org.qinyan.rimoat.data.ButtonKey.POWER && it.acAction == AcAction.POWER_ON
            } else null
        return bound?.let { if (it.acAction == null) it.copy(acAction = action) else it }
            ?: RemoteButton(id = "ac_function_${action.name}", label = action.name,
                sourceKeyType = action.keyType, acAction = action)
    }
    AcPanelControls(acPanelActions(profile, availableActions, learning), AcAction.entries.associateWith(::key))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AcRemoteLayout(
    profile: RemoteProfile,
    acState: AcControlState,
    isDemonstrating: Boolean,
    onTogglePower: () -> Unit,
    onTempUp: () -> Unit,
    onTempDown: () -> Unit,
    onCycleMode: () -> Unit,
    onCycleWind: () -> Unit,
    availableActions: Set<AcAction>,
    onAction: (AcAction, Int) -> Unit,
    onSendButton: (RemoteButton) -> Unit,
    onLoadChoices: suspend (AcAction) -> List<org.qinyan.rimoat.data.AcStateChoice> = { emptyList() },
    onSelectChoice: (org.qinyan.rimoat.data.AcStateChoice) -> Unit = {},
    onLearnButton: ((RemoteButton) -> Unit)? = null,
    isLearningMode: Boolean = false,
    isTransmitting: Boolean = false,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    morePage: Boolean = false,
    inlineExtensions: Boolean = false,
    sideBySide: Boolean = false,
    presetContent: (@Composable () -> Unit)? = null,
    part: AcLayoutPart = AcLayoutPart.ALL,
    unavailableReasons: Map<AcAction, AcUnavailableReason> = emptyMap(),
    onUnavailable: (RemoteButton, AcUnavailableReason) -> Unit = { _, _ -> },
    controls: AcPanelControls = rememberAcPanelControls(profile, availableActions, isLearningMode),
    onOverlayOpenChanged: (Boolean) -> Unit = {},
    isPendingConfirmation: Boolean = false,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    resolvedAcState: ResolvedAcControlState? = null,
    onOpenSyncSheet: (() -> Unit)? = null,
    onRetryPendingSave: (() -> Unit)? = null
) {
    val staticAc = profile.useStaticAcButtons || profile.acProtocolId == null
    val context = androidx.compose.ui.platform.LocalContext.current
    fun key(action: AcAction): RemoteButton = controls.buttons.getValue(action)
    fun usesRecordedSignal(button: RemoteButton): Boolean = staticAc || button.isLearned
    val tempDownBtn = key(AcAction.TEMP_DOWN)
    val powerAction = if (acState.powerOn) AcAction.POWER_OFF else AcAction.POWER_ON
    val powerBtn = key(powerAction)
    val tempUpBtn = key(AcAction.TEMP_UP)
    val headerReasons = remember(controls, staticAc, availableActions, unavailableReasons, acState) { listOf(AcAction.TEMP_DOWN, AcAction.TEMP_UP, powerAction).mapNotNull { action ->
        val button = key(action)
        val reason = when {
            usesRecordedSignal(button) -> AcUnavailableReason.MISSING_SIGNAL.takeUnless { button.hasSignal }
            action !in availableActions -> unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE
            else -> acState.temperatureBoundaryReason(action)
        }
        reason?.let { action to it }
    }.toMap() }
    fun click(button: RemoteButton, send: () -> Unit) {
        when {
            isLearningMode -> onLearnButton?.invoke(button)
            usesRecordedSignal(button) -> onSendButton(button)
            else -> send()
        }
    }
    var showTimer by androidx.compose.runtime.saveable.rememberSaveable(profile.id) { mutableStateOf(false) }
    var openChoiceAction by remember(profile.id) { mutableStateOf<AcAction?>(null) }
    androidx.compose.runtime.LaunchedEffect(isLearningMode) {
        if (isLearningMode) openChoiceAction = null
    }
    val timerOptions = remember(profile.acProtocolId, acState.powerOn) {
        profile.acProtocolId?.let { org.qinyan.rimoat.data.AcTimerOptions.forProtocol(it, acState.powerOn) }.orEmpty()
    }
    val hasActiveOverlay = (showTimer && timerOptions.isNotEmpty()) ||
        (openChoiceAction != null && !isLearningMode && isLifecycleResumed())
    val latestOverlayOpenChanged by androidx.compose.runtime.rememberUpdatedState(onOverlayOpenChanged)
    androidx.compose.runtime.DisposableEffect(hasActiveOverlay) {
        if (hasActiveOverlay) {
            latestOverlayOpenChanged(true)
            onDispose { latestOverlayOpenChanged(false) }
        } else {
            onDispose {}
        }
    }

    val timerClock = LocalTimerNowMillis.current
    val readTimerNow: () -> Long = remember(timerClock) {
        timerClock ?: ::defaultTimerNowMillis
    }
    var timerRefreshTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val timerLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(timerLifecycle) {
        var paused = false
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
                paused = true
            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && paused) {
                paused = false
                timerRefreshTick += 1
            }
        }
        timerLifecycle.addObserver(observer)
        onDispose { timerLifecycle.removeObserver(observer) }
    }
    val hasTimedRecord = acState.timerMinutes > 0 && acState.timerSentAtEpochMs > 0L && !acState.timerStateUncertain
    val timerNowMs by androidx.compose.runtime.produceState(
        initialValue = if (hasTimedRecord) readTimerNow() else 0L,
        key1 = acState,
        key2 = readTimerNow,
        key3 = timerRefreshTick
    ) {
        if (!hasTimedRecord) return@produceState
        val currentNow = readTimerNow()
        value = currentNow
        val recordState = acState.evaluateTimerRecord(currentNow)
        if (recordState is AcTimerRecordState.ActiveWithEta) {
            val waitMs = (recordState.estimatedTriggerEpochMs - currentNow).coerceAtLeast(1L)
            kotlinx.coroutines.delay(waitMs)
            value = readTimerNow()
        }
    }
    val actions = controls.actions
    val mainActions = remember(actions) { actions.filter { it in AcMainActionSet } }
    val visibleActions = if (inlineExtensions) actions else mainActions
    val statusLabels = remember(isLearningMode, visibleActions, acState, context, timerNowMs) {
        if (isLearningMode) emptyList() else AcStatusChipActions.filter { it !in visibleActions }.mapNotNull { action ->
            val appearance = acState.controlAppearance(action, context, nowEpochMs = timerNowMs)
            val showChip = appearance.active == true ||
                (action == AcAction.TIMER && acState.evaluateTimerRecord(timerNowMs) !is AcTimerRecordState.None)
            if (showChip) appearance.label else null
        }
    }
    val timeFormatter = rememberLocalizedDateTimeFormatter(includeDate = false)
    val dateTimeFormatter = rememberLocalizedDateTimeFormatter(includeDate = true)
    val effectiveResolvedState = resolvedAcState ?: ResolvedAcControlState(
        settings = acState,
        realSettings = acState,
        pendingSave = false,
        pendingConfirmation = isPendingConfirmation,
        provenance = when {
            isDemonstrating -> AcSettingProvenance.SIMULATED
            isPendingConfirmation -> AcSettingProvenance.PENDING_CONFIRMATION
            else -> AcSettingProvenance.INITIAL_DEFAULT
        }
    )
    val provenanceNowMs = remember(effectiveResolvedState, readTimerNow, timerRefreshTick) {
        readTimerNow()
    }
    val provenancePresentation = remember(
        staticAc,
        effectiveResolvedState,
        provenanceNowMs,
        context,
        timeFormatter,
        dateTimeFormatter
    ) {
        if (staticAc) null
        else buildAcProvenancePresentation(
            context = context,
            resolved = effectiveResolvedState,
            nowEpochMs = provenanceNowMs,
            timeFormatter = timeFormatter,
            dateTimeFormatter = dateTimeFormatter
        )
    }
    val temperatureCard: @Composable () -> Unit = {
    if (staticAc) {
        Surface(shape = RoundedCornerShape(28.dp), color = ExpressiveSurface.card,
            modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val staticBadgeLabel = stringResource(
                    if (isDemonstrating) R.string.ac_source_badge_simulated
                    else R.string.ac_source_badge_static_keys
                )
                val staticDetailLabel = stringResource(
                    if (isDemonstrating) R.string.ac_source_detail_static_keys_demo
                    else R.string.ac_source_detail_static_keys
                )
                val staticAccessibleState = stringResource(
                    R.string.ac_source_a11y_state_with_detail,
                    staticBadgeLabel,
                    staticDetailLabel
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ac_static_source_status")
                        .semantics(mergeDescendants = true) {
                            stateDescription = staticAccessibleState
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (isDemonstrating) MaterialTheme.colorScheme.tertiaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (isDemonstrating) MaterialTheme.colorScheme.onTertiaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (isDemonstrating) Icons.Rounded.Science else Icons.Rounded.Sensors,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = staticBadgeLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    Text(
                        text = staticDetailLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
                val powers = listOf(key(AcAction.POWER_ON)) + listOfNotNull(
                    acButtonForAction(profile, AcAction.POWER_OFF)?.let { key(AcAction.POWER_OFF) }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    powers.forEach { button ->
                        RemoteButtonView(
                            label = stringResource(if (button.key == org.qinyan.rimoat.data.ButtonKey.POWER || powers.size == 1)
                                R.string.control_power else checkNotNull(button.acAction).labelRes),
                            iconName = "power", onClick = { click(button) {} },
                            modifier = Modifier.weight(1f), enabled = isLearningMode || button.hasSignal,
                            currentState = if (!isLearningMode && !button.hasSignal) stringResource(R.string.control_reason_missing_signal) else null,
                            onUnavailable = { onUnavailable(button, AcUnavailableReason.MISSING_SIGNAL) },
                            onLongClick = onLearnButton?.let { { it(button) } },
                            isLearningMode = isLearningMode, variant = RemoteButtonVariant.POWER, diameter = 72.dp
                        )
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    listOf(tempDownBtn, tempUpBtn).forEach { button ->
                        val action = checkNotNull(button.acAction)
                        RemoteButtonView(stringResource(action.labelRes), icon = acState.controlAppearance(action, context).icon,
                            onClick = { click(button) {} }, modifier = Modifier.weight(1f),
                            enabled = isLearningMode || button.hasSignal,
                            currentState = if (!isLearningMode && !button.hasSignal) stringResource(R.string.control_reason_missing_signal) else null,
                            onUnavailable = { onUnavailable(button, AcUnavailableReason.MISSING_SIGNAL) },
                            onLongClick = onLearnButton?.let { { it(button) } },
                            onRepeat = onRepeatButton?.let { { it(button) } }, isLearningMode = isLearningMode,
                            throttleRepeat = isTransmitting)
                    }
                }
            }
        }
    } else {
    val presentation = checkNotNull(provenancePresentation)
    org.qinyan.rimoat.ui.components.AcTemperatureCard(
        temperature = acState.temperature,
        powerOn = acState.powerOn,
        isDemonstrating = isDemonstrating,
        canDecrease = isLearningMode || AcAction.TEMP_DOWN !in headerReasons,
        canIncrease = isLearningMode || AcAction.TEMP_UP !in headerReasons,
        isTransmitting = isTransmitting,
        isPendingConfirmation = isPendingConfirmation,
        canTogglePower = isLearningMode || powerAction !in headerReasons,
        isLearningMode = isLearningMode,
        onDecrease = { click(tempDownBtn, onTempDown) },
        onIncrease = { click(tempUpBtn, onTempUp) },
        onTogglePower = { click(powerBtn, onTogglePower) },
        unavailableDescriptions = headerReasons.mapValues { stringResource(it.value.messageResource()) },
        onUnavailable = { action -> headerReasons[action]?.let { onUnavailable(key(action), it) } },
        statusLabels = statusLabels,
        statusSummary = stringResource(
            R.string.control_ac_status,
            presentation.badgeLabel,
            stringResource(if (acState.powerOn) R.string.control_enabled else R.string.control_disabled),
            acState.temperature,
            stringResource(acState.mode.labelRes),
            stringResource(acState.fanSpeed.labelRes)
        ),
        provenanceBadgeLabel = presentation.badgeLabel,
        provenanceTone = presentation.tone,
        provenanceDetail = presentation.detailLine,
        provenanceSecondaryDetail = presentation.secondaryDetailLine,
        onOpenSyncSheet = onOpenSyncSheet,
        syncActionLabel = stringResource(R.string.ac_source_action_open_a11y),
        syncActionShortLabel = stringResource(R.string.ac_source_action_open_short),
        syncStateDescription = presentation.accessibleState,
        onRetryPendingSave = onRetryPendingSave?.takeIf {
            effectiveResolvedState.pendingSave && !isDemonstrating
        }
    )
    }
    }
    val actionButtons = controls.buttons
    val renderAction: @Composable androidx.compose.foundation.layout.RowScope.(AcAction) -> Unit = { action ->
        val button = actionButtons.getValue(action)
                val appearance = acState.controlAppearance(action, context, nowEpochMs = timerNowMs)
                val recorded = usesRecordedSignal(button)
                val available = if (recorded) button.hasSignal else
                    action in availableActions && (action != AcAction.TIMER || timerOptions.isNotEmpty())
                val isInvalid = !isLearningMode && available && profile.resolveMatchConclusion(button).isInvalid
                val scope = rememberCoroutineScope()
                val showChoices = openChoiceAction == action
                var choices by remember(action) { mutableStateOf(emptyList<org.qinyan.rimoat.data.AcStateChoice>()) }
                val canSelect = !recorded && !isLearningMode && available && !isInvalid && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                RemoteButtonView(
                    label = if (recorded || isLearningMode || !available) stringResource(action.labelRes) else appearance.label,
                    icon = appearance.icon,
                    accessibilityLabel = stringResource(action.labelRes),
                    currentState = when {
                        isInvalid -> stringResource(R.string.match_key_state_invalid)
                        isLearningMode || recorded && available -> null
                        recorded -> stringResource(R.string.control_reason_missing_signal)
                        !available -> stringResource((unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE).messageResource())
                        else -> appearance.state?.let { stringResource(R.string.screen_setting_state, if (isDemonstrating) stringResource(R.string.screen_simulated_setting) else stringResource(R.string.screen_setting), it) }
                    },
                    active = appearance.active.takeUnless { recorded },
                    isToggle = !recorded && appearance.active != null && action != AcAction.TIMER,
                    onClick = {
                        if (isInvalid && onInspectInvalidButton != null) {
                            onInspectInvalidButton(button)
                        } else {
                            click(button) {
                                when (action) {
                                    AcAction.MODE -> onCycleMode()
                                    AcAction.FAN -> onCycleWind()
                                    AcAction.TIMER -> {
                                        showTimer = true
                                    }
                                    else -> onAction(action, 0)
                                }
                            }
                        }
                    },
                    onLongClick = onLearnButton?.let { learn -> { learn(button) } },
                    onSelectState = if (canSelect) ({ scope.launch {
                        choices = onLoadChoices(action)
                        openChoiceAction = if (choices.isNotEmpty()) action else openChoiceAction.takeUnless { it == action }
                    } }) else null,
                    isLearningMode = isLearningMode,
                    enabled = isLearningMode || available,
                    showSelectionEntry = !recorded && !isInvalid && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty(),
                    onUnavailable = if (!available && !isLearningMode) ({
                        onUnavailable(button, if (recorded) AcUnavailableReason.MISSING_SIGNAL else
                            unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE)
                    }) else null,
                    badge = if (isInvalid) ({ ControlPanelInvalidKeyBadge(Modifier.align(Alignment.TopEnd)) }) else null
                )
                ExpressiveDropdownMenu(
                    expanded = showChoices && !isLearningMode && isLifecycleResumed(),
                    onDismissRequest = { if (openChoiceAction == action) openChoiceAction = null },
                    selectable = true
                ) {
                    choices.forEachIndexed { index, choice ->
                        val isSelected = choice.isSelected(acState)
                        ExpressiveSelectableMenuItem(
                            selected = isSelected,
                            onClick = {
                                if (openChoiceAction == action) openChoiceAction = null
                                onSelectChoice(choice)
                            },
                            text = { Text(stringResource(choice.labelRes)) },
                            index = index,
                            count = choices.size
                        )
                    }
                }
                }
    }
    val extensionGroups = remember(actions, mainActions, actionButtons, profile) {
        listOf(actions.filter { it !in mainActions }.map { actionButtons.getValue(it) }, acRawExtensionButtons(profile))
    }
    val renderExtensionButton: @Composable androidx.compose.foundation.layout.RowScope.(RemoteButton) -> Unit = { button ->
        val action = button.acAction
        if (action != null && action in actions) renderAction(action)
        else {
            val isInvalid = !isLearningMode && button.hasSignal && profile.resolveMatchConclusion(button).isInvalid
            RemoteButtonView(
                localizedAcRawButtonLabel(button), button.iconName,
                onClick = {
                    if (isInvalid && onInspectInvalidButton != null) onInspectInvalidButton(button)
                    else onSendButton(button)
                },
                modifier = Modifier.weight(1f), enabled = isLearningMode || button.hasSignal,
                currentState = if (isInvalid) stringResource(R.string.match_key_state_invalid) else null,
                onUnavailable = { onUnavailable(button, AcUnavailableReason.MISSING_SIGNAL) },
                onRepeat = if (isInvalid && onInspectInvalidButton != null) null else onRepeatButton?.let { { it(button) } },
                onLongClick = onLearnButton?.let { { it(button) } }, isLearningMode = isLearningMode,
                buttonId = button.id, builtinLabel = button.builtinLabel, buttonKey = button.key,
                badge = if (isInvalid) ({ ControlPanelInvalidKeyBadge(Modifier.align(Alignment.TopEnd)) }) else null,
                throttleRepeat = isTransmitting
            )
        }
    }
    if (part == AcLayoutPart.TEMPERATURE) {
        temperatureCard()
        return
    }
    if (!morePage && part != AcLayoutPart.EXTENSIONS) {
        val displayButtons = mainActions.map { actionButtons.getValue(it) } +
            if (inlineExtensions) extensionGroups.flatten() else emptyList()
        val buttonRows: @Composable () -> Unit = {
            if (displayButtons.isNotEmpty()) {
                RemoteKeyCard {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = org.qinyan.rimoat.ui.components.extensionColumns(displayButtons.map {
                            it.acAction?.let { action -> stringResource(action.labelRes) } ?: localizedAcRawButtonLabel(it)
                        }, maxWidth)
                            .coerceAtMost(displayButtons.size.coerceAtLeast(1))
                        Column(verticalArrangement = Arrangement.spacedBy(org.qinyan.rimoat.ui.components.RemoteControlSizes.RowGap)) {
                            displayButtons.chunked(columns).forEach { row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(org.qinyan.rimoat.ui.components.RemoteControlSizes.ColumnGap)) {
                                    row.forEach { renderExtensionButton(it) }
                                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (sideBySide) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.extraLarge),
                verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(0.46f), verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                    temperatureCard()
                    presetContent?.invoke()
                }
                Column(Modifier.weight(0.54f)) { buttonRows() }
            }
        } else {
            if (part == AcLayoutPart.ALL) {
                temperatureCard()
                Spacer(Modifier.height(Spacing.large))
            }
            buttonRows()
        }
    }
    if (showTimer && timerOptions.isNotEmpty()) {
        val dismissTimerSheet: () -> Unit = {
            showTimer = false
            timerRefreshTick += 1
        }
        if (timerClock != null) {
            org.qinyan.rimoat.ui.components.AcTimerBottomSheet(
                options = timerOptions,
                currentMinutes = acState.timerMinutes,
                powerOn = acState.powerOn,
                onDismiss = dismissTimerSheet,
                onSend = { minutes -> onAction(AcAction.TIMER, minutes) },
                nowMillis = timerClock,
                committedSettings = acState,
                isDemonstrating = isDemonstrating
            )
        } else {
            org.qinyan.rimoat.ui.components.AcTimerBottomSheet(
                options = timerOptions,
                currentMinutes = acState.timerMinutes,
                powerOn = acState.powerOn,
                onDismiss = dismissTimerSheet,
                onSend = { minutes -> onAction(AcAction.TIMER, minutes) },
                committedSettings = acState,
                isDemonstrating = isDemonstrating
            )
        }
    }

    if (morePage || part == AcLayoutPart.EXTENSIONS) {
        val allExtendedButtons = extensionGroups.flatten()
        if (allExtendedButtons.isNotEmpty()) {
            RemoteFunctionGroups(allExtendedButtons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                preserveOrder = true, buttonContent = renderExtensionButton,
                buttonLabel = { it.acAction?.let { action -> context.getString(action.labelRes) } ?: localizedAcRawButtonLabel(it, context) })
        }
    }

}
