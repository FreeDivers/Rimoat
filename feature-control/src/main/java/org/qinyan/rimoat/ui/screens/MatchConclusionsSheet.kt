@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedButtonConclusion
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.matchConclusionSummary
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSheetHeader
import org.qinyan.rimoat.ui.components.RemoteButtonVariant
import org.qinyan.rimoat.ui.components.RemoteButtonView
import org.qinyan.rimoat.ui.components.RemoteControlSizes
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.isPowerKey
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.MatchReverifyPhase
import org.qinyan.rimoat.ui.viewmodel.MatchReverifyUiState

@Composable
internal fun ControlPanelInvalidKeyBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(20.dp)
            .clearAndSetSemantics { }
            .background(ExpressiveSurface.card, CircleShape)
            .padding(2.dp)
            .background(MaterialTheme.colorScheme.error, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onError,
            modifier = Modifier.size(12.dp)
        )
    }
}

internal data class SemanticColorKeyVisual(
    val containerColor: Color,
    val contentColor: Color,
    val icon: ImageVector = Icons.Rounded.Circle
)

@Composable
internal fun semanticColorKeyVisual(key: ButtonKey?): SemanticColorKeyVisual? {
    val dark = ExpressiveSurface.isDark
    return when (key) {
        ButtonKey.RED -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF690005) else Color(0xFFFFDAD6),
            contentColor = if (dark) Color(0xFFFFB4AB) else Color(0xFFC62828)
        )
        ButtonKey.GREEN -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF1B4322) else Color(0xFFC8E6C9),
            contentColor = if (dark) Color(0xFFA5D6A7) else Color(0xFF2E7D32)
        )
        ButtonKey.YELLOW -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF4A3800) else Color(0xFFFFF0B3),
            contentColor = if (dark) Color(0xFFFFE082) else Color(0xFF9A6700)
        )
        ButtonKey.BLUE -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF0D3B7A) else Color(0xFFD3E3FD),
            contentColor = if (dark) Color(0xFF90CAF9) else Color(0xFF1565C0)
        )
        ButtonKey.ORANGE -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF562900) else Color(0xFFFFE0B2),
            contentColor = if (dark) Color(0xFFFFCC80) else Color(0xFFE65100)
        )
        ButtonKey.CYAN -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF004D56) else Color(0xFFB2EBF2),
            contentColor = if (dark) Color(0xFF80DEEA) else Color(0xFF006978)
        )
        ButtonKey.PURPLE -> SemanticColorKeyVisual(
            containerColor = if (dark) Color(0xFF4A148C) else Color(0xFFE1BEE7),
            contentColor = if (dark) Color(0xFFCE93D8) else Color(0xFF6A1B9A)
        )
        else -> null
    }
}

