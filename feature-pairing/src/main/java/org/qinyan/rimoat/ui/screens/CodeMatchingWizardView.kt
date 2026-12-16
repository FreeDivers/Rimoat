@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.ExpressiveDockedActionBar
import org.qinyan.rimoat.ui.components.isPowerKey

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.viewmodel.AcTrialDisplayState
import org.qinyan.rimoat.ui.viewmodel.AcTrialStatus
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingCandidateStatus
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.isAvailableForPairing
import org.qinyan.rimoat.ui.viewmodel.mergeModelPairingButtons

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

internal fun pairingKeyGroup(button: RemoteButton, context: Context): String = when {
    button.label.toIntOrNull() in 0..9 -> context.getString(R.string.screen_number_keys)
    button.isPowerKey() -> context.getString(R.string.screen_power_group)
    button.key in pairingNavigationKeys -> context.getString(R.string.screen_navigation_sources)
    button.key in pairingVolumeChannelKeys -> context.getString(R.string.screen_volume_channels)
    else -> context.getString(remoteFunctionGroup(button).labelRes)
}

private val pairingNavigationKeys = setOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT,
    ButtonKey.OK, ButtonKey.BACK, ButtonKey.HOME, ButtonKey.MENU, ButtonKey.SOURCE, ButtonKey.INFO)
private val pairingVolumeChannelKeys = setOf(ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE,
    ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN)

