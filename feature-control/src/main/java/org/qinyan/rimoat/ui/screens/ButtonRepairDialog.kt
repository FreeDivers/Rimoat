@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialogDefaults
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.buttonKey
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.staticFunctionIdentity
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.isWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairOption
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairSourceKind
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairTrialPhase
import org.qinyan.rimoat.ui.viewmodel.ButtonRepairUiState
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

private enum class RepairCandidatePanelState {
    LOADING,
    HAS_CANDIDATES,
    EMPTY_OR_ERROR
}

@Composable
internal fun ButtonRepairDialog(
    profile: RemoteProfile?,
    state: ButtonRepairUiState,
    hasPhysicalReceiver: Boolean,
    isLearnerForceMock: Boolean,
    canRefreshReceiver: Boolean,
    isDemonstratingTransmitter: Boolean,
    onSelectOption: (String) -> Unit,
    onSendTrial: (String?) -> Unit,
    onTrialDidNotWork: () -> Unit,
    onConfirmSave: () -> Unit,
    onReloadCandidates: () -> Unit,
    onReloadConflict: () -> Unit,
    onStartPhysicalRelearn: () -> Unit,
    onRefreshReceiver: () -> Unit,
    onExitDemoReceiver: () -> Unit,
    onOpenTransmitterSheet: (() -> Unit)?,
    onReturnToLibrary: () -> Unit,
    onDismiss: () -> Unit,
    onOpenBrandPicker: () -> Unit = {},
    onCloseBrandPicker: () -> Unit = {},
    onSelectLookupCategory: (IrCategory) -> Unit = {},
    onUpdateBrandQuery: (String) -> Unit = {},
    onSelectTemporaryFunctionKey: (ButtonKey?) -> Unit = {},
    onApplyTemporaryBrand: (IrBrand) -> Unit = {},
    onClearTemporaryBrand: () -> Unit = {}
) {
    val button = state.originalButtonSnapshot ?: return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalWindowInfo.current.containerSize
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val availableWidth = with(density) {
        (window.width - safeInsets.getLeft(this, direction) - safeInsets.getRight(this, direction))
            .coerceAtLeast(0).toDp()
    }
    val availableHeight = with(density) {
        (window.height - safeInsets.getTop(this) - safeInsets.getBottom(this))
            .coerceAtLeast(0).toDp()
    }
    val splitDialog = isWideLayout(availableWidth, availableHeight)
    val buttonLabel = localizedButtonLabel(button, context)
    val matchState = remember(profile, button) {
        profile?.resolveMatchConclusion(button)?.state ?: ResolvedMatchState.UNTESTED
    }
    val statusVisual = matchStateVisual(matchState)
    val busy = state.isBusy
    val isSending = state.trialPhase == ButtonRepairTrialPhase.SENDING
    val isSaving = state.trialPhase == ButtonRepairTrialPhase.SAVING
    val isConflict = state.trialPhase == ButtonRepairTrialPhase.CONFLICT
    val selectedOption = state.selectedOption
    val showConfirmSection = selectedOption != null &&
        state.confirmedRealTrialOptionId == selectedOption.optionId &&
        (state.trialPhase == ButtonRepairTrialPhase.AWAITING_CONFIRMATION ||
            state.trialPhase == ButtonRepairTrialPhase.SAVING ||
            state.trialPhase == ButtonRepairTrialPhase.SAVE_FAILED)
    val noticeIsError = state.trialPhase in setOf(
        ButtonRepairTrialPhase.DEMO_BLOCKED,
        ButtonRepairTrialPhase.SEND_FAILED,
        ButtonRepairTrialPhase.CONFLICT,
        ButtonRepairTrialPhase.SAVE_FAILED
    )

    MotionBasicAlertDialog(
        onDismissRequest = {
            when {
                busy -> Unit
                state.isBrandPickerOpen -> onCloseBrandPicker()
                else -> onDismiss()
            }
        },
        modifier = (if (splitDialog && !state.isBrandPickerOpen) Modifier.widthIn(max = 960.dp).fillMaxWidth(0.96f) else Modifier)
            .heightIn(max = availableHeight),
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
            usePlatformDefaultWidth = !(splitDialog && !state.isBrandPickerOpen)
        ),
        animateSize = false
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(if (state.isBrandPickerOpen) "repair_brand_picker_dialog" else "button_repair_dialog")
        ) {
            SilenceWindowClickSounds()
            val dialogPadding = if (availableWidth < 360.dp) 16.dp else 24.dp
            StateSwap(
                target = state.isBrandPickerOpen,
                contentKey = { it },
                crossfade = false,
                modifier = Modifier.fillMaxWidth()
            ) { brandPickerOpen ->
                if (brandPickerOpen) {
                    RepairBrandPickerBody(
                        state = state,
                        needsFunctionKey = button.staticFunctionIdentity() == null && button.acAction?.buttonKey == null,
                        dialogPadding = dialogPadding,
                        onSelectCategory = onSelectLookupCategory,
                        onUpdateQuery = onUpdateBrandQuery,
                        onSelectFunctionKey = onSelectTemporaryFunctionKey,
                        onPickBrand = onApplyTemporaryBrand,
                        onDismiss = onCloseBrandPicker
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(dialogPadding),
                        verticalArrangement = Arrangement.spacedBy(if (availableWidth < 360.dp) 12.dp else 16.dp)
                    ) {
                Text(
                    text = stringResource(R.string.button_repair_dialog_title, buttonLabel),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() }
                )

                val signalSection: @Composable () -> Unit = {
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
                                color = statusVisual.containerColor,
                                contentColor = statusVisual.contentColor,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = statusVisual.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(statusVisual.labelRes),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    SectionHeader(text = stringResource(R.string.button_repair_section_signals))

                    state.temporaryBrand?.let { tempBrand ->
                        val brandDisplay = tempBrand.displayText.asString()
                        val selectedCategory = state.selectedLookupCategory
                        val showCategoryInBanner = selectedCategory != null &&
                            !selectedCategory.code.equals(profile?.effectiveApplianceType()?.catalogCode, ignoreCase = true)
                        val bannerText = if (showCategoryInBanner && selectedCategory != null) {
                            stringResource(
                                R.string.button_repair_temp_brand_with_category,
                                brandDisplay,
                                selectedCategory.displayText.asString()
                            )
                        } else {
                            stringResource(R.string.button_repair_temp_brand_banner, brandDisplay)
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = ExpressiveSurface.dialogCard,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("button_repair_temp_brand_banner")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(Spacing.medium),
                                verticalArrangement = Arrangement.spacedBy(Spacing.small)
                            ) {
                                Text(
                                    text = bannerText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    FilledTonalButton(
                                        onClick = onOpenBrandPicker,
                                        enabled = !busy,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("button_repair_change_brand")
                                    ) {
                                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(Spacing.compact))
                                        Text(stringResource(R.string.button_repair_change_brand))
                                    }
                                    TextButton(
                                        onClick = onClearTemporaryBrand,
                                        enabled = !busy,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("button_repair_clear_brand")
                                    ) {
                                        Text(stringResource(R.string.button_repair_clear_brand))
                                    }
                                }
                            }
                        }
                    }

                    val options = state.allOptions
                    if (options.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateLayoutChange(),
                            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                        ) {
                            options.forEachIndexed { index, option ->
                                RepairOptionRow(
                                    option = option,
                                    selected = option.optionId == state.selectedOptionId,
                                    enabled = !busy && !isConflict,
                                    index = index,
                                    count = options.size,
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onSelectOption(option.optionId)
                                    }
                                )
                            }
                        }
                    }

                    val candidateState = when {
                        state.isLoadingCandidates -> RepairCandidatePanelState.LOADING
                        state.catalogOptions.isNotEmpty() -> RepairCandidatePanelState.HAS_CANDIDATES
                        else -> RepairCandidatePanelState.EMPTY_OR_ERROR
                    }
                    StateSwap(
                        target = candidateState,
                        contentKey = { it },
                        crossfade = false,
                        compact = true,
                        modifier = Modifier.fillMaxWidth()
                    ) { panelState ->
                        when (panelState) {
                            RepairCandidatePanelState.LOADING -> {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = ExpressiveSurface.dialogCard,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(Spacing.medium)
                                            .semantics { liveRegion = LiveRegionMode.Polite },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                                    ) {
                                        ExpressiveButtonLoadingIndicator()
                                        Text(
                                            text = stringResource(R.string.button_repair_loading_candidates),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            RepairCandidatePanelState.HAS_CANDIDATES -> {
                                Spacer(modifier = Modifier.size(0.dp))
                            }
                            RepairCandidatePanelState.EMPTY_OR_ERROR -> {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = ExpressiveSurface.dialogCard,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("button_repair_candidates_empty")
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(Spacing.medium),
                                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                    ) {
                                        val message = when (state.catalogLookupStatus) {
                                            CatalogButtonRepairLookupStatus.LOAD_ERROR ->
                                                state.catalogLoadError?.asString()
                                                    ?: stringResource(R.string.button_repair_empty_no_candidates)
                                            CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION ->
                                                stringResource(R.string.button_repair_empty_ambiguous_function)
                                            CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY ->
                                                stringResource(R.string.button_repair_empty_no_brand)
                                            else ->
                                                stringResource(R.string.button_repair_empty_no_candidates)
                                        }
                                        Text(
                                            text = message,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (state.catalogLookupStatus == CatalogButtonRepairLookupStatus.LOAD_ERROR) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                        )
                                        if (state.catalogLookupStatus == CatalogButtonRepairLookupStatus.LOAD_ERROR) {
                                            FilledTonalButton(
                                                onClick = onReloadCandidates,
                                                enabled = !busy,
                                                shapes = ButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("button_repair_reload_candidates")
                                            ) {
                                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(Spacing.compact))
                                                Text(stringResource(R.string.button_repair_reload_candidates))
                                            }
                                        }
                                        if (state.canPickTemporaryBrand &&
                                            state.catalogLookupStatus in setOf(
                                                CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY,
                                                CatalogButtonRepairLookupStatus.NO_CATALOG_CANDIDATES,
                                                CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION
                                            )
                                        ) {
                                            FilledTonalButton(
                                                onClick = onOpenBrandPicker,
                                                enabled = !busy,
                                                shapes = ButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("button_repair_pick_brand")
                                            ) {
                                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                                Spacer(Modifier.width(Spacing.compact))
                                                Text(
                                                    stringResource(
                                                        if (state.temporaryBrand != null) R.string.button_repair_change_brand
                                                        else R.string.button_repair_pick_brand
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val trialAndRelearnSection: @Composable () -> Unit = {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = ExpressiveSurface.dialogCard,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.medium)
                                .animateLayoutChange(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                        ) {
                            val isOriginalSelected = selectedOption?.sourceKind == ButtonRepairSourceKind.ORIGINAL
                            Button(
                                onClick = {
                                    HapticHelper.performTestEmit(haptic, context)
                                    onSendTrial(selectedOption?.optionId)
                                },
                                enabled = selectedOption != null && !busy && !isConflict,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("button_repair_trial_send")
                            ) {
                                val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                                StateFade(isSending, enterSpec = fadeSpec, exitSpec = fadeSpec) { sending ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (sending) {
                                            ExpressiveButtonLoadingIndicator()
                                            Spacer(Modifier.width(Spacing.small))
                                            Text(stringResource(R.string.button_repair_action_trial_sending))
                                        } else {
                                            Icon(Icons.Rounded.Sensors, contentDescription = null)
                                            Spacer(Modifier.width(Spacing.small))
                                            Text(
                                                text = stringResource(
                                                    if (isOriginalSelected) R.string.button_repair_action_trial_original
                                                    else R.string.button_repair_action_trial_candidate
                                                ),
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }

                            InlineNotice(state.notice) { notice ->
                                Text(
                                    text = notice.asString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (noticeIsError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("button_repair_notice")
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }

                            ExpandSection(
                                visible = state.trialPhase == ButtonRepairTrialPhase.DEMO_BLOCKED &&
                                    onOpenTransmitterSheet != null,
                                compact = true
                            ) {
                                FilledTonalButton(
                                    onClick = { onOpenTransmitterSheet?.invoke() },
                                    enabled = !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("button_repair_switch_transmitter")
                                ) {
                                    Icon(Icons.Rounded.SettingsInputAntenna, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(Spacing.compact))
                                    Text(stringResource(R.string.button_repair_action_switch_transmitter), textAlign = TextAlign.Center)
                                }
                            }

                            ExpandSection(
                                visible = isConflict && state.conflictKind == ButtonRepairConflictKind.BUTTON_MODIFIED,
                                compact = true
                            ) {
                                FilledTonalButton(
                                    onClick = onReloadConflict,
                                    enabled = !busy,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("button_repair_reload_conflict")
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(Spacing.compact))
                                    Text(stringResource(R.string.button_repair_action_reload_button), textAlign = TextAlign.Center)
                                }
                            }

                            ExpandSection(visible = showConfirmSection, compact = true) {
                                val confirmPrompt = stringResource(
                                    if (isOriginalSelected) R.string.button_repair_confirm_original_prompt
                                    else R.string.button_repair_confirm_replace_prompt,
                                    buttonLabel
                                )
                                val saveLabel = when {
                                    isSaving -> stringResource(R.string.button_repair_action_saving)
                                    isOriginalSelected -> stringResource(R.string.button_repair_action_keep_verified)
                                    else -> stringResource(R.string.button_repair_action_save_replace)
                                }
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    Text(
                                        text = confirmPrompt,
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
                                                onClick = onTrialDidNotWork,
                                                enabled = !busy,
                                                shapes = ButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("button_repair_no_response")
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.button_repair_action_no_response),
                                                    textAlign = TextAlign.Center
                                                )
                                            }
                                        },
                                        second = {
                                            Button(
                                                onClick = onConfirmSave,
                                                enabled = state.canConfirmSave && !busy,
                                                shapes = ButtonDefaults.shapes(),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("button_repair_confirm_save")
                                            ) {
                                                if (isSaving) {
                                                    ExpressiveButtonLoadingIndicator()
                                                    Spacer(Modifier.width(Spacing.compact))
                                                }
                                                Text(saveLabel, textAlign = TextAlign.Center)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    SectionHeader(text = stringResource(R.string.button_repair_section_relearn))

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = ExpressiveSurface.dialogCard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("button_repair_receiver_section")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.medium),
                            verticalArrangement = Arrangement.spacedBy(Spacing.small)
                        ) {
                            if (hasPhysicalReceiver) {
                                Text(
                                    text = stringResource(R.string.button_repair_receiver_ready_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FilledTonalButton(
                                    onClick = onStartPhysicalRelearn,
                                    enabled = !busy && !isConflict,
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("button_repair_relearn_button")
                                ) {
                                    Icon(Icons.Rounded.School, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(stringResource(R.string.button_repair_action_relearn), textAlign = TextAlign.Center)
                                }
                            } else {
                                Text(
                                    text = stringResource(
                                        if (isLearnerForceMock) R.string.button_repair_receiver_demo_active
                                        else R.string.button_repair_no_receiver_title
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.button_repair_no_receiver_steps),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    if (isLearnerForceMock) {
                                        FilledTonalButton(
                                            onClick = onExitDemoReceiver,
                                            enabled = !busy,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("button_repair_exit_demo_receiver")
                                        ) {
                                            Text(stringResource(R.string.button_repair_action_exit_demo_receiver))
                                        }
                                    }
                                    if (canRefreshReceiver) {
                                        FilledTonalButton(
                                            onClick = onRefreshReceiver,
                                            enabled = !busy,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("button_repair_refresh_receiver")
                                        ) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(Spacing.compact))
                                            Text(stringResource(R.string.button_repair_action_refresh_receiver))
                                        }
                                    }
                                    if (state.originalOption != null &&
                                        state.selectedOptionId != RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID &&
                                        !isConflict
                                    ) {
                                        TextButton(
                                            onClick = { onSendTrial(RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID) },
                                            enabled = !busy,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("button_repair_fallback_retry_original")
                                        ) {
                                            Text(stringResource(R.string.button_repair_action_trial_original))
                                        }
                                    }
                                    if (onOpenTransmitterSheet != null &&
                                        isDemonstratingTransmitter &&
                                        state.trialPhase != ButtonRepairTrialPhase.DEMO_BLOCKED
                                    ) {
                                        TextButton(
                                            onClick = onOpenTransmitterSheet,
                                            enabled = !busy,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("button_repair_fallback_transmitter")
                                        ) {
                                            Text(stringResource(R.string.button_repair_action_switch_transmitter))
                                        }
                                    }
                                    TextButton(
                                        onClick = onReturnToLibrary,
                                        enabled = !busy,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("button_repair_return_library")
                                    ) {
                                        Text(stringResource(R.string.button_repair_action_return_library))
                                    }
                                }
                            }
                        }
                    }
                }

                if (splitDialog) {
                    TwoPaneLayout(
                        modifier = Modifier.weight(1f),
                        primaryFraction = 0.5f,
                        contentPadding = PaddingValues(0.dp),
                        primary = {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .testTag("button_repair_body"),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                signalSection()
                            }
                        },
                        secondary = {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                trialAndRelearnSection()
                            }
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .testTag("button_repair_body"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        signalSection()
                        trialAndRelearnSection()
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("button_repair_cancel")
                    ) {
                        Text(stringResource(if (isConflict) R.string.screen_close else R.string.screen_cancel))
                    }
                }
            }
                }
            }
        }
    }
}

@Composable
private fun RepairOptionRow(
    option: ButtonRepairOption,
    selected: Boolean,
    enabled: Boolean,
    index: Int,
    count: Int,
    onClick: () -> Unit
) {
    val title = when (option.sourceKind) {
        ButtonRepairSourceKind.ORIGINAL -> stringResource(R.string.button_repair_option_original)
        ButtonRepairSourceKind.CATALOG_CANDIDATE ->
            stringResource(R.string.button_repair_option_candidate, option.candidateIndex)
        ButtonRepairSourceKind.LEARNED_CAPTURE -> stringResource(R.string.button_repair_option_learned)
    }
    val description = when (option.sourceKind) {
        ButtonRepairSourceKind.ORIGINAL -> stringResource(R.string.button_repair_option_original_sub)
        ButtonRepairSourceKind.CATALOG_CANDIDATE -> pluralStringResource(
            R.plurals.button_repair_candidate_support_count,
            option.supportingRemoteCount,
            option.supportingRemoteCount
        )
        ButtonRepairSourceKind.LEARNED_CAPTURE -> stringResource(R.string.button_repair_option_learned_sub)
    }
    val icon = when (option.sourceKind) {
        ButtonRepairSourceKind.ORIGINAL -> Icons.Rounded.History
        ButtonRepairSourceKind.CATALOG_CANDIDATE -> Icons.Rounded.Tune
        ButtonRepairSourceKind.LEARNED_CAPTURE -> Icons.Rounded.AutoFixHigh
    }
    ExpressiveSingleChoiceRow(
        title = title,
        description = description,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        index = index,
        count = count,
        icon = icon,
        modifier = Modifier.testTag("repair_option_${option.optionId}")
    )
}

private enum class RepairBrandListState {
    LOADING,
    ERROR,
    EMPTY,
    READY
}

private val REPAIR_TEMPORARY_FUNCTION_KEYS: List<ButtonKey> = listOf(
    ButtonKey.POWER,
    ButtonKey.SOURCE,
    ButtonKey.MUTE,
    ButtonKey.VOLUME_UP,
    ButtonKey.VOLUME_DOWN,
    ButtonKey.CHANNEL_UP,
    ButtonKey.CHANNEL_DOWN,
    ButtonKey.MENU,
    ButtonKey.HOME,
    ButtonKey.BACK,
    ButtonKey.OK,
    ButtonKey.PLAY_PAUSE,
    ButtonKey.STOP,
    ButtonKey.LIGHT,
    ButtonKey.BRIGHTNESS,
    ButtonKey.MODE,
    ButtonKey.FAN_SPEED,
    ButtonKey.SWING,
    ButtonKey.TIMER,
    ButtonKey.FOCUS_PLUS,
    ButtonKey.FOCUS_MINUS,
    ButtonKey.ZOOM_IN,
    ButtonKey.ZOOM_OUT,
    ButtonKey.EJECT
)

@Composable
private fun RepairBrandPickerBody(
    state: ButtonRepairUiState,
    needsFunctionKey: Boolean,
    dialogPadding: androidx.compose.ui.unit.Dp,
    onSelectCategory: (IrCategory) -> Unit,
    onUpdateQuery: (String) -> Unit,
    onSelectFunctionKey: (ButtonKey?) -> Unit,
    onPickBrand: (IrBrand) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(dialogPadding),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        Text(
            text = stringResource(R.string.button_repair_brand_dialog_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() }
        )

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            if (state.availableCategories.size > 1) {
                SectionHeader(text = stringResource(R.string.button_repair_brand_category_section))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    state.availableCategories.forEach { category ->
                        ToggleButton(
                            checked = state.selectedLookupCategory?.id == category.id,
                            onCheckedChange = { onSelectCategory(category) },
                            colors = expressiveToggleButtonColors(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("repair_category_${category.code}")
                        ) {
                            Text(
                                text = category.displayText.asString(),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            if (needsFunctionKey) {
                SectionHeader(text = stringResource(R.string.button_repair_brand_function_section))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    REPAIR_TEMPORARY_FUNCTION_KEYS.forEach { key ->
                        ToggleButton(
                            checked = state.temporaryFunctionKey == key,
                            onCheckedChange = {
                                onSelectFunctionKey(if (state.temporaryFunctionKey == key) null else key)
                            },
                            colors = expressiveToggleButtonColors(),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("repair_function_${key.name}")
                        ) {
                            Text(
                                text = stringResource(key.labelRes),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            ExpressiveTextField(
                value = state.brandSearchQuery,
                onValueChange = onUpdateQuery,
                label = { Text(stringResource(R.string.button_repair_brand_search_label)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("repair_brand_search_input")
            )

            val listState = when {
                state.isLoadingBrands -> RepairBrandListState.LOADING
                state.brandPickerError != null -> RepairBrandListState.ERROR
                state.availableBrands.isEmpty() -> RepairBrandListState.EMPTY
                else -> RepairBrandListState.READY
            }
            StateSwap(
                target = listState,
                contentKey = { it },
                crossfade = false,
                compact = true,
                modifier = Modifier.fillMaxWidth()
            ) { targetState ->
                when (targetState) {
                    RepairBrandListState.LOADING -> {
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
                                ExpressiveButtonLoadingIndicator()
                                Text(
                                    text = stringResource(R.string.button_repair_brand_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    RepairBrandListState.ERROR -> {
                        Text(
                            text = state.brandPickerError?.asString().orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    RepairBrandListState.EMPTY -> {
                        Text(
                            text = stringResource(R.string.button_repair_brand_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    RepairBrandListState.READY -> {
                        val visibleBrands = remember(state.availableBrands) {
                            state.availableBrands.take(80)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("repair_brand_list"),
                            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                        ) {
                            visibleBrands.forEachIndexed { index, brand ->
                                ExpressiveSingleChoiceRow(
                                    title = brand.displayText.asString(),
                                    selected = state.temporaryBrand?.brandIdx == brand.brandIdx,
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onPickBrand(brand)
                                    },
                                    index = index,
                                    count = visibleBrands.size,
                                    modifier = Modifier.testTag("repair_brand_row_${brand.brandIdx}")
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = onDismiss,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("repair_brand_picker_cancel")
            ) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    }
}
