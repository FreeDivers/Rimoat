@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import android.content.Context
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveDockedActionBar
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.RemoteButtonView
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.isPowerKey
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.remoteFunctionGroup
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingCandidateStatus
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.activePairingStageButton
import org.qinyan.rimoat.ui.viewmodel.isAvailableForPairing
import org.qinyan.rimoat.ui.viewmodel.mergeModelPairingButtons
import org.qinyan.rimoat.ui.viewmodel.preferredAutoSweepKey
import org.qinyan.rimoat.ui.viewmodel.switchablePairingStageKeys

internal fun pairingKeys(state: AddRemoteUiState): List<RemoteButton> =
    mergeModelPairingButtons(state.primaryTestKey, state.secondaryTestKey, state.allPreviewButtons)

internal fun recommendedPairingKeys(
    keys: List<RemoteButton>,
    ranked: List<String>,
    recommendedKeyId: String? = null,
    confirmedIds: Collection<String> = emptyList()
): List<RemoteButton> {
    val available = keys.filter { it.isAvailableForPairing() }
    val byId = available.associateBy { it.id }
    val prioritized = buildList {
        if (recommendedKeyId != null) byId[recommendedKeyId]?.let(::add)
        ranked.mapNotNullTo(this, byId::get)
        confirmedIds.mapNotNullTo(this, byId::get)
        addAll(available.filter { it.label.toIntOrNull() == null })
        addAll(available)
    }
    return prioritized.distinctBy { it.id }.take(6)
}

@androidx.annotation.VisibleForTesting
fun pairingKeyGroup(button: RemoteButton, context: Context): String = when {
    button.label.toIntOrNull() in 0..9 -> context.getString(R.string.screen_number_keys)
    button.isPowerKey() -> context.getString(R.string.screen_power_group)
    button.key in pairingNavigationKeys -> context.getString(R.string.screen_navigation_sources)
    button.key in pairingVolumeChannelKeys -> context.getString(R.string.screen_volume_channels)
    else -> context.getString(remoteFunctionGroup(button).labelRes)
}

private val pairingNavigationKeys = setOf(
    ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT,
    ButtonKey.OK, ButtonKey.BACK, ButtonKey.HOME, ButtonKey.MENU, ButtonKey.SOURCE, ButtonKey.INFO
)

private val pairingVolumeChannelKeys = setOf(
    ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE,
    ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN
)