@Composable
fun CodeMatchingWizardView(
    state: AddRemoteUiState,
    onTestKey: (RemoteButton) -> Unit,
    onNextModel: () -> Unit,
    onPrevModel: () -> Unit,
    onMatched: () -> Unit,
    onConfirmTest: (Boolean) -> Unit = {},
    onSelectModel: (Int) -> Unit = {},
    onRetryNoResponse: () -> Unit = {},
    onSkipNoResponse: () -> Unit = {},
    onUndoFeedback: () -> Unit = {},
    onRestoreCandidates: () -> Unit = {},
    showActions: Boolean = true
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val screenActive = isLifecycleResumed()
    val busy = state.isSendingTest || state.isLoading
    val prevCodeLabel = stringResource(R.string.screen_previous_code)
    val nextCodeLabel = stringResource(R.string.screen_next_code)
    val wide = rememberWideLayout()
    var selectedPage by rememberSaveable { mutableIntStateOf(0) }
    var showSchemeDialog by rememberSaveable(state.sessionRevision, state.selectedBrand?.brandIdx) {
        mutableStateOf(false)
    }

    val navKeys = remember(state.primaryTestKey, state.secondaryTestKey, state.allPreviewButtons) {
        pairingKeys(state)
    }
    val recommendedButton = remember(navKeys, state.recommendedKeyId) {
        state.recommendedKeyId?.let { targetId -> navKeys.firstOrNull { it.id == targetId } }
    }
    val recommendedLabel = if (state.remotes.size > 1 && recommendedButton != null && !state.isConvergedReadyToSave) {
        stringResource(R.string.pairing_recommended_next_key, localizedButtonLabel(recommendedButton, context))
    } else {
        null
    }
    val autoAdvanceNoticeText = state.autoAdvanceNotice?.let { notice ->
        pluralStringResource(
            R.plurals.pairing_auto_advanced_notice,
            notice.eliminatedCount,
            notice.eliminatedCount
        )
    }
    val statusNotice = when {
        state.remotes.size <= 1 && state.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ->
            stringResource(R.string.pairing_all_no_response_notice)
        state.remotes.size <= 1 && state.isCaptureMatchedSession ->
            pluralStringResource(R.plurals.pairing_capture_matched_candidates, state.remotes.size, state.remotes.size)
        state.remotes.size <= 1 -> null
        state.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ->
            stringResource(R.string.pairing_all_no_response_notice)
        state.candidateStatus == PairingCandidateStatus.CONTRADICTORY ->
            stringResource(R.string.pairing_contradictory_feedback_notice)
        state.candidateStatus == PairingCandidateStatus.NARROWED ->
            stringResource(
                R.string.pairing_matching_candidates_count,
                state.activeCandidateIds.size,
                state.remotes.size
            )
        state.isCaptureMatchedSession ->
            pluralStringResource(R.plurals.pairing_capture_matched_candidates, state.remotes.size, state.remotes.size)
        else -> null
    }
    val canPrevModel = !busy && state.prevActiveCandidateIndex() != null
    val canNextModel = !busy && state.nextActiveCandidateIndex() != null
    val currentPendingLabel = state.pendingNoResponseButton?.let { localizedButtonLabel(it, context) }
    var lastPendingLabel by remember { mutableStateOf<String?>(null) }
    if (currentPendingLabel != null) lastPendingLabel = currentPendingLabel
    val currentAcTrial = state.acTrialState
    var lastAcTrial by remember { mutableStateOf<AcTrialDisplayState?>(null) }
    if (currentAcTrial != null) lastAcTrial = currentAcTrial

    val navigation: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { maxDetailsHeight ->
        Surface(
            shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
            color = ExpressiveSurface.card,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (wide) 0.dp else Spacing.large, vertical = Spacing.small)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.small, vertical = Spacing.small)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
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
                            Text(
                                stringResource(R.string.screen_code_position, state.currentRemoteIndex + 1, state.remotes.size),
                                modifier = Modifier.semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.width(Spacing.compact))
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            stringResource(R.string.screen_code_position, state.currentRemoteIndex + 1, state.remotes.size),
                            modifier = Modifier
                                .weight(1f)
                                .semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                },
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                    }
                    ActionIconButton(nextCodeLabel, onNextModel, enabled = canNextModel) {
                        Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = null)
                    }
                }

                val detailsModifier = if (!wide && maxDetailsHeight != androidx.compose.ui.unit.Dp.Unspecified) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxDetailsHeight)
                        .verticalScroll(rememberScrollState())
                } else {
                    Modifier.fillMaxWidth()
                }
                Column(detailsModifier) {
                    ExpandSection(
                        visible = currentAcTrial != null,
                        compact = true
                    ) {
                        val shownTrial = currentAcTrial ?: lastAcTrial
                        if (shownTrial != null) {
                            AcTrialStatusCard(
                                trial = shownTrial,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.small, vertical = Spacing.compact)
                            )
                        }
                    }

                    ExpandSection(
                        visible = recommendedLabel != null || statusNotice != null || autoAdvanceNoticeText != null,
                        compact = true
                    ) {
                        StateSwap(
                            target = Triple(recommendedLabel, statusNotice, autoAdvanceNoticeText),
                            compact = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.small, vertical = Spacing.compact)
                        ) { (recText, noticeText, autoText) ->
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(Spacing.compact)
                            ) {
                                if (autoText != null) {
                                    Text(
                                        text = autoText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .testTag("pairing_auto_advance_notice")
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                                if (recText != null) {
                                    Text(
                                        text = recText,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .testTag("pairing_recommended_next_key")
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                                if (noticeText != null) {
                                    Text(
                                        text = noticeText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (state.candidateStatus == PairingCandidateStatus.CONTRADICTORY) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier
                                            .testTag("pairing_candidate_status_notice")
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                            }
                        }
                    }

                    ExpandSection(
                        visible = state.pendingNoResponseButton != null,
                        compact = false
                    ) {
                        val promptKeyLabel = currentPendingLabel ?: lastPendingLabel
                        if (promptKeyLabel != null) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.small, vertical = Spacing.compact),
                                verticalArrangement = Arrangement.spacedBy(Spacing.small)
                            ) {
                                Text(
                                    text = stringResource(R.string.pairing_no_response_prompt, promptKeyLabel),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    FilledTonalButton(
                                        onClick = onRetryNoResponse,
                                        enabled = !busy && state.pendingNoResponseButton != null,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("pairing_retry_no_response")
                                    ) {
                                        Text(stringResource(R.string.pairing_action_retry))
                                    }
                                    FilledTonalButton(
                                        onClick = onSkipNoResponse,
                                        enabled = !busy && state.pendingNoResponseButton != null,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("pairing_skip_no_response")
                                    ) {
                                        Text(stringResource(R.string.pairing_action_skip))
                                    }
                                }
                            }
                        }
                    }

                    ExpandSection(
                        visible = state.canUndoFeedback || state.canRestoreCandidates,
                        compact = true
                    ) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.small, vertical = Spacing.compact),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                            verticalArrangement = Arrangement.spacedBy(Spacing.compact)
                        ) {
                            if (state.canUndoFeedback) {
                                TextButton(
                                    onClick = onUndoFeedback,
                                    enabled = !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("pairing_undo_feedback")
                                ) {
                                    Text(stringResource(R.string.pairing_action_undo))
                                }
                            }
                            if (state.canRestoreCandidates) {
                                TextButton(
                                    onClick = onRestoreCandidates,
                                    enabled = !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("pairing_restore_candidates")
                                ) {
                                    Text(stringResource(R.string.pairing_action_restore_candidates))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    val keysContent: @Composable () -> Unit = {
        MotionContent(
            targetState = state,
            contentKey = { it.currentRemote?.remoteId ?: "empty" },
            isBack = { from, to -> to.currentRemoteIndex < from.currentRemoteIndex },
            discardSavedStateOnExit = { true },
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val pageBusy = page.isSendingTest || page.isLoading
            val keys = remember(page.primaryTestKey, page.secondaryTestKey, page.allPreviewButtons) { pairingKeys(page) }
            val confirmedIds = remember(page.observations) {
                page.observations.entries
                    .filter { it.value.isConfirmed }
                    .sortedByDescending { it.value.sequence }
                    .map { it.key }
            }
            val orderedIds = page.distinguishingKeys.toList()
            val recommended = remember(keys, orderedIds, page.recommendedKeyId, confirmedIds) {
                recommendedPairingKeys(keys, orderedIds, page.recommendedKeyId, confirmedIds)
            }
            val measurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelLarge
            val density = LocalDensity.current
            val locales = LocalConfiguration.current.locales.toLanguageTags()
            val minimumWidth = remember(keys, style, density, locales, context, measurer) {
                with(density) {
                    (keys.maxOfOrNull { measurer.measure(localizedButtonLabel(it, context), style, softWrap = false).size.width } ?: 0).toDp()
                }.plus(Spacing.large).coerceAtLeast(80.dp)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val columns = (((maxWidth - Spacing.extraLarge) + Spacing.medium) / (minimumWidth + Spacing.medium)).toInt().coerceIn(1, 3)
                RemoteControlPages(
                    recommended.isNotEmpty() && keys.size > recommended.size,
                    labels = listOf(stringResource(R.string.screen_test_keys), stringResource(R.string.screen_all_keys)),
                    selectedPage = selectedPage,
                    onPageSelected = { selectedPage = it }
                ) { all ->
                    val groups = if (all || recommended.isEmpty()) keys.groupBy { pairingKeyGroup(it, context) } else linkedMapOf("" to recommended)
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            horizontal = if (wide) 0.dp else Spacing.large,
                            vertical = Spacing.medium
                        ),
                        verticalArrangement = Arrangement.spacedBy(Spacing.large)
                    ) {
                        groups.entries.forEach { (name, buttons) ->
                            item(key = "group_$name") {
                                Surface(
                                    shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
                                    color = ExpressiveSurface.card,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        Modifier.fillMaxWidth().padding(Spacing.large),
                                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                                    ) {
                                        if (name.isNotBlank()) {
                                            SectionHeader(name)
                                        }
                                        buttons.chunked(columns).forEach { row ->
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                                                row.forEach { button ->
                                                    key(button.id) {
                                                        val motion = AppMotion.current
                                                        val observation = page.observations[button.id]
                                                        val result = observation?.result
                                                        val isPending = page.testedButton?.id == button.id &&
                                                            (page.isSendingTest || page.canConfirmTest)
                                                        val isValid = result == PairingResult.VALID && !isPending
                                                        val isInvalid = result == PairingResult.INVALID && !isPending
                                                        val acBoundaryReason = button.acAction?.let { action ->
                                                            page.acTrialState?.settings?.temperatureBoundaryReason(action)
                                                        }
                                                        val statusLabel = when (acBoundaryReason) {
                                                            AcUnavailableReason.TEMPERATURE_MINIMUM ->
                                                                stringResource(R.string.control_reason_temperature_minimum)
                                                            AcUnavailableReason.TEMPERATURE_MAXIMUM ->
                                                                stringResource(R.string.control_reason_temperature_maximum)
                                                            else -> stringResource(when (result) {
                                                                PairingResult.VALID -> R.string.pairing_result_valid
                                                                PairingResult.INVALID -> R.string.pairing_result_invalid
                                                                else -> R.string.pairing_result_untested
                                                            })
                                                        }
                                                        val showBadge = isValid || isInvalid
                                                        var lastBadgeResult by remember {
                                                            mutableStateOf(result.takeIf { it == PairingResult.VALID || it == PairingResult.INVALID })
                                                        }
                                                        if (showBadge) lastBadgeResult = result
                                                        RemoteButtonView(
                                                            localizedButtonLabel(button, context),
                                                            button.iconName,
                                                            { onTestKey(button) },
                                                            Modifier.weight(1f),
                                                            enabled = !pageBusy && button.isAvailableForPairing() && acBoundaryReason == null,
                                                            currentState = statusLabel,
                                                            active = isPending,
                                                            isToggle = false,
                                                            variant = RemoteButtonVariant.STANDARD,
                                                            diameter = RemoteControlSizes.RegularDiameter,
                                                            buttonId = button.id,
                                                            builtinLabel = button.builtinLabel,
                                                            buttonKey = button.key,
                                                            containerColor = if (isValid) MaterialTheme.colorScheme.primaryContainer else null,
                                                            contentColor = if (isValid) MaterialTheme.colorScheme.onPrimaryContainer else null,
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
                                                                    if (shownResult == PairingResult.VALID || shownResult == PairingResult.INVALID) {
                                                                        val badgeValid = shownResult == PairingResult.VALID
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .size(20.dp)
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
                                                                                imageVector = if (badgeValid) Icons.Rounded.Check else Icons.Rounded.Close,
                                                                                contentDescription = null,
                                                                                tint = if (badgeValid) MaterialTheme.colorScheme.onPrimary
                                                                                else MaterialTheme.colorScheme.onError,
                                                                                modifier = Modifier.size(12.dp)
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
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
    }
    if (wide) {
        TwoPaneLayout(
            modifier = Modifier.fillMaxSize(),
            primary = keysContent,
            secondary = {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    navigation(androidx.compose.ui.unit.Dp.Unspecified)
                    if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
                }
            }
        )
    } else {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val maxDetailsHeight = if (state.acTrialState != null) {
                (maxHeight * 0.48f).coerceAtLeast(172.dp)
            } else {
                (maxHeight * 0.36f).coerceAtLeast(132.dp)
            }
            Column(Modifier.fillMaxSize()) {
                navigation(maxDetailsHeight)
                Box(Modifier.weight(1f).fillMaxWidth()) { keysContent() }
                if (showActions) CodeMatchingActions(state, onMatched, onConfirmTest)
            }
        }
    }

    if (showSchemeDialog && screenActive && state.remotes.size > 1) {
        val hasFiltering = state.candidateStatus == PairingCandidateStatus.NARROWED ||
            state.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ||
            state.candidateStatus == PairingCandidateStatus.CONTRADICTORY
        val indexedRemotes = state.remotes.mapIndexed { idx, model -> idx to model }
        val activeEntries = if (hasFiltering) {
            indexedRemotes.filter { (_, model) ->
                val mismatch = state.candidateMismatchCounts[model.remoteId] ?: 0
                val isCompatible = state.activeCandidateIds.isEmpty() || model.remoteId in state.activeCandidateIds
                mismatch == 0 && isCompatible
            }
        } else {
            indexedRemotes
        }
        val excludedEntries = if (hasFiltering) {
            indexedRemotes.filterNot { (idx, _) -> activeEntries.any { it.first == idx } }
        } else {
            emptyList()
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
                            val subtitle = if (matchCount > 0) {
                                pluralStringResource(R.plurals.pairing_scheme_status_matched, matchCount, matchCount)
                            } else {
                                stringResource(R.string.pairing_scheme_status_candidate)
                            }
                            ExpressiveSingleChoiceRow(
                                title = stringResource(R.string.screen_code_position, originalIndex + 1, state.remotes.size),
                                selected = originalIndex == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(originalIndex)
                                },
                                index = rowIndex,
                                count = activeEntries.size,
                                description = subtitle,
                                icon = if (matchCount > 0) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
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
                        ) { rowIndex, (originalIndex, _) ->
                            ExpressiveSingleChoiceRow(
                                title = stringResource(R.string.screen_code_position, originalIndex + 1, state.remotes.size),
                                selected = originalIndex == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(originalIndex)
                                },
                                index = rowIndex,
                                count = excludedEntries.size,
                                description = stringResource(R.string.pairing_scheme_status_filtered),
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
                            val isCompatible = state.activeCandidateIds.isEmpty() || model.remoteId in state.activeCandidateIds
                            val isExcluded = hasFiltering && (mismatchCount > 0 || !isCompatible)
                            val subtitle = when {
                                matchCount > 0 && mismatchCount == 0 ->
                                    pluralStringResource(R.plurals.pairing_scheme_status_matched, matchCount, matchCount)
                                isExcluded ->
                                    stringResource(R.string.pairing_scheme_status_filtered)
                                hasFiltering && isCompatible ->
                                    stringResource(R.string.pairing_scheme_status_candidate)
                                else -> null
                            }
                            val rowIcon = when {
                                !hasFiltering -> null
                                isExcluded -> Icons.Rounded.Cancel
                                matchCount > 0 -> Icons.Rounded.CheckCircle
                                else -> Icons.Rounded.RadioButtonUnchecked
                            }
                            ExpressiveSingleChoiceRow(
                                title = stringResource(R.string.screen_code_position, index + 1, state.remotes.size),
                                selected = index == state.currentRemoteIndex,
                                onClick = {
                                    showSchemeDialog = false
                                    onSelectModel(index)
                                },
                                index = index,
                                count = state.remotes.size,
                                description = subtitle,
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
}

@Composable
fun CodeMatchingActions(state: AddRemoteUiState, onMatched: () -> Unit, onConfirmTest: (Boolean) -> Unit) {
    val wide = rememberWideLayout()
    val motion = AppMotion.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val noResponse = stringResource(R.string.screen_no_response)
    val responded = stringResource(R.string.screen_responded)
    val busy = state.isSendingTest || state.isLoading
    val currentQuestion = if (state.canConfirmTest) {
        state.testedButton?.let { localizedButtonLabel(it, context) }
    } else null
    var lastQuestion by remember { mutableStateOf<String?>(null) }
    if (currentQuestion != null) lastQuestion = currentQuestion
    val visible = currentQuestion != null
    val actionContent: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            AnimatedVisibility(
                visible = visible,
                modifier = Modifier.fillMaxWidth(),
                enter = expandVertically(AppMotion.layoutSpatialSpec(), expandFrom = Alignment.Bottom) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(AppMotion.layoutSpatialSpec(), shrinkTowards = Alignment.Bottom) + fadeOut(motion.fastEffectsSpec())
            ) {
                lastQuestion?.let { question ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                        Text(
                            stringResource(R.string.screen_response_question, question),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        val canAnswer = state.canConfirmTest && !busy && state.testedButton != null
                        val measurer = rememberTextMeasurer()
                        val labelStyle = MaterialTheme.typography.labelLarge
                        val density = LocalDensity.current
                        val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
                        val contentPadding = ButtonDefaults.ContentPadding
                        val sideBySideWidth = remember(noResponse, responded, labelStyle, density, layoutDirection, measurer, contentPadding) {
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
                            Modifier.fillMaxWidth().testTag("pairing_answers_group")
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
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                                ) {
                                    TextButton(
                                        onClick = answerNo,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(noResponse, textAlign = TextAlign.Center) }
                                    FilledTonalButton(
                                        onClick = answerYes,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                    ) { Text(responded, textAlign = TextAlign.Center) }
                                }
                            } else {
                                Column(
                                    Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    TextButton(
                                        onClick = answerNo,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                        ),
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(noResponse, textAlign = TextAlign.Center) }
                                    FilledTonalButton(
                                        onClick = answerYes,
                                        shapes = ButtonDefaults.shapes(),
                                        enabled = canAnswer,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(responded, textAlign = TextAlign.Center) }
                                }
                            }
                        }
                    }
                }
            }
            ExpandSection(
                visible = state.isConvergedReadyToSave && !visible,
                compact = true
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pairing_converged_save_banner")
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.medium, vertical = Spacing.small),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.pairing_converged_title),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = pluralStringResource(
                                    R.plurals.pairing_converged_subtitle,
                                    state.verifiedCount.coerceAtLeast(1),
                                    state.verifiedCount.coerceAtLeast(1)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().testTag("pairing_confirmation_toolbar")) {
                Button(
                    onClick = onMatched,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    enabled = state.currentRemote != null && !busy,
                    shapes = ButtonDefaults.shapes()
                ) {
                    if (state.isConvergedReadyToSave) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(Spacing.small))
                    }
                    Text(stringResource(R.string.screen_use_code))
                }
            }
        }
    }
    if (wide) {
        Surface(
            shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
            color = ExpressiveSurface.card
        ) {
            Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.page, vertical = Spacing.large)) {
                actionContent()
            }
        }
    } else {
        ExpressiveDockedActionBar {
            actionContent()
        }
    }
}

@Composable
private fun AcTrialStatusCard(
    trial: AcTrialDisplayState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val motion = AppMotion.current
    val settings = trial.settings
    val isTargetSetting = trial.status == AcTrialStatus.SENT_UNCONFIRMED ||
        trial.status == AcTrialStatus.CONFIRMED_EFFECTIVE ||
        trial.status == AcTrialStatus.SIMULATED
    val statusText = stringResource(
        when (trial.status) {
            AcTrialStatus.INITIAL -> if (trial.simulated) {
                R.string.pairing_ac_trial_status_initial_demo
            } else {
                R.string.pairing_ac_trial_status_initial
            }
            AcTrialStatus.SENT_UNCONFIRMED -> R.string.pairing_ac_trial_status_sent
            AcTrialStatus.CONFIRMED_EFFECTIVE -> R.string.pairing_ac_trial_status_confirmed
            AcTrialStatus.NO_RESPONSE -> R.string.pairing_ac_trial_status_no_response
            AcTrialStatus.SIMULATED -> R.string.pairing_ac_trial_status_simulated
        }
    )
    val fanLabel = stringResource(R.string.control_fan_label, stringResource(settings.fanSpeed.labelRes))
    val summaryText = if (settings.powerOn) {
        val modeLabel = stringResource(settings.mode.labelRes)
        if (settings.timerMinutes > 0) {
            stringResource(
                if (isTargetSetting) R.string.pairing_ac_trial_target_on_timer else R.string.pairing_ac_trial_current_on_timer,
                settings.temperature,
                modeLabel,
                fanLabel,
                localizedTimerDurationLabel(settings.timerMinutes, context)
            )
        } else {
            stringResource(
                if (isTargetSetting) R.string.pairing_ac_trial_target_on else R.string.pairing_ac_trial_current_on,
                settings.temperature,
                modeLabel,
                fanLabel
            )
        }
    } else {
        if (settings.timerMinutes > 0) {
            stringResource(
                if (isTargetSetting) R.string.pairing_ac_trial_target_off_timer else R.string.pairing_ac_trial_current_off_timer,
                localizedTimerDurationLabel(settings.timerMinutes, context)
            )
        } else {
            stringResource(
                if (isTargetSetting) R.string.pairing_ac_trial_target_off else R.string.pairing_ac_trial_current_off
            )
        }
    }
    val statusKey = trial.status to trial.simulated

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.testTag("pairing_ac_trial_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.medium, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.compact)
        ) {
            StateFade(
                target = statusKey to statusText,
                contentKey = { it.first },
                enterSpec = motion.fastEffectsSpec(),
                exitSpec = motion.fastEffectsSpec()
            ) { (key, label) ->
                val (status, simulated) = key
                val containerColor = when {
                    status == AcTrialStatus.CONFIRMED_EFFECTIVE -> MaterialTheme.colorScheme.primaryContainer
                    status == AcTrialStatus.NO_RESPONSE -> MaterialTheme.colorScheme.errorContainer
                    status == AcTrialStatus.SIMULATED || simulated -> MaterialTheme.colorScheme.tertiaryContainer
                    status == AcTrialStatus.SENT_UNCONFIRMED -> MaterialTheme.colorScheme.surfaceContainerHighest
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
                val contentColor = when {
                    status == AcTrialStatus.CONFIRMED_EFFECTIVE -> MaterialTheme.colorScheme.onPrimaryContainer
                    status == AcTrialStatus.NO_RESPONSE -> MaterialTheme.colorScheme.onErrorContainer
                    status == AcTrialStatus.SIMULATED || simulated -> MaterialTheme.colorScheme.onTertiaryContainer
                    status == AcTrialStatus.SENT_UNCONFIRMED -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = containerColor,
                    contentColor = contentColor
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag("pairing_ac_trial_status")
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
            StateSwap(
                target = summaryText,
                compact = true,
                enterSpec = motion.fastEffectsSpec(),
                exitSpec = motion.fastEffectsSpec(),
                modifier = Modifier.fillMaxWidth()
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pairing_ac_trial_summary")
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}
