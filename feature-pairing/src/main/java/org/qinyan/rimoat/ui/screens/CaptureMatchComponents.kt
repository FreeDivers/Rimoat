@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.viewmodel.CaptureSession
import org.qinyan.rimoat.ui.viewmodel.captureFunctions
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import org.qinyan.rimoat.ui.learning.IrListeningRipple
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.BrandKindFilter
import org.qinyan.rimoat.ui.viewmodel.CaptureMatchState

@Composable
internal fun BrandKindFilterBar(
    selectedFilter: BrandKindFilter,
    onFilterSelected: (BrandKindFilter) -> Unit,
    enabled: Boolean,
    wide: Boolean,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val toggleColors = expressiveToggleButtonColors()
    val options = listOf(
        Triple(BrandKindFilter.ALL, R.string.pairing_brand_filter_all, "pairing_brand_filter_all"),
        Triple(BrandKindFilter.BROADCAST_OPERATOR, R.string.pairing_brand_filter_broadcast, "pairing_brand_filter_broadcast"),
        Triple(BrandKindFilter.HARDWARE_MANUFACTURER, R.string.pairing_brand_filter_hardware, "pairing_brand_filter_hardware")
    )
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (wide) Spacing.small else Spacing.large, vertical = Spacing.compact)
            .selectableGroup()
            .testTag("pairing_brand_kind_filter_bar"),
        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        options.forEach { (option, labelRes, tag) ->
            val isSelected = selectedFilter == option
            ToggleButton(
                checked = isSelected,
                onCheckedChange = {
                    if (selectedFilter != option) {
                        HapticHelper.performSelection(haptic, context)
                        onFilterSelected(option)
                    }
                },
                enabled = enabled,
                colors = toggleColors,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        selected = isSelected
                        role = Role.RadioButton
                    }
                    .testTag(tag)
            ) {
                Text(
                    text = stringResource(labelRes),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
internal fun CaptureMatchEntryCard(
    subtitle: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberExpressiveShape(
        interactionSource = interactionSource,
        restingShape = RoundedCornerShape(20.dp),
        pressedShape = RoundedCornerShape(28.dp)
    )
    Card(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        interactionSource = interactionSource,
        colors = CardDefaults.cardColors(
            containerColor = ExpressiveSurface.card,
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = ExpressiveSurface.card,
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        ),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { role = Role.Button }
            .testTag("pairing_capture_match_entry")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = Spacing.large, vertical = Spacing.medium),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Sensors,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(Spacing.medium))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.pairing_capture_match_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.width(Spacing.small))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

@Composable
internal fun CaptureFollowUp(
    session: CaptureSession,
    remoteId: String?,
    enabled: Boolean,
    receiverReady: Boolean,
    onCapture: (Int) -> Unit,
    onSkip: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val types = remember(session, remoteId) { session.suggestionsFor(remoteId) }
    val suggest = receiverReady && types.isNotEmpty() && !session.query.skipped
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var index by rememberSaveable(session.query.signal, session.query.additionalKeys.size, remoteId) { mutableIntStateOf(0) }
    ExpandSection(visible = suggest || session.previous != null, modifier = modifier) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.small),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            if (suggest) {
                val type = types.getOrElse(index) { types.first() }
                val label = stringResource(captureFunctions.getValue(type).labelRes)
                FilledTonalButton(
                    onClick = { HapticHelper.performSelection(haptic, context); onCapture(type) },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pairing_capture_add")
                ) {
                    Text(stringResource(R.string.pairing_capture_add, label), textAlign = TextAlign.Center)
                }
                if (types.size > 1) {
                    TextButton(
                        onClick = {
                            HapticHelper.performSelection(haptic, context)
                            index = (index + 1) % types.size
                        },
                        enabled = enabled,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("pairing_capture_change")
                    ) { Text(stringResource(R.string.pairing_capture_change)) }
                }
                TextButton(
                    onClick = { HapticHelper.performSelection(haptic, context); onSkip() },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pairing_capture_skip")
                ) { Text(stringResource(R.string.pairing_capture_skip)) }
            }
            if (session.previous != null) {
                TextButton(
                    onClick = { HapticHelper.performSelection(haptic, context); onUndo() },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pairing_capture_undo")
                ) { Text(stringResource(R.string.pairing_capture_undo)) }
            }
        }
    }
}

@Composable
@androidx.annotation.VisibleForTesting
fun CaptureMatchDialog(
    state: CaptureMatchState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    requestedKey: Int? = null
) {
    val keyLabel = requestedKey?.let { captureFunctions[it] }?.let { stringResource(it.labelRes) }
    val canRetry = state is CaptureMatchState.NoMatch ||
        state is CaptureMatchState.Timeout ||
        state is CaptureMatchState.Error
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .safeDrawingPadding()
            .testTag("pairing_capture_match_dialog"),
        animateSize = false,
        title = { Text(stringResource(R.string.pairing_capture_match_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                StateSwap(
                    target = state,
                    modifier = Modifier.fillMaxWidth(),
                    contentKey = { it::class },
                    enterSpec = AppMotion.current.fastEffectsSpec(),
                    crossfade = false,
                    compact = true
                ) { current ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.small),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        when (current) {
                            CaptureMatchState.Idle -> Unit
                            is CaptureMatchState.Listening -> {
                                IrListeningRipple(
                                    remainingSeconds = current.remainingSeconds,
                                    totalSeconds = current.totalSeconds
                                )
                                Text(
                                    text = if (keyLabel == null) stringResource(R.string.pairing_capture_match_listening_hint)
                                    else stringResource(R.string.pairing_capture_press, keyLabel),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            CaptureMatchState.Searching -> {
                                Spacer(Modifier.height(Spacing.compact))
                                ContainedLoadingIndicator()
                                Text(
                                    text = stringResource(R.string.pairing_capture_match_searching),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            CaptureMatchState.NoMatch -> {
                                Text(
                                    text = if (keyLabel == null) stringResource(R.string.pairing_capture_match_no_match)
                                    else stringResource(R.string.pairing_capture_mismatch, keyLabel),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .testTag("pairing_capture_match_no_match_text")
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            CaptureMatchState.Timeout -> {
                                Text(
                                    text = stringResource(R.string.pairing_capture_match_timeout),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            is CaptureMatchState.Error -> {
                                Text(
                                    text = current.message.asString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (canRetry) {
                Button(
                    onClick = onRetry,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pairing_capture_match_retry")
                ) {
                    Text(stringResource(R.string.pairing_action_retry))
                }
            } else {
                TextButton(
                    onClick = onDismiss,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pairing_capture_match_cancel")
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        },
        dismissButton = if (canRetry) {
            {
                TextButton(
                    onClick = onDismiss,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pairing_capture_match_cancel")
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        } else {
            null
        }
    )
}