@Composable
internal fun RowScope.ControlPanelGridButton(
    profile: RemoteProfile,
    button: RemoteButton,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    onUnavailable: ((RemoteButton) -> Unit)? = null,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    label: String = localizedButtonLabel(button),
    diameter: Dp = if (button.isPowerKey()) RemoteControlSizes.PowerDiameter else RemoteControlSizes.RegularDiameter,
    variant: RemoteButtonVariant = if (button.isPowerKey()) RemoteButtonVariant.POWER else RemoteButtonVariant.STANDARD
) {
    val isInvalid = !isLearningMode && button.hasSignal && profile.resolveMatchConclusion(button).isInvalid
    val isUnlearnedCustom = !isLearningMode && !button.hasSignal && button.id.startsWith("custom_")
    val inspectActionLabel = if (isInvalid && onInspectInvalidButton != null) {
        stringResource(R.string.match_action_inspect_key)
    } else {
        null
    }
    val colorKeyVisual = if (!isLearningMode && variant == RemoteButtonVariant.STANDARD && button.hasSignal) {
        semanticColorKeyVisual(button.key)
    } else {
        null
    }
    val effectiveContainerColor = when {
        isUnlearnedCustom -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        colorKeyVisual != null -> colorKeyVisual.containerColor
        else -> null
    }
    val effectiveContentColor = when {
        isUnlearnedCustom -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        colorKeyVisual != null -> colorKeyVisual.contentColor
        else -> null
    }
    val extraActions = buildList {
        if (inspectActionLabel != null && onInspectInvalidButton != null) {
            add(CustomAccessibilityAction(inspectActionLabel) {
                onInspectInvalidButton(button)
                true
            })
        }
    }
    RemoteButtonView(
        label = label,
        iconName = button.iconName,
        icon = colorKeyVisual?.icon,
        onClick = { onSendButton(button) },
        modifier = Modifier.weight(1f),
        onRepeat = if (isUnlearnedCustom) null else onRepeatButton?.let { { it(button) } },
        onLongClick = onLearnButton?.let { { it(button) } },
        showSelectionEntry = false,
        isLearningMode = isLearningMode,
        enabled = isLearningMode || button.hasSignal || isUnlearnedCustom,
        currentState = when {
            isUnlearnedCustom -> stringResource(R.string.panel_editor_needs_signal)
            isInvalid -> stringResource(R.string.match_key_state_invalid)
            else -> null
        },
        onUnavailable = onUnavailable?.let { explain -> { explain(button) } },
        diameter = diameter,
        variant = if (isUnlearnedCustom) RemoteButtonVariant.STANDARD else variant,
        buttonId = button.id,
        builtinLabel = button.builtinLabel,
        buttonKey = button.key,
        containerColor = effectiveContainerColor,
        contentColor = effectiveContentColor,
        badge = if (isInvalid) ({ ControlPanelInvalidKeyBadge(Modifier.align(Alignment.TopEnd)) }) else null,
        extraAccessibilityActions = extraActions
    )
}

@Composable
internal fun ControlPanelStandaloneButton(
    profile: RemoteProfile,
    button: RemoteButton,
    onSendButton: (RemoteButton) -> Unit,
    onLearnButton: ((RemoteButton) -> Unit)?,
    isLearningMode: Boolean,
    onRepeatButton: ((RemoteButton) -> Unit)? = null,
    onUnavailable: ((RemoteButton) -> Unit)? = null,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    modifier: Modifier = Modifier,
    label: String = localizedButtonLabel(button),
    iconName: String? = button.iconName,
    diameter: Dp = RemoteControlSizes.RegularDiameter,
    variant: RemoteButtonVariant = RemoteButtonVariant.STANDARD
) {
    val isInvalid = !isLearningMode && button.hasSignal && profile.resolveMatchConclusion(button).isInvalid
    val isUnlearnedCustom = !isLearningMode && !button.hasSignal && button.id.startsWith("custom_")
    val inspectActionLabel = if (isInvalid && onInspectInvalidButton != null) {
        stringResource(R.string.match_action_inspect_key)
    } else {
        null
    }
    val colorKeyVisual = if (!isLearningMode && variant == RemoteButtonVariant.STANDARD && button.hasSignal) {
        semanticColorKeyVisual(button.key)
    } else {
        null
    }
    val effectiveContainerColor = when {
        isUnlearnedCustom -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        colorKeyVisual != null -> colorKeyVisual.containerColor
        else -> null
    }
    val effectiveContentColor = when {
        isUnlearnedCustom -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        colorKeyVisual != null -> colorKeyVisual.contentColor
        else -> null
    }
    val extraActions = buildList {
        if (inspectActionLabel != null && onInspectInvalidButton != null) {
            add(CustomAccessibilityAction(inspectActionLabel) {
                onInspectInvalidButton(button)
                true
            })
        }
    }
    RemoteButtonView(
        label = label,
        iconName = iconName,
        icon = colorKeyVisual?.icon,
        onClick = { onSendButton(button) },
        modifier = modifier,
        onRepeat = if (isUnlearnedCustom) null else onRepeatButton?.let { { it(button) } },
        onLongClick = onLearnButton?.let { { it(button) } },
        showSelectionEntry = false,
        isLearningMode = isLearningMode,
        enabled = isLearningMode || button.hasSignal || isUnlearnedCustom,
        currentState = when {
            isUnlearnedCustom -> stringResource(R.string.panel_editor_needs_signal)
            isInvalid -> stringResource(R.string.match_key_state_invalid)
            else -> null
        },
        onUnavailable = onUnavailable?.let { explain -> { explain(button) } },
        diameter = diameter,
        variant = if (isUnlearnedCustom) RemoteButtonVariant.STANDARD else variant,
        buttonId = button.id,
        builtinLabel = button.builtinLabel,
        buttonKey = button.key,
        containerColor = effectiveContainerColor,
        contentColor = effectiveContentColor,
        badge = if (isInvalid) ({ ControlPanelInvalidKeyBadge(Modifier.align(Alignment.TopEnd)) }) else null,
        extraAccessibilityActions = extraActions
    )
}

