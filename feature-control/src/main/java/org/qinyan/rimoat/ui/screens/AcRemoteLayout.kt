@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.setValue
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettingProvenance
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import org.qinyan.rimoat.ui.components.LocalTimerNowMillis
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.RemoteButtonView
import org.qinyan.rimoat.ui.components.RemoteFunctionGroups
import org.qinyan.rimoat.ui.components.RemoteKeyCard
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.acButtonForAction
import org.qinyan.rimoat.ui.components.acRawExtensionButtons
import org.qinyan.rimoat.ui.components.controlAppearance
import org.qinyan.rimoat.ui.components.defaultTimerNowMillis
import org.qinyan.rimoat.ui.components.isPowerKey
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import org.qinyan.rimoat.ui.components.resolveButtonIcon
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AcControlState

/**
 * Air Conditioner Layout: Status Screen -> Power/Temp -> Modes & Fan Controls
 */
enum class AcLayoutPart { ALL, TEMPERATURE, FUNCTIONS, EXTENSIONS }

private val AcMainActionSet = setOf(
    AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION
)
private val AcPowerOffBlockedRunningActions = setOf(
    AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION
)
private val AcStatusChipActions = listOf(
    AcAction.TIMER, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.SLEEP
)

internal data class StaticAcPartition(
    val powerOff: RemoteButton?,
    val powerOn: RemoteButton?,
    val scenes: List<RemoteButton>,
    val otherControls: List<RemoteButton>
)

internal fun partitionStaticAcButtons(profile: RemoteProfile): StaticAcPartition {
    val buttons = profile.buttons.distinctBy { it.id }
    val rawIds = acRawExtensionButtons(profile).mapTo(mutableSetOf()) { it.id }
    val scenes = buttons.filter { button ->
        button.id in rawIds ||
            button.catalogLabel?.mode != null ||
            button.acAction == AcAction.QUICK_COOL ||
            button.acAction == AcAction.QUICK_HEAT ||
            button.key == ButtonKey.QUICK_COOL ||
            button.key == ButtonKey.QUICK_HEAT
    }
    val sceneIds = scenes.mapTo(mutableSetOf()) { it.id }
    val nonScene = buttons.filter { it.id !in sceneIds }
    val explicitOff = nonScene.firstOrNull { it.acAction == AcAction.POWER_OFF || it.key == ButtonKey.POWER_OFF }
    val explicitOn = nonScene.firstOrNull {
        it != explicitOff && (it.acAction == AcAction.POWER_ON || it.isPowerKey())
    }
    val powerOff = explicitOff ?: if (scenes.isNotEmpty()) explicitOn else null
    val powerOn = if (powerOff == explicitOn) null else explicitOn
    val usedIds = sceneIds + listOfNotNull(powerOff?.id, powerOn?.id)
    val otherControls = buttons.filter { it.id !in usedIds }
    return StaticAcPartition(
        powerOff = powerOff,
        powerOn = powerOn,
        scenes = scenes,
        otherControls = otherControls
    )
}