@Composable
fun CodeMatchingWizardView(
    state: AddRemoteUiState,
    onTestKey: (RemoteButton) -> Unit,
    onNextModel: () -> Unit,
    onPrevModel: () -> Unit,
    onMatched: () -> Unit,
    onConfirmTest: (Boolean) -> Unit = {},
    onSelectModel: (String) -> Unit = {},
    onSwitchKey: (() -> Unit)? = null,
    onUndoFeedback: (() -> Unit)? = null,
    onToggleAutoSweep: (() -> Unit)? = null,
    onStopAutoSweep: () -> Unit = {},
    onPreviousSweepGroup: (() -> Unit)? = null,
    onDismissAllNoResponse: () -> Unit = {},
    onRestartMatching: () -> Unit = {},
    showActions: Boolean = true,
    captureActions: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val screenActive = isLifecycleResumed()
    val busy = state.isSendingTest || state.isLoading
    val prevCodeLabel = stringResource(R.string.screen_previous_code)
    val nextCodeLabel = stringResource(R.string.screen_next_code)
    val wide = rememberWideLayout()
    var showSchemeDialog by rememberSaveable(state.sessionRevision, state.selectedBrand?.brandIdx) {
        mutableStateOf(false)
    }
    var localFocusedKeyId by remember(state.currentRemote?.remoteId, state.observations) {
        mutableStateOf<String?>(null)
    }
    val latestStopAutoSweep by rememberUpdatedState(onStopAutoSweep)
    LaunchedEffect(screenActive, showSchemeDialog, state.showAllNoResponseDialog) {
        if (!screenActive || showSchemeDialog || state.showAllNoResponseDialog) {
            latestStopAutoSweep()
        }
    }
    var lastHandledSweepEmitSeq by rememberSaveable { mutableIntStateOf(state.autoSweepEmitSeq) }
    LaunchedEffect(state.autoSweepEmitSeq) {
        if (state.autoSweepEmitSeq > lastHandledSweepEmitSeq) {
            lastHandledSweepEmitSeq = state.autoSweepEmitSeq
            HapticHelper.performTestEmit(haptic, context)
        }
    }

    val canPrevModel = !busy && state.prevActiveCandidateIndex() != null
    val canNextModel = !busy && state.nextActiveCandidateIndex() != null
    val canShowAutoSweep = onToggleAutoSweep != null && state.remotes.size > 1
    val canShowUndo = onUndoFeedback != null && state.canUndoFeedback && !state.isAutoSweeping
    val autoSweepKey = remember(
        state.primaryTestKey,
        state.secondaryTestKey,
        state.allPreviewButtons,
        state.observations,
        state.acTrialState,
        state.focusedKeyId
    ) {
        preferredAutoSweepKey(state)
    }
    val stageHintMessage: Pair<String, String>? = when {
        state.isAutoSweeping -> {
            val sweptLabel = (state.nextSweepKey ?: state.testedButton ?: autoSweepKey)?.let { localizedButtonLabel(it, context) }
            sweptLabel?.let {
                "pairing_auto_sweep_hint" to stringResource(R.string.pairing_auto_sweep_hint, it)
            }
        }
        state.autoAdvanceNotice != null -> {
            val count = state.autoAdvanceNotice.eliminatedCount
            "pairing_auto_advance_hint" to pluralStringResource(
                R.plurals.pairing_auto_advanced_notice,
                count,
                count
            )
        }
        else -> null
    }

    val schemeHeader: @Composable () -> Unit = {
        val currentRealModel = state.currentRemote?.realModelName
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (wide) 0.dp else Spacing.large,
                    vertical = Spacing.compact
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ActionIconButton(prevCodeLabel, onPrevModel, enabled = canPrevModel) {
                Icon(Icons.AutoMirrored.Rounded.NavigateBefore, contentDescription = null)
            }
            if (state.remotes.size > 1) {
                val selectSchemeLabel = stringResource(R.string.pairing_action_select_scheme)
                TextButton(
                    onClick = {
                        HapticHelper.performSelection(haptic, context)
                        showSchemeDialog = true
                    },
                    enabled = !busy,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { onClick(label = selectSchemeLabel, action = null) }
                        .testTag("pairing_select_scheme_button")
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(
                                    R.string.screen_code_position,
                                    state.currentRemoteIndex + 1,
                                    state.remotes.size
                                ),
                                modifier = Modifier.semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.width(Spacing.compact))
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        ExpandSection(
                            visible = currentRealModel != null,
                            compact = true
                        ) {
                            Text(
                                text = currentRealModel.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("pairing_current_model_name")
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(
                            R.string.screen_code_position,
                            state.currentRemoteIndex + 1,
                            state.remotes.size
                        ),
                        modifier = Modifier.semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    ExpandSection(
                        visible = currentRealModel != null,
                        compact = true
                    ) {
                        Text(
                            text = currentRealModel.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("pairing_current_model_name")
                        )
                    }
                }
            }
            ActionIconButton(nextCodeLabel, onNextModel, enabled = canNextModel) {
                Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = null)
            }
        }
    }

    val stageControlsAndHints: @Composable () -> Unit = {
        val toggleColors = expressiveToggleButtonColors()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (wide) 0.dp else Spacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.compact)
        ) {
            InlineNotice(
                value = stageHintMessage,
                modifier = Modifier.fillMaxWidth()
            ) { (hintTag, text) ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.compact)
                        .testTag(hintTag)
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.medium, vertical = Spacing.small)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
            if (canShowAutoSweep || canShowUndo) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(Spacing.compact)
                ) {
                    if (canShowAutoSweep) {
                        val sweepEnabled = !state.isSaving &&
                            (state.isAutoSweeping || (!state.autoSweepComplete && !busy && autoSweepKey != null))
                        ToggleButton(
                            checked = state.isAutoSweeping,
                            onCheckedChange = {
                                HapticHelper.performSelection(haptic, context)
                                onToggleAutoSweep?.invoke()
                            },
                            enabled = sweepEnabled,
                            colors = toggleColors,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pairing_auto_sweep_toggle")
                        ) {
                            Icon(
                                imageVector = if (state.isAutoSweeping) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(
                                    when {
                                        state.isAutoSweeping -> R.string.pairing_action_stop_auto_sweep
                                        state.autoSweepComplete -> R.string.pairing_sweep_complete
                                        state.hasSweepHistory -> R.string.pairing_action_resume_sweep
                                        else -> R.string.pairing_action_auto_sweep
                                    }
                                ),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                    if (state.canReturnToPreviousGroup && onPreviousSweepGroup != null) {
                        TextButton(
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                onPreviousSweepGroup()
                            },
                            enabled = !busy && !state.isSaving,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp).testTag("pairing_sweep_previous")
                        ) {
                            Text(stringResource(R.string.pairing_action_previous_group))
                        }
                    }
                    if (canShowUndo) {
                        TextButton(
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                onUndoFeedback?.invoke()
                            },
                            enabled = !busy && !state.isSaving,
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pairing_undo_feedback_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.pairing_action_undo),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }

    val singleKeyStage: @Composable () -> Unit = {
        MotionContent(
            targetState = state,
            contentKey = { it.currentRemote?.remoteId ?: "empty" },
            isBack = { from, to -> to.currentRemoteIndex < from.currentRemoteIndex },
            discardSavedStateOnExit = { true },
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val pageBusy = page.isSendingTest || page.isLoading
            val effectivePage = if (onSwitchKey == null && page.focusedKeyId == null && localFocusedKeyId != null) {
                page.copy(focusedKeyId = localFocusedKeyId)
            } else {
                page
            }
            val switchableKeys = remember(
                effectivePage.primaryTestKey,
                effectivePage.secondaryTestKey,
                effectivePage.allPreviewButtons,
                effectivePage.observations,
                effectivePage.recommendedKeyId,
                effectivePage.distinguishingKeys,
                effectivePage.acTrialState
            ) {
                switchablePairingStageKeys(effectivePage)
            }
            val stageButton = remember(
                effectivePage,
                switchableKeys
            ) {
                activePairingStageButton(effectivePage)
            }
            val canSwitchKey = switchableKeys.size > 1

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val viewportHeight = maxHeight
                val compactHeight = viewportHeight < 280.dp
                val keyDiameter = if (compactHeight) 80.dp else 96.dp
                val cardVerticalPadding = if (compactHeight) 20.dp else 36.dp
                val switchTopGap = if (compactHeight) Spacing.medium else Spacing.extraLarge

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = viewportHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = if (wide) 0.dp else Spacing.large,
                            vertical = Spacing.small
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    captureActions?.invoke()
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = ExpressiveSurface.card,
                        modifier = Modifier
                            .widthIn(max = 380.dp)
                            .fillMaxWidth()
                            .testTag("pairing_single_key_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.extraLarge, vertical = cardVerticalPadding),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            StateSwap(
                                target = stageButton,
                                contentKey = { it?.id ?: "empty" },
                                modifier = Modifier.fillMaxWidth()
                            ) { button ->
                                if (button != null) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val motion = AppMotion.current
                                        val observation = effectivePage.observations[button.id]
                                        val result = observation?.result
                                        val isPending = effectivePage.testedButton?.id == button.id &&
                                            (effectivePage.isSendingTest || effectivePage.canConfirmTest)
                                        val isValid = result == PairingResult.VALID && !isPending
                                        val isInvalid = result == PairingResult.INVALID && !isPending
                                        val acBoundaryReason = button.acAction?.let { action ->
                                            effectivePage.acTrialState?.settings?.temperatureBoundaryReason(action)
                                        }
                                        val statusLabel = when (acBoundaryReason) {
                                            AcUnavailableReason.TEMPERATURE_MINIMUM ->
                                                stringResource(R.string.control_reason_temperature_minimum)
                                            AcUnavailableReason.TEMPERATURE_MAXIMUM ->
                                                stringResource(R.string.control_reason_temperature_maximum)
                                            else -> stringResource(
                                                when (result) {
                                                    PairingResult.VALID -> R.string.pairing_result_valid
                                                    PairingResult.INVALID -> R.string.pairing_result_invalid
                                                    else -> R.string.pairing_result_untested
                                                }
                                            )
                                        }
                                        val showBadge = isValid || isInvalid
                                        var lastBadgeResult by remember(button.id) {
                                            mutableStateOf(
                                                result.takeIf {
                                                    it == PairingResult.VALID || it == PairingResult.INVALID
                                                }
                                            )
                                        }
                                        if (showBadge) lastBadgeResult = result

                                        RemoteButtonView(
                                            label = localizedButtonLabel(button, context),
                                            iconName = button.iconName,
                                            onClick = { onTestKey(button) },
                                            enabled = !pageBusy &&
                                                button.isAvailableForPairing() &&
                                                acBoundaryReason == null,
                                            currentState = statusLabel,
                                            active = isPending,
                                            isToggle = false,
                                            variant = RemoteButtonVariant.STANDARD,
                                            diameter = keyDiameter,
                                            buttonId = button.id,
                                            builtinLabel = button.builtinLabel,
                                            buttonKey = button.key,
                                            containerColor = if (isValid) {
                                                MaterialTheme.colorScheme.primaryContainer
                                            } else {
                                                null
                                            },
                                            contentColor = if (isValid) {
                                                MaterialTheme.colorScheme.onPrimaryContainer
                                            } else {
                                                null
                                            },
                                            labelStyle = MaterialTheme.typography.headlineSmall.copy(
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            labelTopSpacing = Spacing.medium,
                                            badge = {
                                                androidx.compose.animation.AnimatedVisibility(
                                                    visible = showBadge,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .clearAndSetSemantics { },
                                                    enter = scaleIn(
                                                        animationSpec = motion.fastSpatialSpec(),
                                                        initialScale = 0.6f
                                                    ) + fadeIn(motion.fastEffectsSpec()),
                                                    exit = scaleOut(
                                                        animationSpec = AppMotion.compactLayoutSpatialSpec(),
                                                        targetScale = 0.6f
                                                    ) + fadeOut(motion.fastEffectsSpec())
                                                ) {
                                                    val shownResult = if (showBadge) result else lastBadgeResult
                                                    if (shownResult == PairingResult.VALID ||
                                                        shownResult == PairingResult.INVALID
                                                    ) {
                                                        val badgeValid = shownResult == PairingResult.VALID
                                                        Box(
                                                            modifier = Modifier
                                                                .size(24.dp)
                                                                .background(ExpressiveSurface.card, CircleShape)
                                                                .padding(2.dp)
                                                                .background(
                                                                    if (badgeValid) MaterialTheme.colorScheme.primary
                                                                    else MaterialTheme.colorScheme.error,
                                                                    CircleShape
                                                                ),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Icon(
                                                                imageVector = if (badgeValid) Icons.Rounded.Check
                                                                else Icons.Rounded.Close,
                                                                contentDescription = null,
                                                                tint = if (badgeValid) MaterialTheme.colorScheme.onPrimary
                                                                else MaterialTheme.colorScheme.onError,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            ExpandSection(
                                visible = canSwitchKey,
                                compact = true
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Spacer(Modifier.height(switchTopGap))
                                    TextButton(
                                        onClick = {
                                            HapticHelper.performSelection(haptic, context)
                                            if (onSwitchKey != null) {
                                                onSwitchKey()
                                            } else if (switchableKeys.size > 1) {
                                                val currentIdx = switchableKeys.indexOfFirst { it.id == stageButton?.id }
                                                val next = switchableKeys[
                                                    if (currentIdx >= 0) (currentIdx + 1) % switchableKeys.size else 0
                                                ]
                                                localFocusedKeyId = next.id
                                            }
                                        },
                                        enabled = !pageBusy,
                                        shapes = ButtonDefaults.shapes(),
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("pairing_switch_key_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SwapHoriz,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.pairing_action_switch_key),
                                            style = MaterialTheme.typography.labelLarge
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

    if (wide) {
        TwoPaneLayout(
            modifier = Modifier.fillMaxSize(),
            primary = singleKeyStage,
            secondary = {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    schemeHeader()
                    stageControlsAndHints()
                    if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
                }
            }
        )
    } else {
        Column(Modifier.fillMaxSize()) {
            schemeHeader()
            stageControlsAndHints()
            Box(Modifier.weight(1f).fillMaxWidth()) { singleKeyStage() }
            if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
        }
    }

    if (showSchemeDialog && screenActive && state.remotes.size > 1) {
        val hasFiltering = state.candidateStatus == PairingCandidateStatus.NARROWED ||
            state.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ||
            state.candidateStatus == PairingCandidateStatus.CONTRADICTORY
        val (activeEntries, excludedEntries) = remember(
            hasFiltering, state.remotes, state.candidateMismatchCounts, state.activeCandidateIds
        ) {
            if (hasFiltering) {
                state.remotes.withIndex().partition { (_, model) ->
                    val mismatch = state.candidateMismatchCounts[model.remoteId] ?: 0
                    val isCompatible = state.activeCandidateIds.isEmpty() || model.remoteId in state.activeCandidateIds
                    mismatch == 0 && isCompatible
                }
            } else {
                emptyList<IndexedValue<IrRemoteModel>>() to emptyList<IndexedValue<IrRemoteModel>>()
            }
        }
        val splitSections = hasFiltering && activeEntries.isNotEmpty() && excludedEntries.isNotEmpty()
        MotionAlertDialog(
            onDismissRequest = { showSchemeDialog = false },
            modifier = Modifier.safeDrawingPadding(),
            title = { Text(stringResource(R.string.pairing_select_scheme_title)) },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("pairing_scheme_list"),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    if (splitSections) {
                        item(key = "section_active") {
                            SectionHeader(
                                text = stringResource(R.string.pairing_scheme_group_active, activeEntries.size),
                                modifier = Modifier.padding(top = Spacing.compact, bottom = Spacing.compact)
                            )
                        }
                        itemsIndexed(
                            items = activeEntries,
                            key = { _, (_, model) -> "active_${model.remoteId}" }
                        ) { rowIndex, (originalIndex, model) ->
                            val matchCount = state.candidateMatchCounts[model.remoteId] ?: 0
                            ExpressiveSingleChoiceRow(
                                title = stringResource(
                                    R.string.screen_code_position,
                                    originalIndex + 1,
                                    state.remotes.size
                                ),
                                selected = originalIndex == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(model.remoteId)
                                },
                                index = rowIndex,
                                count = activeEntries.size,
                                description = model.realModelName,
                                icon = if (matchCount > 0) Icons.Rounded.CheckCircle
                                else Icons.Rounded.RadioButtonUnchecked,
                                enabled = !busy
                            )
                        }
                        item(key = "section_excluded") {
                            SectionHeader(
                                text = stringResource(R.string.pairing_scheme_group_excluded, excludedEntries.size),
                                modifier = Modifier.padding(top = Spacing.medium, bottom = Spacing.compact)
                            )
                        }
                        itemsIndexed(
                            items = excludedEntries,
                            key = { _, (_, model) -> "excluded_${model.remoteId}" }
                        ) { rowIndex, (originalIndex, model) ->
                            ExpressiveSingleChoiceRow(
                                title = stringResource(
                                    R.string.screen_code_position,
                                    originalIndex + 1,
                                    state.remotes.size
                                ),
                                selected = originalIndex == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(model.remoteId)
                                },
                                index = rowIndex,
                                count = excludedEntries.size,
                                description = model.realModelName,
                                icon = Icons.Rounded.Cancel,
                                enabled = !busy
                            )
                        }
                    } else {
                        itemsIndexed(
                            items = state.remotes,
                            key = { _, model -> model.remoteId }
                        ) { index, model ->
                            val matchCount = state.candidateMatchCounts[model.remoteId] ?: 0
                            val mismatchCount = state.candidateMismatchCounts[model.remoteId] ?: 0
                            val isCompatible = state.activeCandidateIds.isEmpty() ||
                                model.remoteId in state.activeCandidateIds
                            val isExcluded = hasFiltering && (mismatchCount > 0 || !isCompatible)
                            val rowIcon = when {
                                !hasFiltering -> null
                                isExcluded -> Icons.Rounded.Cancel
                                matchCount > 0 -> Icons.Rounded.CheckCircle
                                else -> Icons.Rounded.RadioButtonUnchecked
                            }
                            ExpressiveSingleChoiceRow(
                                title = stringResource(
                                    R.string.screen_code_position,
                                    index + 1,
                                    state.remotes.size
                                ),
                                selected = index == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(model.remoteId)
                                },
                                index = index,
                                count = state.remotes.size,
                                description = model.realModelName,
                                icon = rowIcon,
                                enabled = !busy
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showSchemeDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }

    if (state.showAllNoResponseDialog && screenActive) {
        MotionAlertDialog(
            onDismissRequest = onDismissAllNoResponse,
            modifier = Modifier
                .safeDrawingPadding()
                .testTag("pairing_all_unresponsive_dialog"),
            title = { Text(stringResource(R.string.pairing_all_unresponsive_title)) },
            text = { Text(stringResource(R.string.pairing_all_unresponsive_message)) },
            confirmButton = {
                Button(
                    onClick = {
                        HapticHelper.performRemoteClick(haptic, context)
                        onDismissAllNoResponse()
                        onRestartMatching()
                    },
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pairing_all_unresponsive_restart"),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.pairing_restart))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        HapticHelper.performSelection(haptic, context)
                        onDismissAllNoResponse()
                    },
                    enabled = !busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pairing_all_unresponsive_continue"),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.pairing_action_continue_trying))
                }
            }
        )
    }
}

@Composable
fun CodeMatchingActions(
    state: AddRemoteUiState,
    onMatched: () -> Unit,
    onConfirmTest: (Boolean) -> Unit
) {
    val wide = rememberWideLayout()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val noResponse = stringResource(R.string.screen_no_response)
    val responded = stringResource(R.string.screen_responded)
    val busy = state.isSendingTest || state.isLoading
    val activeQuestion = if (state.canConfirmTest) {
        state.testedButton?.let { localizedButtonLabel(it, context) }
    } else {
        null
    }

    val actionContent: @Composable () -> Unit = {
        StateSwap(
            target = activeQuestion,
            contentKey = { it != null },
            modifier = Modifier.fillMaxWidth()
        ) { question ->
            if (question != null) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    Text(
                        text = stringResource(R.string.screen_response_question, question),
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = TextDirection.ContentOrLtr
                        ),
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                    val canAnswer = state.canConfirmTest && !busy && state.testedButton != null
                    val measurer = rememberTextMeasurer()
                    val labelStyle = MaterialTheme.typography.labelLarge
                    val density = LocalDensity.current
                    val layoutDirection = LocalLayoutDirection.current
                    val contentPadding = ButtonDefaults.ContentPadding
                    val sideBySideWidth = remember(
                        noResponse,
                        responded,
                        labelStyle,
                        density,
                        layoutDirection,
                        measurer,
                        contentPadding
                    ) {
                        val labelWidth = with(density) {
                            maxOf(
                                measurer.measure(noResponse, labelStyle, softWrap = false).size.width,
                                measurer.measure(responded, labelStyle, softWrap = false).size.width
                            ).toDp()
                        }
                        (labelWidth + contentPadding.calculateLeftPadding(layoutDirection) +
                            contentPadding.calculateRightPadding(layoutDirection)) * 2 + Spacing.medium
                    }
                    BoxWithConstraints(
                        Modifier
                            .fillMaxWidth()
                            .testTag("pairing_answers_group")
                    ) {
                        val answerNo = {
                            HapticHelper.performSelection(haptic, context)
                            onConfirmTest(false)
                        }
                        val answerYes = {
                            HapticHelper.performSelection(haptic, context)
                            onConfirmTest(true)
                        }
                        if (maxWidth >= sideBySideWidth) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                            ) {
                                FilledTonalButton(
                                    onClick = answerNo,
                                    shapes = ButtonDefaults.shapes(),
                                    enabled = canAnswer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = noResponse,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = answerYes,
                                    shapes = ButtonDefaults.shapes(),
                                    enabled = canAnswer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = responded,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(Spacing.small)
                            ) {
                                FilledTonalButton(
                                    onClick = answerNo,
                                    shapes = ButtonDefaults.shapes(),
                                    enabled = canAnswer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = noResponse,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = answerYes,
                                    shapes = ButtonDefaults.shapes(),
                                    enabled = canAnswer,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        text = responded,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val hasVerified = state.verifiedCount > 0
                val useCodeEnabled = state.currentRemote != null && !busy
                Box(
                    Modifier
                        .fillMaxWidth()
                        .testTag("pairing_confirmation_toolbar")
                ) {
                    if (hasVerified) {
                        Button(
                            onClick = onMatched,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            enabled = useCodeEnabled,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(Spacing.small))
                            Text(stringResource(R.string.screen_use_code))
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onMatched,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            enabled = useCodeEnabled,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.screen_use_code))
                        }
                    }
                }
            }
        }
    }

    if (wide) {
        Surface(
            shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
            color = ExpressiveSurface.card
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.page, vertical = Spacing.large)
            ) {
                actionContent()
            }
        }
    } else {
        ExpressiveDockedActionBar {
            actionContent()
        }
    }
}