private enum class MatchSummaryFilter {
    ALL,
    INVALID,
    UNTESTED,
    VERIFIED,
    INFERRED
}

private data class MatchSectionData(
    val key: String,
    val titleRes: Int,
    val items: List<ResolvedButtonConclusion>
)

@Composable
internal fun MatchConclusionsBottomSheet(
    profile: RemoteProfile,
    sheetState: SheetState,
    onDismiss: () -> Unit,
    onSelectButton: (RemoteButton) -> Unit
) {
    val context = LocalContext.current
    LocalConfiguration.current
    val summary = remember(profile) { profile.matchConclusionSummary() }
    var selectedFilter by rememberSaveable(profile.id) { mutableStateOf(MatchSummaryFilter.ALL) }
    if (selectedFilter == MatchSummaryFilter.INFERRED && summary.inferredCount == 0) {
        selectedFilter = MatchSummaryFilter.ALL
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ExpressiveSurface.sheetContainer
    ) {
        ProvideExpressiveSheetSurface {
            SilenceWindowClickSounds()
            SoundEffectOnInteraction(enabled = false) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .animateLayoutChange()
                ) {
                    ExpressiveSheetHeader(
                        title = stringResource(R.string.match_sheet_title),
                        modifier = Modifier.padding(bottom = Spacing.small)
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.page, vertical = Spacing.compact),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        MatchFilterToggle(
                            label = stringResource(R.string.match_filter_all, summary.totalCount),
                            checked = selectedFilter == MatchSummaryFilter.ALL,
                            onCheckedChange = { selectedFilter = MatchSummaryFilter.ALL },
                            testTag = "match_filter_all"
                        )
                        MatchFilterToggle(
                            label = stringResource(R.string.match_filter_invalid, summary.invalidCount),
                            checked = selectedFilter == MatchSummaryFilter.INVALID,
                            onCheckedChange = { selectedFilter = MatchSummaryFilter.INVALID },
                            testTag = "match_filter_invalid"
                        )
                        MatchFilterToggle(
                            label = stringResource(R.string.match_filter_untested, summary.untestedCount),
                            checked = selectedFilter == MatchSummaryFilter.UNTESTED,
                            onCheckedChange = { selectedFilter = MatchSummaryFilter.UNTESTED },
                            testTag = "match_filter_untested"
                        )
                        MatchFilterToggle(
                            label = stringResource(R.string.match_filter_verified, summary.userVerified.size),
                            checked = selectedFilter == MatchSummaryFilter.VERIFIED,
                            onCheckedChange = { selectedFilter = MatchSummaryFilter.VERIFIED },
                            testTag = "match_filter_verified"
                        )
                        if (summary.inferredCount > 0) {
                            MatchFilterToggle(
                                label = stringResource(R.string.match_filter_inferred, summary.inferredCount),
                                checked = selectedFilter == MatchSummaryFilter.INFERRED,
                                onCheckedChange = { selectedFilter = MatchSummaryFilter.INFERRED },
                                testTag = "match_filter_inferred"
                            )
                        }
                    }

                    val sections = remember(summary, selectedFilter) {
                        when (selectedFilter) {
                            MatchSummaryFilter.ALL -> listOfNotNull(
                                summary.allInvalid.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("invalid", R.string.match_section_invalid, it)
                                },
                                summary.untested.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("untested", R.string.match_section_untested, it)
                                },
                                summary.inferredValid.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("inferred", R.string.match_section_inferred, it)
                                },
                                summary.userVerified.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("verified", R.string.match_section_verified, it)
                                }
                            )
                            MatchSummaryFilter.INVALID -> listOfNotNull(
                                summary.allInvalid.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("invalid", R.string.match_section_invalid, it)
                                }
                            )
                            MatchSummaryFilter.UNTESTED -> listOfNotNull(
                                summary.untested.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("untested", R.string.match_section_untested, it)
                                }
                            )
                            MatchSummaryFilter.VERIFIED -> listOfNotNull(
                                summary.userVerified.takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("verified", R.string.match_section_verified, it)
                                }
                            )
                            MatchSummaryFilter.INFERRED -> listOfNotNull(
                                (summary.inferredValid + summary.inferredInvalid).takeIf { it.isNotEmpty() }?.let {
                                    MatchSectionData("inferred", R.string.match_section_inferred, it)
                                }
                            )
                        }
                    }

                    StateSwap(
                        target = selectedFilter to sections,
                        contentKey = { it.first },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                    ) { (_, visibleSections) ->
                        if (visibleSections.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.page, vertical = Spacing.extraLarge),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = stringResource(R.string.match_sheet_empty_filter),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 420.dp)
                                    .testTag("match_conclusions_list"),
                                contentPadding = PaddingValues(
                                    start = Spacing.page,
                                    end = Spacing.page,
                                    top = Spacing.small,
                                    bottom = Spacing.large
                                ),
                                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                            ) {
                                visibleSections.forEachIndexed { sectionIndex, section ->
                                    item(key = "section_${section.key}") {
                                        SectionHeader(
                                            text = stringResource(section.titleRes),
                                            modifier = Modifier
                                                .animateItem()
                                                .padding(
                                                    top = if (sectionIndex == 0) Spacing.compact else Spacing.medium,
                                                    bottom = Spacing.compact
                                                )
                                        )
                                    }
                                    itemsIndexed(
                                        items = section.items,
                                        key = { _, item -> "${section.key}_${item.button.id}" }
                                    ) { index, item ->
                                        val visual = matchStateVisual(item.state)
                                        val showSupporting = section.key != "untested" && section.key != "verified"
                                        ExpressiveSegmentedListItem(
                                            index = index,
                                            count = section.items.size,
                                            minHeight = if (showSupporting) 64.dp else 56.dp,
                                            onClick = { onSelectButton(item.button) },
                                            containerColor = ExpressiveSurface.sheetCard,
                                            modifier = Modifier
                                                .animateItem()
                                                .testTag("match_row_${item.button.id}"),
                                            headlineContent = {
                                                Text(localizedButtonLabel(item.button, context))
                                            },
                                            supportingContent = if (showSupporting) {
                                                { Text(stringResource(visual.labelRes)) }
                                            } else null,
                                            leadingContent = {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = visual.containerColor,
                                                    contentColor = visual.contentColor,
                                                    modifier = Modifier.size(40.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = visual.icon,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(20.dp)
                                                        )
                                                    }
                                                }
                                            },
                                            trailingContent = {
                                                Icon(
                                                    imageVector = Icons.Rounded.ChevronRight,
                                                    contentDescription = null
                                                )
                                            }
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

@Composable
private fun MatchFilterToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    ToggleButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = expressiveToggleButtonColors(),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
@androidx.annotation.VisibleForTesting
fun MatchKeyActionDialog(
    profile: RemoteProfile,
    button: RemoteButton,
    reverifyState: MatchReverifyUiState,
    onTestSend: () -> Unit,
    onConfirm: (Boolean) -> Unit,
    onLearn: () -> Unit,
    onDismiss: () -> Unit,
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: ControlDisabledLearningFeedback? = null
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val stableWindowHeight = (configuration.screenHeightDp.dp * 0.9f).coerceAtMost(660.dp)
    val buttonLabel = localizedButtonLabel(button, context)
    val conclusion = remember(profile, button) { profile.resolveMatchConclusion(button) }
    val visual = matchStateVisual(conclusion.state)
    val activeState = reverifyState.takeIf { it.buttonId == button.id } ?: MatchReverifyUiState(buttonId = button.id)
    val isSending = activeState.phase == MatchReverifyPhase.SENDING
    val isSaving = activeState.phase == MatchReverifyPhase.SAVING
    val canConfirm = activeState.phase == MatchReverifyPhase.AWAITING_CONFIRMATION
    val showConfirmActions = canConfirm || isSaving
    val busy = isSending || isSaving
    val canSendSignal = button.hasSignal || profile.isDynamicAcButton(button)

    MotionAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        animateSize = false,
        stableWindowHeight = stableWindowHeight,
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy
        ),
        title = { Text(buttonLabel) },
        text = {
            SilenceWindowClickSounds()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ExpressiveSurface.dialogCard,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.medium),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = visual.containerColor,
                            contentColor = visual.contentColor,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = visual.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Text(
                            text = stringResource(visual.labelRes),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Button(
                    onClick = onTestSend,
                    enabled = canSendSignal && !busy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("match_key_reverify_send")
                ) {
                    val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                    StateFade(isSending, enterSpec = fadeSpec, exitSpec = fadeSpec) { sending ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (sending) {
                                ExpressiveButtonLoadingIndicator()
                                Spacer(Modifier.width(Spacing.small))
                                Text(stringResource(R.string.match_action_reverify_sending))
                            } else {
                                Icon(Icons.Rounded.Sensors, contentDescription = null)
                                Spacer(Modifier.width(Spacing.small))
                                Text(stringResource(R.string.match_action_reverify_send))
                            }
                        }
                    }
                }

                InlineNotice(activeState.notice) { notice ->
                    Text(
                        text = notice.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("match_key_reverify_notice")
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                ExpandSection(visible = showConfirmActions, compact = true) {
                    val noResponseLabel = stringResource(R.string.screen_no_response)
                    val respondedLabel = stringResource(R.string.screen_responded)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        Text(
                            text = stringResource(R.string.match_reverify_prompt, buttonLabel),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        AdaptiveActionPair(
                            spacing = Spacing.small,
                            modifier = Modifier.fillMaxWidth(),
                            first = {
                                TextButton(
                                    onClick = { onConfirm(false) },
                                    enabled = canConfirm && !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("match_key_confirm_invalid")
                                ) { Text(noResponseLabel, textAlign = TextAlign.Center) }
                            },
                            second = {
                                FilledTonalButton(
                                    onClick = { onConfirm(true) },
                                    enabled = canConfirm && !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("match_key_confirm_valid")
                                ) { Text(respondedLabel, textAlign = TextAlign.Center) }
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            val reasonActionLabel = stringResource(R.string.control_show_reason)
            val disabledByHardware = !learningHardwareReady
            val baseColors = ButtonDefaults.filledTonalButtonColors()
            val learnColors = if (disabledByHardware) {
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = baseColors.disabledContainerColor,
                    contentColor = baseColors.disabledContentColor,
                    disabledContainerColor = baseColors.disabledContainerColor,
                    disabledContentColor = baseColors.disabledContentColor
                )
            } else {
                baseColors
            }
            val restingShape = ButtonDefaults.filledTonalShape
            val learnShapes = if (disabledByHardware) {
                ButtonDefaults.shapes(shape = restingShape, pressedShape = restingShape)
            } else {
                ButtonDefaults.shapes()
            }
            val currentRipple = LocalRippleConfiguration.current
            CompositionLocalProvider(
                LocalRippleConfiguration provides if (disabledByHardware) null else currentRipple
            ) {
                FilledTonalButton(
                    onClick = {
                        if (learningHardwareReady) {
                            onLearn()
                        } else if (!busy && disabledLearningFeedback?.onDisabledTap() == true) {
                            onDismiss()
                        }
                    },
                    enabled = !busy && (learningHardwareReady || disabledLearningFeedback != null),
                    colors = learnColors,
                    elevation = if (disabledByHardware) null else ButtonDefaults.filledTonalButtonElevation(),
                    shapes = learnShapes,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("match_key_learn_button")
                        .then(
                            if (disabledByHardware) {
                                Modifier
                                    .focusProperties { canFocus = false }
                                    .semantics {
                                        disabled()
                                        if (!busy && disabledLearningFeedback != null) {
                                            customActions = listOf(
                                                CustomAccessibilityAction(reasonActionLabel) {
                                                    val shown = disabledLearningFeedback.onShowReasonNow()
                                                    if (shown) onDismiss()
                                                    shown
                                                }
                                            )
                                        }
                                    }
                            } else {
                                Modifier
                            }
                        )
                ) {
                    Icon(
                        imageVector = if (learningHardwareReady) Icons.Rounded.School else Icons.Rounded.SensorsOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(Spacing.compact))
                    Text(stringResource(R.string.match_action_learn_key), textAlign = TextAlign.Center)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.screen_close))
            }
        }
    )
}

internal data class MatchStateVisual(
    val icon: ImageVector,
    val labelRes: Int,
    val containerColor: Color,
    val contentColor: Color
)

@Composable
internal fun matchStateVisual(state: ResolvedMatchState): MatchStateVisual = when (state) {
    ResolvedMatchState.USER_VERIFIED -> MatchStateVisual(
        icon = Icons.Rounded.CheckCircle,
        labelRes = R.string.match_state_user_verified,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    )
    ResolvedMatchState.USER_INVALID -> MatchStateVisual(
        icon = Icons.Rounded.Cancel,
        labelRes = R.string.match_state_user_invalid,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer
    )
    ResolvedMatchState.INFERRED_VALID -> MatchStateVisual(
        icon = Icons.Rounded.AutoAwesome,
        labelRes = R.string.match_state_inferred_valid,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
    )
    ResolvedMatchState.INFERRED_INVALID -> MatchStateVisual(
        icon = Icons.Rounded.Cancel,
        labelRes = R.string.match_state_inferred_invalid,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer
    )
    ResolvedMatchState.UNTESTED -> MatchStateVisual(
        icon = Icons.Rounded.RadioButtonUnchecked,
        labelRes = R.string.match_state_untested,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun AdaptiveActionPair(
    spacing: Dp,
    modifier: Modifier = Modifier,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit
) {
    Layout(
        content = {
            first()
            second()
        },
        modifier = modifier
    ) { measurables, constraints ->
        val gap = spacing.roundToPx()
        val maxWidth = constraints.maxWidth
        val firstIntrinsic = measurables[0].maxIntrinsicWidth(Constraints.Infinity)
        val secondIntrinsic = measurables[1].maxIntrinsicWidth(Constraints.Infinity)
        val halfWidth = ((maxWidth - gap) / 2).coerceAtLeast(0)
        val sideBySide = constraints.hasBoundedWidth &&
            maxWidth >= gap &&
            firstIntrinsic <= halfWidth &&
            secondIntrinsic <= halfWidth
        if (sideBySide) {
            val childConstraints = Constraints(
                minWidth = halfWidth,
                maxWidth = halfWidth,
                minHeight = 0,
                maxHeight = constraints.maxHeight
            )
            val p1 = measurables[0].measure(childConstraints)
            val p2 = measurables[1].measure(childConstraints)
            val height = maxOf(p1.height, p2.height)
            layout(maxWidth, height) {
                p1.placeRelative(0, (height - p1.height) / 2)
                p2.placeRelative(halfWidth + gap, (height - p2.height) / 2)
            }
        } else {
            val childConstraints = Constraints(
                minWidth = if (constraints.hasBoundedWidth) maxWidth else 0,
                maxWidth = maxWidth,
                minHeight = 0,
                maxHeight = constraints.maxHeight
            )
            val p1 = measurables[0].measure(childConstraints)
            val p2 = measurables[1].measure(childConstraints)
            val width = if (constraints.hasBoundedWidth) maxWidth else maxOf(p1.width, p2.width)
            layout(width, p1.height + gap + p2.height) {
                p1.placeRelative(0, 0)
                p2.placeRelative(0, p1.height + gap)
            }
        }
    }
}
