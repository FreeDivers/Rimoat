@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import org.qinyan.rimoat.data.AC_TEMP_RANGE
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcFanSpeed
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcRealSendRecord
import org.qinyan.rimoat.data.AcSettingProvenance
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedTimerEpochLabel
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.AcProvenanceTone
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveSheetHeader
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing

internal data class AcProvenancePresentation(
    val badgeLabel: String,
    val detailLine: String,
    val secondaryDetailLine: String?,
    val tone: AcProvenanceTone,
    val accessibleState: String
)

internal fun formatAcSettingsSummary(context: Context, settings: AcSettings): String =
    context.getString(
        R.string.ac_source_setting_summary,
        context.getString(if (settings.powerOn) R.string.control_enabled else R.string.control_disabled),
        context.getString(settings.mode.labelRes),
        settings.temperature,
        context.getString(settings.fanSpeed.labelRes)
    )

private fun formatProvenanceEpoch(
    context: Context,
    nowEpochMs: Long,
    epochMs: Long,
    timeFormatter: DateFormat,
    dateTimeFormatter: DateFormat
): String? {
    if (epochMs <= 0L) return null
    return localizedTimerEpochLabel(
        context = context,
        nowEpochMs = nowEpochMs,
        targetEpochMs = epochMs,
        timeFormatter = timeFormatter,
        dateTimeFormatter = dateTimeFormatter
    )
}

internal fun formatLastRealSendReference(
    context: Context,
    lastRealSend: AcRealSendRecord,
    nowEpochMs: Long,
    timeFormatter: DateFormat,
    dateTimeFormatter: DateFormat
): String {
    val summary = formatAcSettingsSummary(context, lastRealSend.settings)
    val timeLabel = formatProvenanceEpoch(
        context = context,
        nowEpochMs = nowEpochMs,
        epochMs = lastRealSend.sentAtEpochMs,
        timeFormatter = timeFormatter,
        dateTimeFormatter = dateTimeFormatter
    )
    return if (timeLabel != null) {
        context.getString(R.string.ac_source_last_real_summary, summary, timeLabel)
    } else {
        summary
    }
}

