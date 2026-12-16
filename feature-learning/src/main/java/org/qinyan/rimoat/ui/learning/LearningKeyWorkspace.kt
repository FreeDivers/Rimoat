package org.qinyan.rimoat.ui.learning

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing

/** One current key, one status region, and a separate fixed action dock. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun LearningKeyWorkspace(
    page: CustomRemoteWizardUiState,
    learner: () -> LearningState,
    learnerType: LearnerType,
    available: Boolean,
    receiveConfirmed: Boolean,
    mock: Boolean,
    onMock: (Boolean) -> Unit,
    onSelect: (Int) -> Unit,
    onAdd: () -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
    receiverNeedsPermission: Boolean = false,
    onSelectReceiver: (() -> Unit)? = null,
    onContinuousCaptureChange: ((Boolean) -> Unit)? = null,
    onFinishEarly: (() -> Unit)? = null,
    onSaveRealLearnedKeys: (() -> Unit)? = null,
    onSwitchToCatalogMatch: (() -> Unit)? = null,
    canOfferAcQuickMatch: Boolean = false,
    onOpenAcQuickMatch: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {}
) {
    val primaryScroll = rememberScrollState()
    val secondaryScroll = rememberScrollState()
    val key = page.currentKey ?: return
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val motion = AppMotion.current
    val isAc = page.selectedApplianceType == ApplianceType.AC
    val unavailable = !available || learnerType == LearnerType.NONE
    val showFinishEarlyShortcut = !unavailable && onFinishEarly != null && page.hasRealLearnedKeys
    val showAcQuickMatchShortcut = !unavailable && isAc && canOfferAcQuickMatch && onOpenAcQuickMatch != null
    val showWorkspaceQuickBar = !unavailable && (
        onContinuousCaptureChange != null || showFinishEarlyShortcut || showAcQuickMatchShortcut
        )
    val showDisconnectRecovery = unavailable && (
        onSwitchToCatalogMatch != null ||
            (page.saveableRealKeyCount > 0 && onSaveRealLearnedKeys != null)
        )
    val learnedProgress = animateFloatAsState(
        page.learnedCount.toFloat() / page.keyQueue.size.coerceAtLeast(1),
        motion.defaultEffectsSpec(),
        label = "LearnedProgress"
    )
    val status: @Composable ColumnScope.() -> Unit = {
        Surface(
            shape = ExpressiveShapeTokens.Card24,
            color = ExpressiveSurface.card,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth().padding(Spacing.large)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        page.remoteName.ifBlank { page.selectedApplianceType.label() },
                        Modifier.weight(1f).padding(end = Spacing.medium),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        stringResource(R.string.screen_learned_position, page.learnedCount, page.keyQueue.size),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Spacer(Modifier.height(Spacing.small))
                Box(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
                    LinearWavyProgressIndicator(
                        progress = { learnedProgress.value },
                        modifier = Modifier.fillMaxWidth(),
                        waveSpeed = 0.dp
                    )
                }
                ExpandSection(visible = showWorkspaceQuickBar, modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.medium),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        if (onContinuousCaptureChange != null) {
                            ToggleButton(
                                checked = page.continuousCapture,
                                onCheckedChange = { enabled ->
                                    HapticHelper.performSelection(haptic, context)
                                    onContinuousCaptureChange(enabled)
                                },
                                enabled = !page.isTestingTransmit,
                                colors = expressiveToggleButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("learning_continuous_toggle")
                            ) {
                                Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.compact))
                                Text(stringResource(R.string.learning_continuous_capture))
                            }
                        }
                        if (showAcQuickMatchShortcut) {
                            FilledTonalButton(
                                onClick = {
                                    HapticHelper.performSelection(haptic, context)
                                    onOpenAcQuickMatch?.invoke()
                                },
                                enabled = !page.isTestingTransmit && key.status != KeyLearnStatus.LEARNING,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("learning_ac_quick_match_entry")
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.compact))
                                Text(stringResource(R.string.learning_ac_match_quick_entry))
                            }
                        }
                        if (showFinishEarlyShortcut) {
                            FilledTonalButton(
                                onClick = {
                                    HapticHelper.performRemoteClick(haptic, context)
                                    onFinishEarly?.invoke()
                                },
                                enabled = !page.isTestingTransmit && key.status != KeyLearnStatus.LEARNING,
                                shapes = ButtonDefaults.shapes(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("learning_finish_early_button")
                            ) {
                                Icon(Icons.Rounded.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.compact))
                                Text(
                                    stringResource(
                                        if (page.hasUnlearnedKeys) R.string.learning_finish_early_preview
                                        else R.string.learning_save_learned_now,
                                        page.realLearnedCount
                                    )
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Spacing.medium))
                HardwareStatusBanner(
                    learnerType = learnerType,
                    isAvailable = available,
                    onEnableMockMode = { onMock(true) },
                    receiveConfirmed = receiveConfirmed,
                    onDisableMockMode = if (mock) ({ onMock(false) }) else null,
                    enabled = !page.isTestingTransmit,
                    receiverNeedsPermission = receiverNeedsPermission,
                    onSelectReceiver = onSelectReceiver,
                    allowDemoFallback = false
                )
                ExpandSection(visible = showDisconnectRecovery, modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.medium)
                            .testTag("learning_disconnect_recovery_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(Spacing.medium),
                            verticalArrangement = Arrangement.spacedBy(Spacing.small)
                        ) {
                            val hasSaveableRealKeys = page.saveableRealKeyCount > 0
                            Text(
                                text = if (hasSaveableRealKeys) {
                                    stringResource(R.string.learning_disconnect_with_learned, page.saveableRealKeyCount)
                                } else {
                                    stringResource(R.string.learning_no_receiver_guidance)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            if (hasSaveableRealKeys && onSaveRealLearnedKeys != null) {
                                Button(
                                    onClick = {
                                        HapticHelper.performRemoteClick(haptic, context)
                                        onSaveRealLearnedKeys()
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("learning_disconnect_save_button")
                                ) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(
                                        stringResource(R.string.learning_save_learned_now, page.saveableRealKeyCount),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                            if (onSwitchToCatalogMatch != null) {
                                val catalogClick: () -> Unit = {
                                    HapticHelper.performSelection(haptic, context)
                                    onSwitchToCatalogMatch()
                                }
                                if (hasSaveableRealKeys) {
                                    FilledTonalButton(
                                        onClick = catalogClick,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("learning_disconnect_catalog_button")
                                    ) {
                                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(Spacing.small))
                                        Text(
                                            stringResource(R.string.learning_switch_to_catalog),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else {
                                    Button(
                                        onClick = catalogClick,
                                        shapes = ButtonDefaults.shapes(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("learning_disconnect_catalog_button")
                                    ) {
                                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(Spacing.small))
                                        Text(
                                            stringResource(R.string.learning_switch_to_catalog),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(top = Spacing.large),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
                Column(Modifier.fillMaxWidth().padding(top = Spacing.medium)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        StateFade(key.displayLabel(), Modifier.weight(1f)) {
                            Text(it, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        }
                        if (key.status == KeyLearnStatus.CAPTURED || key.status == KeyLearnStatus.LEARNED) {
                            ActionIconButton(stringResource(R.string.screen_rerecord), onRecord, enabled = available && !page.isTestingTransmit) {
                                Icon(Icons.Rounded.Replay, contentDescription = null)
                            }
                        } else Spacer(Modifier.size(48.dp))
                    }
                    ExpandSection(visible = isAc, modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = Spacing.small)
                                .testTag("learning_ac_scene_hint")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.medium, vertical = Spacing.small),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(
                                    imageVector = if (key.acAction == AcAction.POWER_OFF) {
                                        Icons.Rounded.PowerSettingsNew
                                    } else {
                                        Icons.Rounded.AcUnit
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.padding(top = 2.dp).size(18.dp)
                                )
                                Text(
                                    text = stringResource(
                                        if (key.acAction == AcAction.POWER_OFF) R.string.learning_ac_power_off_hint
                                        else R.string.learning_ac_scene_record_hint
                                    ),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(Spacing.small))
                    StateSwap(key.status, crossfade = false, compact = true, enterSpec = motion.fastEffectsSpec()) { status ->
                        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.CenterStart) {
                            when (status) {
                                KeyLearnStatus.LEARNING -> Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.large)
                                ) {
                                    Text(
                                        if (learnerType == LearnerType.MOCK) stringResource(R.string.screen_simulated_receive)
                                        else stringResource(R.string.screen_press_original),
                                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    LearningReceiverCountdown(learner)
                                }
                                KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.medium)) {
                                    Text(
                                        stringResource(
                                            when {
                                                key.needsRerecord -> R.string.learning_demo_preview
                                                status == KeyLearnStatus.LEARNED -> R.string.screen_learned
                                                else -> R.string.screen_signal_received
                                            }
                                        ),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                    key.capturedSignal?.let { signal ->
                                        val toggleProtocol = remember(key.detectedToggleProtocol, key.alternateSignal, signal) {
                                            key.detectedToggleProtocol
                                                ?: if (key.alternateSignal != null) {
                                                    IrSignalSanitizer.detectToggleProtocol(signal.patternMicros)
                                                        ?.protocol?.let(::toggleProtocolShortName)
                                                } else {
                                                    IrSignalSanitizer.detectToggleProtocol(signal.patternMicros)
                                                        ?.protocol?.let(::toggleProtocolShortName)
                                                }
                                        }
                                        val toggleBadge = toggleProtocol?.let {
                                            stringResource(R.string.learning_toggle_pair_badge, it)
                                        }
                                        IrWaveformPreview(signal, toggleProtocolBadge = toggleBadge)
                                    }
                                }
                                else -> Text(
                                    if (status == KeyLearnStatus.SKIPPED) stringResource(R.string.screen_skipped)
                                    else stringResource(R.string.screen_awaiting_record),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                    InlineNotice(page.learningNotice) { notice ->
                        Text(
                            notice.asString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    InlineNotice(page.errorMessage) { error ->
                        Text(
                            error.asString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                }
            }
        }
    }
    val labels = page.keyQueue.map { it.displayLabel() }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val labelWidth = remember(labels, labelStyle, density, textMeasurer) {
        labels.maxOfOrNull { textMeasurer.measure(it, labelStyle, softWrap = false).size.width } ?: 0
    }
    val minimumKeyWidth = with(density) { labelWidth.toDp() } + 80.dp
    val gridHeader: @Composable (Boolean) -> Unit = { withBottomPadding ->
        if (isAc) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = if (withBottomPadding) Spacing.small else 0.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Spacing.small),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(
                    stringResource(R.string.learning_ac_scenes_section),
                    Modifier.padding(horizontal = 4.dp)
                )
                FilledTonalButton(
                    onClick = {
                        HapticHelper.performSelection(haptic, context)
                        onAdd()
                    },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("learning_ac_add_scene_button")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(Spacing.compact))
                    Text(stringResource(R.string.learning_ac_add_scene))
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(bottom = if (withBottomPadding) Spacing.small else 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionHeader(stringResource(R.string.screen_buttons), Modifier.weight(1f).padding(horizontal = 4.dp))
                ActionIconButton(stringResource(R.string.screen_add_button), onAdd) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                }
            }
        }
    }
    val keyGrid: @Composable ColumnScope.() -> Unit = {
        gridHeader(true)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = (3 downTo 1).first { maxWidth >= minimumKeyWidth * it + 8.dp * (it - 1) || it == 1 }
            Column(
                verticalArrangement = Arrangement.spacedBy(Spacing.small),
                modifier = Modifier.selectableGroup().padding(bottom = Spacing.medium)
            ) {
                page.keyQueue.chunked(columns).forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small), modifier = Modifier.fillMaxWidth()) {
                        row.forEachIndexed { columnIndex, item ->
                            val index = rowIndex * columns + columnIndex
                            LearningKeyTile(
                                item,
                                labels[index],
                                page.currentIndex == index,
                                onSelect = { onSelect(index) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    val wide = rememberWideLayout()
    BoxWithConstraints(modifier) {
        val lazyKeys = page.keyQueue.size > 32
        val lazyGrid: @Composable (Modifier, Boolean) -> Unit = { gridModifier, withStatus ->
            BoxWithConstraints(gridModifier) {
                val cellWidth = maxOf(minimumKeyWidth, (maxWidth - 16.dp) / 3).coerceAtMost(maxWidth)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(cellWidth),
                    modifier = Modifier.fillMaxSize().testTag("learning_key_grid").selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    contentPadding = PaddingValues(bottom = Spacing.medium)
                ) {
                    if (withStatus) item(span = { GridItemSpan(maxLineSpan) }) {
                        Column { status(); Spacer(Modifier.height(Spacing.small)) }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) { gridHeader(false) }
                    itemsIndexed(page.keyQueue, key = { _, item -> item.id }) { index, item ->
                        LearningKeyTile(item, labels[index], page.currentIndex == index, { onSelect(index) })
                    }
                }
            }
        }
        if (wide) {
            TwoPaneLayout(
                Modifier.fillMaxSize(),
                primary = {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(primaryScroll).padding(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                    ) {
                        status()
                        actions()
                    }
                },
                secondary = {
                    if (lazyKeys) lazyGrid(Modifier.fillMaxSize().padding(Spacing.small), false)
                    else Column(Modifier.fillMaxSize().verticalScroll(secondaryScroll).padding(Spacing.small)) { keyGrid() }
                }
            )
        } else if (lazyKeys) {
            lazyGrid(Modifier.fillMaxSize().padding(horizontal = Spacing.large, vertical = Spacing.small), true)
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(primaryScroll).padding(horizontal = Spacing.large, vertical = Spacing.small)) {
                status()
                Spacer(Modifier.height(Spacing.large))
                keyGrid()
            }
        }
    }
}

@Composable
private fun LearningKeyTile(
    item: WizardKeyItem,
    label: String,
    current: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val motion = AppMotion.current
    val learned = item.status == KeyLearnStatus.LEARNED && !item.needsRerecord
    val container by animateColorAsState(
        when {
            current -> MaterialTheme.colorScheme.primary
            learned -> MaterialTheme.colorScheme.primaryContainer
            else -> ExpressiveSurface.card
        },
        motion.fastEffectsSpec(),
        label = "LearnedKeyColor"
    )
    val content = when {
        current -> MaterialTheme.colorScheme.onPrimary
        learned -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val keyStateDescription = stringResource(
        if (item.needsRerecord) R.string.learning_demo_rerecord else when (item.status) {
            KeyLearnStatus.LEARNED -> R.string.screen_learned
            KeyLearnStatus.CAPTURED -> R.string.screen_awaiting_confirm
            KeyLearnStatus.LEARNING -> R.string.screen_receiving
            KeyLearnStatus.SKIPPED -> R.string.screen_skipped
            KeyLearnStatus.PENDING -> R.string.screen_unlearned
        }
    )
    val interactionSource = remember { MutableInteractionSource() }
    val keyShape = rememberExpressiveShape(interactionSource, MaterialTheme.shapes.large, ExpressiveShapeTokens.KeyPressed22)
    Surface(
        shape = keyShape,
        color = container,
        contentColor = content,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(keyShape)
            .selectable(
                selected = current,
                interactionSource = interactionSource,
                indication = ripple(),
                role = Role.RadioButton
            ) {
                HapticHelper.performSelection(haptic, context)
                onSelect()
            }
            .semantics {
                stateDescription = keyStateDescription
            }
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.medium, vertical = Spacing.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (learned || item.needsRerecord) {
                Icon(if (item.needsRerecord) Icons.Rounded.Replay else Icons.Rounded.Check, null, Modifier.size(16.dp))
                Spacer(Modifier.width(Spacing.compact))
            }
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LearningReceiverCountdown(learner: () -> LearningState) {
    val listening = learner() as? LearningState.Listening
    // Keep the last countdown during the handoff from listening to a received signal.
    var lastListening by remember { mutableStateOf<LearningState.Listening?>(null) }
    if (listening != null) lastListening = listening
    val shown = lastListening
    StateSwap(shown, contentKey = { it != null }, crossfade = false, compact = true) { value ->
        if (value != null) {
            IrListeningRipple(remainingSeconds = value.remainingSeconds, totalSeconds = value.totalSeconds)
        } else {
            val preparing = stringResource(R.string.learning_receiver_preparing)
            Box(
                Modifier.widthIn(min = 96.dp).heightIn(min = 96.dp)
                    .semantics { contentDescription = preparing; liveRegion = LiveRegionMode.Polite },
                contentAlignment = Alignment.Center
            ) {
                ContainedLoadingIndicator(modifier = Modifier.size(56.dp).testTag("learning_receiver_preparing"))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LearningKeyActions(
    page: CustomRemoteWizardUiState,
    available: Boolean,
    onRecord: () -> Unit,
    onCancel: () -> Unit,
    onSkip: () -> Unit,
    onConfirm: () -> Unit,
    onTest: () -> Unit,
    inPane: Boolean = false
) {
    val key = page.currentKey ?: return
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val docked = !inPane
    val confirmLabel = if (page.continuousCapture && page.nextPendingIndex >= 0) {
        stringResource(R.string.learning_confirm_and_record_next)
    } else {
        stringResource(R.string.screen_confirm_continue)
    }
    ExpandSection(visible = available, modifier = Modifier.fillMaxWidth()) {
        StateSwap(
            key.status,
            crossfade = false,
            compact = true,
            contentAlignment = Alignment.BottomStart,
            enterSpec = AppMotion.current.fastEffectsSpec()
        ) { status ->
            when (status) {
                KeyLearnStatus.LEARNING -> LearningActionBar(
                    primaryLabel = stringResource(R.string.screen_cancel_receive),
                    docked = docked,
                    primary = { actionModifier ->
                        FilledTonalButton(
                            onClick = { HapticHelper.performSelection(haptic, context); onCancel() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp)
                        ) { Text(stringResource(R.string.screen_cancel_receive)) }
                    }
                )
                KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED -> LearningActionBar(
                    primaryLabel = confirmLabel,
                    secondaryLabel = stringResource(R.string.screen_test_transmit),
                    docked = docked,
                    secondary = { actionModifier ->
                        val testLabel = stringResource(R.string.screen_test_transmit)
                        val sendingLabel = stringResource(R.string.screen_sending)
                        FilledTonalButton(
                            onClick = onTest,
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp).testTag("learning_test_transmit_button"),
                            enabled = !page.isTestingTransmit
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.alpha(0f).clearAndSetSemantics {}
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(Spacing.small))
                                    Text(testLabel)
                                }
                                StateFade(page.isTestingTransmit) { testing ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (testing) ExpressiveButtonLoadingIndicator()
                                        else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(Spacing.small))
                                        Text(if (testing) sendingLabel else testLabel)
                                    }
                                }
                            }
                        }
                    },
                    primary = { actionModifier ->
                        Button(
                            onClick = { HapticHelper.performRemoteClick(haptic, context); onConfirm() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp),
                            enabled = !page.isTestingTransmit,
                            contentPadding = PaddingValues(horizontal = Spacing.medium, vertical = Spacing.medium)
                        ) { Text(confirmLabel, textAlign = TextAlign.Center) }
                    }
                )
                else -> LearningActionBar(
                    primaryLabel = stringResource(R.string.screen_record_signal),
                    secondaryLabel = stringResource(R.string.screen_skip),
                    docked = docked,
                    secondary = { actionModifier ->
                        TextButton(
                            onClick = { HapticHelper.performSelection(haptic, context); onSkip() },
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp)
                        ) { Text(stringResource(R.string.screen_skip)) }
                    },
                    primary = { actionModifier ->
                        Button(
                            onRecord,
                            shapes = ButtonDefaults.shapes(),
                            modifier = actionModifier.heightIn(min = 52.dp),
                            enabled = available
                        ) {
                            Text(stringResource(R.string.screen_record_signal), textAlign = TextAlign.Center)
                        }
                    }
                )
            }
        }
    }
}