internal fun hasStaticAcScenes(profile: RemoteProfile): Boolean {
    val staticAc = profile.useStaticAcButtons || profile.acProtocolId == null
    if (!staticAc) return false
    return partitionStaticAcButtons(profile).scenes.isNotEmpty()
}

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
                it.key == ButtonKey.POWER && it.acAction == AcAction.POWER_ON
            } else null
        return bound?.let { if (it.acAction == null) it.copy(acAction = action) else it }
            ?: RemoteButton(
                id = "ac_function_${action.name}", label = action.name,
                sourceKeyType = action.keyType, acAction = action
            )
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
    onRetryPendingSave: (() -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    val staticAc = profile.useStaticAcButtons || profile.acProtocolId == null
    val staticPartition = remember(profile, staticAc) {
        if (staticAc) partitionStaticAcButtons(profile) else null
    }
    val staticSceneMode = staticAc && staticPartition != null && staticPartition.scenes.isNotEmpty()
    val context = LocalContext.current
    fun key(action: AcAction): RemoteButton = controls.buttons.getValue(action)
    fun usesRecordedSignal(button: RemoteButton): Boolean = staticAc || button.isLearned
    val tempDownBtn = key(AcAction.TEMP_DOWN)
    val powerAction = if (acState.powerOn) AcAction.POWER_OFF else AcAction.POWER_ON
    val powerBtn = key(powerAction)
    val tempUpBtn = key(AcAction.TEMP_UP)
    val headerReasons = remember(controls, staticAc, availableActions, unavailableReasons, acState) {
        listOf(AcAction.TEMP_DOWN, AcAction.TEMP_UP, powerAction).mapNotNull { action ->
            val button = key(action)
            val reason = when {
                usesRecordedSignal(button) -> AcUnavailableReason.MISSING_SIGNAL.takeUnless { button.hasSignal }
                !acState.powerOn && (action == AcAction.TEMP_DOWN || action == AcAction.TEMP_UP) ->
                    AcUnavailableReason.STATE_RESTRICTED
                action !in availableActions -> unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE
                else -> acState.temperatureBoundaryReason(action)
            }
            reason?.let { action to it }
        }.toMap()
    }
    fun click(button: RemoteButton, send: () -> Unit) {
        when {
            isLearningMode -> onLearnButton?.invoke(button)
            usesRecordedSignal(button) -> onSendButton(button)
            else -> send()
        }
    }
    var showTimer by androidx.compose.runtime.saveable.rememberSaveable(profile.id) { mutableStateOf(false) }
    var openChoiceAction by remember(profile.id) { mutableStateOf<AcAction?>(null) }
    LaunchedEffect(isLearningMode, acState.powerOn) {
        if (isLearningMode || !acState.powerOn) openChoiceAction = null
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
    val isModeTempRestricted = !staticAc && !isLearningMode && acState.powerOn &&
        headerReasons[AcAction.TEMP_DOWN] == AcUnavailableReason.STATE_RESTRICTED &&
        headerReasons[AcAction.TEMP_UP] == AcUnavailableReason.STATE_RESTRICTED
    val restrictionBannerText = when {
        staticAc || isLearningMode -> null
        !acState.powerOn -> stringResource(R.string.control_ac_power_off_banner)
        isModeTempRestricted -> stringResource(
            R.string.control_ac_mode_temp_restricted,
            stringResource(acState.mode.labelRes)
        )
        else -> null
    }
    val temperatureCard: @Composable () -> Unit = {
        if (staticSceneMode && staticPartition != null) {
            StaticAcSceneHeroCard(
                profile = profile,
                partition = staticPartition,
                isDemonstrating = isDemonstrating,
                isLearningMode = isLearningMode,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                onRepeatButton = onRepeatButton,
                onUnavailable = { onUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
        } else if (staticAc) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = ExpressiveSurface.card,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    StaticAcSourceStatusBadge(isDemonstrating = isDemonstrating)
                    val powers = listOf(key(AcAction.POWER_ON)) + listOfNotNull(
                        acButtonForAction(profile, AcAction.POWER_OFF)?.let { key(AcAction.POWER_OFF) }
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        powers.forEach { button ->
                            val label = stringResource(
                                if (button.key == ButtonKey.POWER || powers.size == 1)
                                    R.string.control_power else checkNotNull(button.acAction).labelRes
                            )
                            RemoteButtonView(
                                label = label,
                                iconName = "power",
                                onClick = { click(button) {} },
                                modifier = Modifier.weight(1f),
                                enabled = isLearningMode || button.hasSignal,
                                currentState = if (!isLearningMode && !button.hasSignal) stringResource(R.string.control_reason_missing_signal) else null,
                                onUnavailable = { onUnavailable(button, AcUnavailableReason.MISSING_SIGNAL) },
                                onLongClick = onLearnButton?.let { { it(button) } },
                                onSelectState = if (!isLearningMode && button.hasSignal && onButtonActionMenu != null) {
                                    { onButtonActionMenu(button) }
                                } else null,
                                showSelectionEntry = false,
                                isLearningMode = isLearningMode,
                                variant = RemoteButtonVariant.POWER,
                                diameter = 72.dp
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        listOf(tempDownBtn, tempUpBtn).forEach { button ->
                            val action = checkNotNull(button.acAction)
                            RemoteButtonView(
                                stringResource(action.labelRes),
                                icon = acState.controlAppearance(action, context).icon,
                                onClick = { click(button) {} },
                                modifier = Modifier.weight(1f),
                                enabled = isLearningMode || button.hasSignal,
                                currentState = if (!isLearningMode && !button.hasSignal) stringResource(R.string.control_reason_missing_signal) else null,
                                onUnavailable = { onUnavailable(button, AcUnavailableReason.MISSING_SIGNAL) },
                                onLongClick = onLearnButton?.let { { it(button) } },
                                onSelectState = if (!isLearningMode && button.hasSignal && onButtonActionMenu != null) {
                                    { onButtonActionMenu(button) }
                                } else null,
                                showSelectionEntry = false,
                                onRepeat = if (onButtonActionMenu != null) null else onRepeatButton?.let { { it(button) } },
                                isLearningMode = isLearningMode,
                                throttleRepeat = isTransmitting
                            )
                        }
                    }
                }
            }
        } else {
            val presentation = checkNotNull(provenancePresentation)
            val powerOffTempMsg = stringResource(R.string.msg_ac_power_off_temperature)
            val modeTempRestrictedMsg = stringResource(
                R.string.control_ac_mode_temp_restricted,
                stringResource(acState.mode.labelRes)
            )
            val mappedHeaderDescriptions = headerReasons.mapValues { (action, reason) ->
                when {
                    !acState.powerOn && (action == AcAction.TEMP_DOWN || action == AcAction.TEMP_UP) -> powerOffTempMsg
                    reason == AcUnavailableReason.STATE_RESTRICTED &&
                        (action == AcAction.TEMP_DOWN || action == AcAction.TEMP_UP) -> modeTempRestrictedMsg
                    else -> stringResource(reason.messageResource())
                }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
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
                    unavailableDescriptions = mappedHeaderDescriptions,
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
                var lastBannerText by remember { mutableStateOf(restrictionBannerText) }
                if (restrictionBannerText != null) lastBannerText = restrictionBannerText
                ExpandSection(visible = restrictionBannerText != null, compact = true) {
                    val textToShow = restrictionBannerText ?: lastBannerText
                    if (textToShow != null) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = ExpressiveSurface.card,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .testTag("ac_restriction_banner")
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (!acState.powerOn) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = textToShow,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (staticSceneMode && staticPartition != null) {
        if (part == AcLayoutPart.TEMPERATURE) {
            temperatureCard()
            return
        }
        if (morePage || part == AcLayoutPart.EXTENSIONS) {
            return
        }
        val scenesContent: @Composable () -> Unit = {
            StaticAcScenesCard(
                profile = profile,
                scenes = staticPartition.scenes,
                isLearningMode = isLearningMode,
                onSendButton = onSendButton,
                onLearnButton = onLearnButton,
                onUnavailable = { onUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                onInspectInvalidButton = onInspectInvalidButton,
                onButtonActionMenu = onButtonActionMenu
            )
            if (staticPartition.otherControls.isNotEmpty()) {
                Spacer(Modifier.height(Spacing.large))
                SectionedRemoteKeyCard(
                    profile = profile,
                    titleRes = R.string.control_ac_static_other_controls,
                    buttons = staticPartition.otherControls,
                    onSendButton = onSendButton,
                    onLearnButton = onLearnButton,
                    isLearningMode = isLearningMode,
                    onRepeatButton = onRepeatButton,
                    onUnavailable = { onUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                    onInspectInvalidButton = onInspectInvalidButton,
                    onButtonActionMenu = onButtonActionMenu
                )
            }
        }
        if (sideBySide) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.extraLarge),
                verticalAlignment = Alignment.Top
            ) {
                Column(Modifier.weight(0.42f)) { temperatureCard() }
                Column(Modifier.weight(0.58f)) { scenesContent() }
            }
        } else {
            if (part == AcLayoutPart.ALL) {
                temperatureCard()
                Spacer(Modifier.height(Spacing.large))
            }
            scenesContent()
        }
        return
    }

    val actionButtons = controls.buttons
    val renderAction: @Composable androidx.compose.foundation.layout.RowScope.(AcAction) -> Unit = { action ->
        val button = actionButtons.getValue(action)
        val appearance = acState.controlAppearance(action, context, nowEpochMs = timerNowMs)
        val recorded = usesRecordedSignal(button)
        val blockedByPowerOff = !recorded && !isLearningMode && !acState.powerOn &&
            action in AcPowerOffBlockedRunningActions
        val available = if (recorded) {
            button.hasSignal
        } else {
            !blockedByPowerOff &&
                action in availableActions &&
                (action != AcAction.TIMER || timerOptions.isNotEmpty())
        }
        val isInvalid = !isLearningMode && available && profile.resolveMatchConclusion(button).isInvalid
        val scope = rememberCoroutineScope()
        val showChoices = openChoiceAction == action
        var choices by remember(action) { mutableStateOf(emptyList<org.qinyan.rimoat.data.AcStateChoice>()) }
        val hasDirectChoices = org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
        val canSelect = !recorded && !isLearningMode && available && !isInvalid && hasDirectChoices
        val powerOffActionHint = stringResource(R.string.control_ac_power_off_running_only)
        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
            RemoteButtonView(
                label = if (recorded || isLearningMode || !available) stringResource(action.labelRes) else appearance.label,
                icon = appearance.icon,
                accessibilityLabel = stringResource(action.labelRes),
                currentState = when {
                    isInvalid -> stringResource(R.string.match_key_state_invalid)
                    isLearningMode || (recorded && available) -> null
                    recorded -> stringResource(R.string.control_reason_missing_signal)
                    blockedByPowerOff -> powerOffActionHint
                    !available -> stringResource(
                        (unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE).messageResource()
                    )
                    else -> appearance.state?.let {
                        stringResource(
                            R.string.screen_setting_state,
                            if (isDemonstrating) stringResource(R.string.screen_simulated_setting) else stringResource(R.string.screen_setting),
                            it
                        )
                    }
                },
                active = appearance.active.takeUnless { recorded || blockedByPowerOff },
                isToggle = !recorded && appearance.active != null && action != AcAction.TIMER,
                onClick = {
                    if (isInvalid && onInspectInvalidButton != null) {
                        onInspectInvalidButton(button)
                    } else {
                        click(button) {
                            when (action) {
                                AcAction.MODE -> onCycleMode()
                                AcAction.FAN -> onCycleWind()
                                AcAction.TIMER -> showTimer = true
                                else -> onAction(action, 0)
                            }
                        }
                    }
                },
                onLongClick = onLearnButton?.let { learn -> { learn(button) } },
                onSelectState = when {
                    canSelect -> ({
                        scope.launch {
                            choices = onLoadChoices(action)
                            openChoiceAction = if (choices.isNotEmpty()) action else openChoiceAction.takeUnless { it == action }
                        }
                    })
                    recorded && !isLearningMode && button.hasSignal && onButtonActionMenu != null -> ({
                        onButtonActionMenu(button)
                    })
                    else -> null
                },
                isLearningMode = isLearningMode,
                enabled = isLearningMode || available,
                showSelectionEntry = !recorded && !isInvalid && !blockedByPowerOff && hasDirectChoices,
                onUnavailable = if (!available && !isLearningMode) ({
                    onUnavailable(
                        button,
                        when {
                            recorded -> AcUnavailableReason.MISSING_SIGNAL
                            blockedByPowerOff -> AcUnavailableReason.STATE_RESTRICTED
                            else -> unavailableReasons[action] ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE
                        }
                    )
                }) else null,
                badge = if (isInvalid) ({ ControlPanelInvalidKeyBadge(Modifier.align(Alignment.TopEnd)) }) else null
            )
            ExpressiveDropdownMenu(
                expanded = showChoices && !isLearningMode && !blockedByPowerOff && isLifecycleResumed(),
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
                onRepeat = if ((isInvalid && onInspectInvalidButton != null) || onButtonActionMenu != null) null else onRepeatButton?.let { { it(button) } },
                onLongClick = onLearnButton?.let { { it(button) } },
                onSelectState = if (!isLearningMode && button.hasSignal && onButtonActionMenu != null) {
                    { onButtonActionMenu(button) }
                } else null,
                showSelectionEntry = false,
                isLearningMode = isLearningMode,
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
                        val columns = org.qinyan.rimoat.ui.components.extensionColumns(
                            displayButtons.map {
                                it.acAction?.let { action -> stringResource(action.labelRes) } ?: localizedAcRawButtonLabel(it)
                            },
                            maxWidth
                        ).coerceAtMost(displayButtons.size.coerceAtLeast(1))
                        Column(verticalArrangement = Arrangement.spacedBy(org.qinyan.rimoat.ui.components.RemoteControlSizes.RowGap)) {
                            displayButtons.chunked(columns).forEach { row ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(org.qinyan.rimoat.ui.components.RemoteControlSizes.ColumnGap)
                                ) {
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
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.extraLarge),
                verticalAlignment = Alignment.Top
            ) {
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
            RemoteFunctionGroups(
                allExtendedButtons, onSendButton, onLearnButton, isLearningMode, onRepeatButton,
                preserveOrder = true, buttonContent = renderExtensionButton,
                buttonLabel = { it.acAction?.let { action -> context.getString(action.labelRes) } ?: localizedAcRawButtonLabel(it, context) }
            )
        }
    }
}

@Composable
private fun StaticAcSourceStatusBadge(isDemonstrating: Boolean) {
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
}

@Composable
private fun StaticAcSceneHeroCard(
    profile: RemoteProfile,
    partition: StaticAcPartition,
    isDemonstrating: Boolean,
    isLearningMode: Boolean,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    onRepeatButton: ((RemoteButton) -> Unit)?,
    onUnavailable: (RemoteButton) -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = ExpressiveSurface.card,
        modifier = Modifier.fillMaxWidth().testTag("ac_static_scene_hero")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            StaticAcSourceStatusBadge(isDemonstrating = isDemonstrating)
            val powerButtons = listOfNotNull(partition.powerOff, partition.powerOn)
            if (powerButtons.isNotEmpty()) {
                SectionHeader(
                    text = stringResource(R.string.control_ac_static_power_off_section),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)
                ) {
                    powerButtons.forEach { button ->
                        val fallbackLabel = when (button.acAction) {
                            AcAction.POWER_OFF -> stringResource(R.string.control_power_off)
                            AcAction.POWER_ON -> stringResource(R.string.control_power_on)
                            else -> localizedButtonLabel(button)
                        }
                        ControlPanelStandaloneButton(
                            profile = profile,
                            button = button,
                            label = if (button.builtinLabel == null && button.catalogLabel == null && button.label.isNotBlank() &&
                                button.label != button.acAction?.name
                            ) button.label else fallbackLabel,
                            iconName = "power",
                            onSendButton = onSendButton,
                            onLearnButton = onLearnButton,
                            isLearningMode = isLearningMode,
                            onRepeatButton = onRepeatButton,
                            onUnavailable = onUnavailable,
                            onInspectInvalidButton = onInspectInvalidButton,
                            onButtonActionMenu = onButtonActionMenu,
                            variant = RemoteButtonVariant.POWER,
                            diameter = 72.dp
                        )
                    }
                }
            }
        }
    }
}

private fun resolveSceneIcon(button: RemoteButton): ImageVector {
    button.catalogLabel?.mode?.let { mode ->
        return when (mode) {
            AcMode.COOL -> Icons.Rounded.AcUnit
            AcMode.HEAT -> Icons.Rounded.WbSunny
            AcMode.DRY -> Icons.Rounded.WaterDrop
            AcMode.FAN -> Icons.Rounded.Air
            AcMode.AUTO -> Icons.Rounded.Thermostat
        }
    }
    return when (button.key) {
        ButtonKey.QUICK_COOL -> Icons.Rounded.AcUnit
        ButtonKey.QUICK_HEAT -> Icons.Rounded.WbSunny
        ButtonKey.SLEEP -> Icons.Rounded.Bedtime
        ButtonKey.DRY -> Icons.Rounded.WaterDrop
        else -> resolveButtonIcon(button) ?: Icons.Rounded.Thermostat
    }
}

@Composable
private fun StaticAcScenesCard(
    profile: RemoteProfile,
    scenes: List<RemoteButton>,
    isLearningMode: Boolean,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    onUnavailable: (RemoteButton) -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?
) {
    RemoteKeyCard(modifier = Modifier.testTag("ac_static_scenes_card")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionHeader(
                text = stringResource(R.string.control_ac_static_scenes_section),
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val density = androidx.compose.ui.platform.LocalDensity.current
                val columns = if (maxWidth >= 340.dp && density.fontScale < 1.5f && scenes.size >= 2) 2 else 1
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    scenes.chunked(columns).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            row.forEach { button ->
                                StaticAcSceneTile(
                                    profile = profile,
                                    button = button,
                                    isLearningMode = isLearningMode,
                                    onSendButton = onSendButton,
                                    onLearnButton = onLearnButton,
                                    onUnavailable = onUnavailable,
                                    onInspectInvalidButton = onInspectInvalidButton,
                                    onButtonActionMenu = onButtonActionMenu,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StaticAcSceneTile(
    profile: RemoteProfile,
    button: RemoteButton,
    isLearningMode: Boolean,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    onUnavailable: (RemoteButton) -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)?,
    onButtonActionMenu: ((RemoteButton) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val label = localizedButtonLabel(button, context)
    val enabled = isLearningMode || button.hasSignal
    val isInvalid = !isLearningMode && button.hasSignal && profile.resolveMatchConclusion(button).isInvalid
    val isUnlearnedCustom = !isLearningMode && !button.hasSignal && button.id.startsWith("custom_") && onButtonActionMenu != null
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberExpressiveShape(interactionSource, RoundedCornerShape(18.dp), RoundedCornerShape(24.dp))
    val containerColor = when {
        isLearningMode -> MaterialTheme.colorScheme.surfaceContainerLow
        enabled -> if (ExpressiveSurface.isDark) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val iconContainer = when {
        isInvalid -> MaterialTheme.colorScheme.errorContainer
        enabled -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val iconTint = when {
        isInvalid -> MaterialTheme.colorScheme.onErrorContainer
        enabled -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val subtitleText = when {
        isLearningMode -> stringResource(R.string.control_ac_static_scene_learn_hint)
        isInvalid -> stringResource(R.string.match_key_state_invalid)
        !button.hasSignal -> stringResource(R.string.control_ac_static_scene_missing_signal)
        else -> stringResource(R.string.control_ac_static_scene_send_hint)
    }
    val spokenLabel = if (isLearningMode) stringResource(R.string.control_learn, label) else label
    val manageLabel = if (!isLearningMode && onButtonActionMenu != null) {
        stringResource(R.string.button_action_menu_a11y, label)
    } else null
    val triggerClick: () -> Unit = {
        HapticHelper.performRemoteClick(haptic, context)
        when {
            isLearningMode -> onLearnButton?.invoke(button)
            isUnlearnedCustom && onButtonActionMenu != null -> onButtonActionMenu(button)
            !button.hasSignal -> onUnavailable(button)
            isInvalid && onInspectInvalidButton != null -> onInspectInvalidButton(button)
            else -> onSendButton(button)
        }
    }
    val triggerLongClick: (() -> Unit)? = if (!isLearningMode && onButtonActionMenu != null) {
        {
            HapticHelper.performSelection(haptic, context)
            onButtonActionMenu(button)
        }
    } else null

    EnsureSilentInteraction {
        Surface(
            shape = shape,
            color = containerColor,
            border = if (isLearningMode) BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)) else null,
            modifier = modifier
                .clip(shape)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = androidx.compose.material3.ripple(),
                    onClick = triggerClick,
                    onLongClick = triggerLongClick
                )
                .testTag("ac_static_scene_${button.id}")
                .clearAndSetSemantics {
                    role = Role.Button
                    contentDescription = spokenLabel
                    stateDescription = subtitleText
                    onClick { triggerClick(); true }
                    if (triggerLongClick != null && manageLabel != null) {
                        onLongClick(manageLabel) { triggerLongClick(); true }
                        customActions = listOf(CustomAccessibilityAction(manageLabel) { triggerLongClick(); true })
                    }
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = iconContainer,
                    contentColor = iconTint,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = resolveSceneIcon(button),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isInvalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = if (isLearningMode) Icons.Rounded.School else Icons.Rounded.Sensors,
                    contentDescription = null,
                    tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