internal fun buildAcProvenancePresentation(
    context: Context,
    resolved: ResolvedAcControlState,
    nowEpochMs: Long,
    timeFormatter: DateFormat,
    dateTimeFormatter: DateFormat
): AcProvenancePresentation {
    fun epochText(epochMs: Long): String? =
        formatProvenanceEpoch(context, nowEpochMs, epochMs, timeFormatter, dateTimeFormatter)

    val lastRealDetailLine: String? = resolved.lastRealSend?.let { record ->
        context.getString(
            R.string.ac_source_detail_real_sent,
            formatLastRealSendReference(context, record, nowEpochMs, timeFormatter, dateTimeFormatter)
        )
    }

    val badgeLabel: String
    val detailLine: String
    val secondaryDetailLine: String?
    val tone: AcProvenanceTone

    when (resolved.provenance) {
        AcSettingProvenance.INITIAL_DEFAULT -> {
            badgeLabel = context.getString(R.string.ac_source_badge_default)
            detailLine = context.getString(R.string.ac_source_detail_default)
            secondaryDetailLine = null
            tone = AcProvenanceTone.NEUTRAL
        }
        AcSettingProvenance.REAL_SENT -> {
            badgeLabel = context.getString(R.string.ac_source_badge_real_sent)
            val sentTime = epochText(resolved.provenanceTimestampEpochMs)
            detailLine = if (sentTime != null) {
                context.getString(R.string.ac_source_detail_real_sent, sentTime)
            } else {
                context.getString(R.string.ac_source_detail_real_sent_no_time)
            }
            secondaryDetailLine = null
            tone = AcProvenanceTone.REAL_SENT
        }
        AcSettingProvenance.LOCALLY_CALIBRATED -> {
            badgeLabel = context.getString(R.string.ac_source_badge_calibrated)
            val calibratedTime = epochText(resolved.provenanceTimestampEpochMs)
            detailLine = if (calibratedTime != null) {
                context.getString(R.string.ac_source_detail_calibrated, calibratedTime)
            } else {
                context.getString(R.string.ac_source_detail_calibrated_no_time)
            }
            secondaryDetailLine = lastRealDetailLine
            tone = AcProvenanceTone.CALIBRATED
        }
        AcSettingProvenance.SENT_PENDING_SAVE -> {
            badgeLabel = context.getString(R.string.ac_source_badge_pending_save)
            val sentTime = epochText(resolved.provenanceTimestampEpochMs)
            detailLine = if (sentTime != null) {
                context.getString(R.string.ac_source_detail_pending_save, sentTime)
            } else {
                context.getString(R.string.ac_source_detail_pending_save_no_time)
            }
            secondaryDetailLine = null
            tone = AcProvenanceTone.WARNING
        }
        AcSettingProvenance.PENDING_CONFIRMATION -> {
            badgeLabel = context.getString(R.string.ac_source_badge_pending_confirmation)
            detailLine = context.getString(R.string.ac_source_detail_pending_confirmation)
            secondaryDetailLine = lastRealDetailLine
            tone = AcProvenanceTone.WARNING
        }
        AcSettingProvenance.SIMULATED -> {
            badgeLabel = context.getString(R.string.ac_source_badge_simulated)
            detailLine = context.getString(
                if (resolved.hasSimulatedChanges) R.string.ac_source_detail_simulated_preview
                else R.string.ac_source_detail_simulated_channel
            )
            secondaryDetailLine = lastRealDetailLine
            tone = AcProvenanceTone.SIMULATED
        }
    }

    val baseState = context.getString(R.string.ac_source_a11y_state_with_detail, badgeLabel, detailLine)
    val accessibleState = if (secondaryDetailLine != null) {
        context.getString(R.string.ac_source_a11y_state_with_detail, baseState, secondaryDetailLine)
    } else {
        baseState
    }

    return AcProvenancePresentation(
        badgeLabel = badgeLabel,
        detailLine = detailLine,
        secondaryDetailLine = secondaryDetailLine,
        tone = tone,
        accessibleState = accessibleState
    )
}

@Composable
internal fun AcStateSyncBottomSheet(
    resolvedState: ResolvedAcControlState,
    protocolDeclaredActions: Set<AcAction>,
    availableActions: Set<AcAction>,
    unavailableReasons: Map<AcAction, AcUnavailableReason>,
    supportedModes: List<AcMode>,
    isDemonstrating: Boolean,
    isTransmitting: Boolean,
    isCalibrating: Boolean,
    notice: UiText?,
    nowMillis: () -> Long,
    sheetState: SheetState,
    onCalibrateLocally: (AcSettings) -> Unit,
    onSendTarget: (AcSettings) -> Unit,
    onSendExplicitPower: (Boolean) -> Unit,
    onRetryPendingSave: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val timeFormatter = rememberLocalizedDateTimeFormatter(includeDate = false)
    val dateTimeFormatter = rememberLocalizedDateTimeFormatter(includeDate = true)
    val nowEpochMs = remember(resolvedState, nowMillis) { nowMillis() }
    val presentation = remember(resolvedState, nowEpochMs, context, timeFormatter, dateTimeFormatter) {
        buildAcProvenancePresentation(
            context = context,
            resolved = resolvedState,
            nowEpochMs = nowEpochMs,
            timeFormatter = timeFormatter,
            dateTimeFormatter = dateTimeFormatter
        )
    }
    val allowedModes = remember(supportedModes) {
        supportedModes.ifEmpty { AcMode.entries.toList() }
    }

    var draftPowerOn by rememberSaveable { mutableStateOf(resolvedState.settings.powerOn) }
    var draftTemperature by rememberSaveable {
        mutableIntStateOf(resolvedState.settings.temperature.coerceIn(AC_TEMP_RANGE))
    }
    var draftMode by rememberSaveable { mutableStateOf(resolvedState.settings.mode) }
    var draftFanSpeed by rememberSaveable { mutableStateOf(resolvedState.settings.fanSpeed) }

    val draftSettings = remember(resolvedState.settings, draftPowerOn, draftTemperature, draftMode, draftFanSpeed) {
        resolvedState.settings.copy(
            powerOn = draftPowerOn,
            temperature = draftTemperature,
            mode = draftMode,
            fanSpeed = draftFanSpeed
        )
    }
    val draftDiffersFromCurrent = remember(draftSettings, resolvedState.settings) {
        !draftSettings.hasSameControlValuesAs(resolvedState.settings)
    }
    val currentSummary = remember(context, resolvedState.settings) {
        formatAcSettingsSummary(context, resolvedState.settings)
    }
    val draftSummary = remember(context, draftSettings) {
        formatAcSettingsSummary(context, draftSettings)
    }
    val lastRealReference = remember(resolvedState.lastRealSend, nowEpochMs, context, timeFormatter, dateTimeFormatter) {
        resolvedState.lastRealSend?.let {
            formatLastRealSendReference(context, it, nowEpochMs, timeFormatter, dateTimeFormatter)
        }
    }
    val draftDiffersFromLastReal = remember(draftSettings, resolvedState.lastRealSend) {
        val last = resolvedState.lastRealSend ?: return@remember true
        !draftSettings.hasSameControlValuesAs(last.settings)
    }

    val isBusy = isTransmitting || isCalibrating
    val targetModeSupported = !draftPowerOn || draftMode in allowedModes
    val canTransmitTarget = if (draftPowerOn) {
        AcAction.POWER_ON in availableActions ||
            AcAction.MODE in availableActions ||
            AcAction.TEMP_UP in availableActions
    } else {
        AcAction.POWER_OFF in availableActions
    }
    val canSendTarget = !isBusy && targetModeSupported && canTransmitTarget
    val showExplicitPowerOn = AcAction.POWER_ON in protocolDeclaredActions
    val showExplicitPowerOff = AcAction.POWER_OFF in protocolDeclaredActions
    val canSendExplicitPowerOn = !isBusy && AcAction.POWER_ON in availableActions
    val canSendExplicitPowerOff = !isBusy && AcAction.POWER_OFF in availableActions

    ModalBottomSheet(
        onDismissRequest = { if (!isBusy) onDismiss() },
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
                ) {
                    ExpressiveSheetHeader(
                        title = stringResource(R.string.ac_source_sheet_title),
                        modifier = Modifier.padding(bottom = Spacing.small)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp)
                            .padding(bottom = 16.dp)
                            .animateLayoutChange()
                            .testTag("ac_sync_sheet_content"),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Section 1: Authoritative Provenance & Last Real Send Record
                        ProvenanceOverviewCard(
                            resolvedState = resolvedState,
                            presentation = presentation,
                            currentSummary = currentSummary,
                            lastRealReference = lastRealReference,
                            isBusy = isBusy,
                            onRetryPendingSave = onRetryPendingSave
                        )

                        // Section 2: Draft Editor + Local Calibration vs Active Target Send
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = ExpressiveSurface.sheetCard,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp)
                                    .animateLayoutChange(),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                SectionHeader(text = stringResource(R.string.ac_source_section_editor))

                                // Distinct editing draft diff callout
                                ExpandSection(visible = draftDiffersFromCurrent, compact = true) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("ac_sync_draft_diff")
                                            .semantics(mergeDescendants = true) {
                                                liveRegion = LiveRegionMode.Polite
                                            }
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.ac_source_draft_editing_title),
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Text(
                                                text = draftSummary,
                                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                                fontWeight = FontWeight.Medium
                                            )
                                            val diffHint = if (lastRealReference != null && draftDiffersFromLastReal) {
                                                stringResource(R.string.ac_source_draft_differs_from_last_real, lastRealReference)
                                            } else if (lastRealReference == null) {
                                                stringResource(R.string.ac_source_last_real_none)
                                            } else {
                                                null
                                            }
                                            diffHint?.let { hint ->
                                                Text(
                                                    text = hint,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                                                )
                                            }
                                        }
                                    }
                                }

                                // Power selection
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.ac_source_field_power),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectableGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val toggleColors = expressiveToggleButtonColors()
                                        SyncChoiceToggle(
                                            label = stringResource(R.string.control_enabled),
                                            selected = draftPowerOn,
                                            enabled = !isBusy,
                                            colors = toggleColors,
                                            testTag = "ac_sync_power_on_option",
                                            onClick = {
                                                draftPowerOn = true
                                                HapticHelper.performSelection(context = context)
                                            }
                                        )
                                        SyncChoiceToggle(
                                            label = stringResource(R.string.control_disabled),
                                            selected = !draftPowerOn,
                                            enabled = !isBusy,
                                            colors = toggleColors,
                                            testTag = "ac_sync_power_off_option",
                                            onClick = {
                                                draftPowerOn = false
                                                HapticHelper.performSelection(context = context)
                                            }
                                        )
                                    }
                                }

                                // Temperature stepper
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.ac_source_field_temperature),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    val tempText = stringResource(R.string.ac_source_temperature_value, draftTemperature)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        val downLabel = stringResource(R.string.control_temp_down)
                                        FilledTonalIconButton(
                                            onClick = {
                                                if (draftTemperature > AC_TEMP_RANGE.first) {
                                                    draftTemperature -= 1
                                                    HapticHelper.performSelection(context = context)
                                                }
                                            },
                                            enabled = !isBusy && draftTemperature > AC_TEMP_RANGE.first,
                                            shapes = IconButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("ac_sync_temp_down")
                                                .semantics { contentDescription = downLabel }
                                        ) {
                                            Icon(Icons.Rounded.Remove, contentDescription = null)
                                        }
                                        Text(
                                            text = tempText,
                                            style = MaterialTheme.typography.headlineMedium.copy(
                                                fontFeatureSettings = "tnum",
                                                fontWeight = FontWeight.Medium
                                            ),
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .testTag("ac_sync_temp_value")
                                                .semantics {
                                                    stateDescription = tempText
                                                    liveRegion = LiveRegionMode.Polite
                                                }
                                        )
                                        val upLabel = stringResource(R.string.control_temp_up)
                                        FilledTonalIconButton(
                                            onClick = {
                                                if (draftTemperature < AC_TEMP_RANGE.last) {
                                                    draftTemperature += 1
                                                    HapticHelper.performSelection(context = context)
                                                }
                                            },
                                            enabled = !isBusy && draftTemperature < AC_TEMP_RANGE.last,
                                            shapes = IconButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("ac_sync_temp_up")
                                                .semantics { contentDescription = upLabel }
                                        ) {
                                            Icon(Icons.Rounded.Add, contentDescription = null)
                                        }
                                    }
                                }

                                // Mode selection (protocol-supported modes)
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.ac_source_field_mode),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectableGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val toggleColors = expressiveToggleButtonColors()
                                        allowedModes.forEach { mode ->
                                            SyncChoiceToggle(
                                                label = stringResource(mode.labelRes),
                                                selected = draftMode == mode,
                                                enabled = !isBusy,
                                                colors = toggleColors,
                                                testTag = "ac_sync_mode_${mode.name}",
                                                onClick = {
                                                    draftMode = mode
                                                    HapticHelper.performSelection(context = context)
                                                }
                                            )
                                        }
                                    }
                                }

                                // Fan speed selection
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = stringResource(R.string.ac_source_field_fan),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectableGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val toggleColors = expressiveToggleButtonColors()
                                        AcFanSpeed.entries.forEach { fan ->
                                            SyncChoiceToggle(
                                                label = stringResource(fan.labelRes),
                                                selected = draftFanSpeed == fan,
                                                enabled = !isBusy,
                                                colors = toggleColors,
                                                testTag = "ac_sync_fan_${fan.name}",
                                                onClick = {
                                                    draftFanSpeed = fan
                                                    HapticHelper.performSelection(context = context)
                                                }
                                            )
                                        }
                                    }
                                }

                                val effectiveNotice = notice ?: if (!targetModeSupported) {
                                    UiText.Resource(R.string.ac_source_target_mode_unsupported)
                                } else {
                                    null
                                }
                                InlineNotice(effectiveNotice) { activeNotice ->
                                    Text(
                                        text = activeNotice.asString(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("ac_sync_notice")
                                            .semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }

                                // Primary two actions: Save locally only (0 IR) vs Send target setting (1 formal command)
                                val calibrateLabel = stringResource(R.string.ac_source_action_calibrate_local)
                                val calibrateState = stringResource(R.string.ac_source_action_calibrate_local_state)
                                val sendTargetLabel = stringResource(
                                    if (isDemonstrating) R.string.ac_source_action_send_target_demo
                                    else R.string.ac_source_action_send_target
                                )
                                val sendTargetState = stringResource(
                                    if (isDemonstrating) R.string.ac_source_action_send_target_demo_state
                                    else R.string.ac_source_action_send_target_state
                                )
                                val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()

                                AdaptiveActionPair(
                                    spacing = Spacing.small,
                                    modifier = Modifier.fillMaxWidth(),
                                    first = {
                                        FilledTonalButton(
                                            onClick = {
                                                HapticHelper.performSelection(context = context)
                                                onCalibrateLocally(draftSettings)
                                            },
                                            enabled = !isBusy && targetModeSupported,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 52.dp)
                                                .testTag("ac_sync_calibrate_local")
                                                .semantics { stateDescription = calibrateState }
                                        ) {
                                            StateFade(isCalibrating, enterSpec = fadeSpec, exitSpec = fadeSpec) { saving ->
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (saving) {
                                                        ExpressiveButtonLoadingIndicator()
                                                    } else {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Save,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(calibrateLabel, textAlign = TextAlign.Center)
                                                }
                                            }
                                        }
                                    },
                                    second = {
                                        Button(
                                            onClick = {
                                                HapticHelper.performRemoteClick(context = context)
                                                onSendTarget(draftSettings)
                                            },
                                            enabled = canSendTarget,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = Modifier
                                                .heightIn(min = 52.dp)
                                                .testTag("ac_sync_send_target")
                                                .semantics { stateDescription = sendTargetState }
                                        ) {
                                            StateFade(isTransmitting, enterSpec = fadeSpec, exitSpec = fadeSpec) { sending ->
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    if (sending) {
                                                        ExpressiveButtonLoadingIndicator()
                                                    } else {
                                                        Icon(
                                                            imageVector = Icons.Rounded.Sensors,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(sendTargetLabel, textAlign = TextAlign.Center)
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }

                        // Section 3: Explicit Power On / Power Off (gated by protocol availableActions)
                        ExpandSection(visible = showExplicitPowerOn || showExplicitPowerOff) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = ExpressiveSurface.sheetCard,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    SectionHeader(text = stringResource(R.string.ac_source_section_explicit_power))
                                    val powerOnLabel = stringResource(R.string.ac_source_action_explicit_power_on)
                                    val powerOffLabel = stringResource(R.string.ac_source_action_explicit_power_off)
                                    val powerOnState = if (canSendExplicitPowerOn) {
                                        stringResource(R.string.ac_source_action_explicit_power_on_state)
                                    } else {
                                        stringResource(
                                            (unavailableReasons[AcAction.POWER_ON]
                                                ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE).messageResource()
                                        )
                                    }
                                    val powerOffState = if (canSendExplicitPowerOff) {
                                        stringResource(R.string.ac_source_action_explicit_power_off_state)
                                    } else {
                                        stringResource(
                                            (unavailableReasons[AcAction.POWER_OFF]
                                                ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE).messageResource()
                                        )
                                    }

                                    val powerOnButton: @Composable (Modifier) -> Unit = { btnModifier ->
                                        FilledTonalButton(
                                            onClick = {
                                                HapticHelper.performRemoteClick(context = context)
                                                onSendExplicitPower(true)
                                            },
                                            enabled = canSendExplicitPowerOn,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = btnModifier
                                                .heightIn(min = 48.dp)
                                                .testTag("ac_sync_explicit_power_on")
                                                .semantics { stateDescription = powerOnState }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PowerSettingsNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(powerOnLabel, textAlign = TextAlign.Center)
                                        }
                                    }
                                    val powerOffButton: @Composable (Modifier) -> Unit = { btnModifier ->
                                        FilledTonalButton(
                                            onClick = {
                                                HapticHelper.performRemoteClick(context = context)
                                                onSendExplicitPower(false)
                                            },
                                            enabled = canSendExplicitPowerOff,
                                            shapes = ButtonDefaults.shapes(),
                                            modifier = btnModifier
                                                .heightIn(min = 48.dp)
                                                .testTag("ac_sync_explicit_power_off")
                                                .semantics { stateDescription = powerOffState }
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PowerSettingsNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(powerOffLabel, textAlign = TextAlign.Center)
                                        }
                                    }

                                    if (showExplicitPowerOn && showExplicitPowerOff) {
                                        AdaptiveActionPair(
                                            spacing = Spacing.small,
                                            modifier = Modifier.fillMaxWidth(),
                                            first = { powerOnButton(Modifier) },
                                            second = { powerOffButton(Modifier) }
                                        )
                                    } else if (showExplicitPowerOn) {
                                        powerOnButton(Modifier.fillMaxWidth())
                                    } else if (showExplicitPowerOff) {
                                        powerOffButton(Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }

                        Spacer(Modifier.height(Spacing.compact))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProvenanceOverviewCard(
    resolvedState: ResolvedAcControlState,
    presentation: AcProvenancePresentation,
    currentSummary: String,
    lastRealReference: String?,
    isBusy: Boolean,
    onRetryPendingSave: () -> Unit
) {
    val badgeContainerColor = when (presentation.tone) {
        AcProvenanceTone.SIMULATED -> MaterialTheme.colorScheme.tertiaryContainer
        AcProvenanceTone.WARNING -> MaterialTheme.colorScheme.errorContainer
        AcProvenanceTone.REAL_SENT -> MaterialTheme.colorScheme.primaryContainer
        AcProvenanceTone.CALIBRATED -> MaterialTheme.colorScheme.secondaryContainer
        AcProvenanceTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeContentColor = when (presentation.tone) {
        AcProvenanceTone.SIMULATED -> MaterialTheme.colorScheme.onTertiaryContainer
        AcProvenanceTone.WARNING -> MaterialTheme.colorScheme.onErrorContainer
        AcProvenanceTone.REAL_SENT -> MaterialTheme.colorScheme.onPrimaryContainer
        AcProvenanceTone.CALIBRATED -> MaterialTheme.colorScheme.onSecondaryContainer
        AcProvenanceTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeIcon = when (resolvedState.provenance) {
        AcSettingProvenance.SIMULATED -> Icons.Rounded.Science
        AcSettingProvenance.PENDING_CONFIRMATION -> Icons.AutoMirrored.Rounded.HelpOutline
        AcSettingProvenance.SENT_PENDING_SAVE -> Icons.Rounded.SyncProblem
        AcSettingProvenance.REAL_SENT -> Icons.Rounded.Sensors
        AcSettingProvenance.LOCALLY_CALIBRATED -> Icons.Rounded.Tune
        AcSettingProvenance.INITIAL_DEFAULT -> Icons.Rounded.Thermostat
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ExpressiveSurface.sheetCard,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ac_sync_provenance_card")
            .semantics {
                stateDescription = presentation.accessibleState
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionHeader(text = stringResource(R.string.ac_source_section_current))
            Surface(
                shape = CircleShape,
                color = badgeContainerColor,
                contentColor = badgeContentColor
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(badgeIcon, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text(
                        text = presentation.badgeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Text(
                text = currentSummary,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = presentation.detailLine,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = if (presentation.tone == AcProvenanceTone.WARNING) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )

            ExpandSection(visible = resolvedState.pendingSave && !resolvedState.hasSimulatedChanges, compact = true) {
                FilledTonalButton(
                    onClick = onRetryPendingSave,
                    enabled = !isBusy,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("ac_sync_retry_save")
                ) {
                    Text(stringResource(R.string.ac_source_action_retry_save))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ac_sync_last_real_send"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.ac_source_section_last_real),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = lastRealReference ?: stringResource(R.string.ac_source_last_real_none),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.ac_source_one_way_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SyncChoiceToggle(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    colors: androidx.compose.material3.ToggleButtonColors,
    testTag: String,
    onClick: () -> Unit
) {
    ToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        enabled = enabled,
        colors = colors,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            }
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}
