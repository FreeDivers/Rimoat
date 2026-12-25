@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.ui.components.ExpressiveCheckboxRow
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme

private data class ImportStatPill(
    val text: String,
    val containerColor: Color,
    val contentColor: Color,
    val icon: ImageVector? = null
)

private data class ImportPreferenceOption(
    val key: String,
    val label: String,
    val valueText: String,
    val checked: Boolean,
    val onChange: (Boolean) -> Unit
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MigrationImportDialog(document: ImportDocument, existingIds: Set<String>, busy: Boolean,
    onDismiss: () -> Unit, onImport: (Map<String, ConflictChoice>, PortablePreferences?, ApplianceType?) -> Unit,
    dynamicColorSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    errorMessage: String? = null) {
    val choicesSaver = mapSaver<Map<String, ConflictChoice>>(
        save = { values -> values.mapValues { it.value.name } },
        restore = { values -> values.mapValues { ConflictChoice.valueOf(it.value as String) } })
    val conflicts = document.backup.remotes.mapNotNull { it.id.takeIf(existingIds::contains) }.toSet()
    var choices by rememberSaveable(document, conflicts, stateSaver = choicesSaver) { mutableStateOf(emptyMap()) }
    val suggestedApplianceType = document.suggestedApplianceType
    val initialApplianceType = remember(document) {
        suggestedApplianceType?.let { suggested ->
            document.backup.remotes.firstOrNull()?.applianceType ?: suggested
        }
    }
    var selectedApplianceType by rememberSaveable(document) { mutableStateOf(initialApplianceType) }
    val displayedRemotes = remember(document, selectedApplianceType) {
        val chosen = selectedApplianceType
        if (chosen != null && suggestedApplianceType != null) {
            document.withApplianceType(chosen).backup.remotes
        } else {
            document.backup.remotes
        }
    }
    var dynamic by rememberSaveable(document) { mutableStateOf(false) }
    var black by rememberSaveable(document) { mutableStateOf(false) }
    var volumeKeyMapping by rememberSaveable(document) { mutableStateOf(false) }
    var homeCardSubtitle by rememberSaveable(document) { mutableStateOf(false) }
    var touchpadPreferences by rememberSaveable(document) { mutableStateOf(false) }
    val summary = importSummary(document.backup, existingIds, choices)
    val showDynamic = document.backup.preferences?.dynamicColors != null && dynamicColorSupported
    val showBlack = document.backup.preferences?.pureBlack != null
    val showVolumeKeyMapping = document.backup.preferences?.volumeKeyMapping != null
    val showHomeCardSubtitle = document.backup.preferences?.homeCardSubtitleMode != null
    val showTouchpadPreferences = document.backup.preferences?.touchpadEnabledRemoteIds?.isNotEmpty() == true

    val colors = MaterialTheme.colorScheme
    val mutedContainer = if (ExpressiveSurface.isDark) colors.surfaceContainer else colors.surfaceContainerLow
    val bodySmallLineHeight = MaterialTheme.typography.bodySmall.lineHeight
    val smallIconTopPadding = with(LocalDensity.current) {
        ((bodySmallLineHeight.toDp() - 16.dp) / 2f).coerceAtLeast(0.dp)
    }

    val statPills = buildList {
        if (summary.newRemotes > 0) {
            add(
                ImportStatPill(
                    text = pluralStringResource(R.plurals.migration_added_count, summary.newRemotes, summary.newRemotes),
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer
                )
            )
        }
        if (summary.copied > 0) {
            add(
                ImportStatPill(
                    text = stringResource(R.string.backup_import_copy_count, summary.copied),
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer
                )
            )
        }
        if (summary.conflicts > 0) {
            add(
                ImportStatPill(
                    text = pluralStringResource(R.plurals.migration_conflict_count, summary.conflicts, summary.conflicts),
                    containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer
                )
            )
        }
        if (summary.overwritten > 0) {
            add(
                ImportStatPill(
                    text = pluralStringResource(R.plurals.migration_overwritten_count, summary.overwritten, summary.overwritten),
                    containerColor = colors.tertiaryContainer,
                    contentColor = colors.onTertiaryContainer
                )
            )
        }
        if (summary.kept > 0) {
            add(
                ImportStatPill(
                    text = stringResource(R.string.backup_import_keep_count, summary.kept),
                    containerColor = mutedContainer,
                    contentColor = colors.onSurfaceVariant
                )
            )
        }
        val skippedSignals = document.skippedSignals.size
        if (skippedSignals > 0) {
            add(
                ImportStatPill(
                    text = pluralStringResource(R.plurals.migration_skipped_count, skippedSignals, skippedSignals),
                    containerColor = mutedContainer,
                    contentColor = colors.onSurfaceVariant
                )
            )
        }
        if (document.backup.rooms.isNotEmpty()) {
            add(
                ImportStatPill(
                    text = stringResource(R.string.migration_rooms, document.backup.rooms.size),
                    containerColor = mutedContainer,
                    contentColor = colors.onSurfaceVariant,
                    icon = Icons.Rounded.MeetingRoom
                )
            )
        }
    }

    val preferenceOptions = buildList {
        if (showDynamic) {
            val valueText = stringResource(
                if (document.backup.preferences?.dynamicColors == true) R.string.theme_dynamic else R.string.theme_default_green
            )
            add(
                ImportPreferenceOption(
                    key = "pref_dynamic",
                    label = stringResource(R.string.migration_dynamic_colors, valueText),
                    valueText = valueText,
                    checked = dynamic,
                    onChange = { dynamic = it }
                )
            )
        }
        if (showBlack) {
            val valueText = stringResource(
                if (document.backup.preferences?.pureBlack == true) R.string.control_on else R.string.control_off
            )
            add(
                ImportPreferenceOption(
                    key = "pref_black",
                    label = stringResource(R.string.migration_pure_black, valueText),
                    valueText = valueText,
                    checked = black,
                    onChange = { black = it }
                )
            )
        }
        if (showVolumeKeyMapping) {
            val valueText = stringResource(
                if (document.backup.preferences?.volumeKeyMapping == true) R.string.control_on else R.string.control_off
            )
            add(
                ImportPreferenceOption(
                    key = "pref_volume",
                    label = stringResource(R.string.migration_volume_key_mapping, valueText),
                    valueText = valueText,
                    checked = volumeKeyMapping,
                    onChange = { volumeKeyMapping = it }
                )
            )
        }
        if (showHomeCardSubtitle) {
            val mode = checkNotNull(document.backup.preferences?.homeCardSubtitleMode)
            val valueText = stringResource(mode.labelRes())
            add(
                ImportPreferenceOption(
                    key = "pref_home_card_subtitle",
                    label = stringResource(R.string.migration_home_card_subtitle, valueText),
                    valueText = valueText,
                    checked = homeCardSubtitle,
                    onChange = { homeCardSubtitle = it }
                )
            )
        }
        if (showTouchpadPreferences) {
            add(
                ImportPreferenceOption(
                    key = "pref_touchpad_preferences",
                    label = stringResource(R.string.migration_option_touchpad_preferences),
                    valueText = "",
                    checked = touchpadPreferences,
                    onChange = { touchpadPreferences = it }
                )
            )
        }
    }

    val listState = rememberLazyListState()

    MotionBasicAlertDialog(onDismissRequest = { if (!busy) onDismiss() }, animateSize = false) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp)
                ) {
                    Text(
                        stringResource(R.string.migration_import_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                ScrollBoundaryDivider(visible = { listState.canScrollBackward })
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    contentPadding = PaddingValues(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    var hasPreviousSection = false

                    if (statPills.isNotEmpty()) {
                        item(key = "import_summary") {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                statPills.forEach { pill ->
                                    ImportStatBadge(pill)
                                }
                            }
                        }
                        hasPreviousSection = true
                    }

                    if (suggestedApplianceType != null && selectedApplianceType != null && displayedRemotes.isNotEmpty()) {
                        val sectionTop = if (hasPreviousSection) 16.dp else 0.dp
                        item(key = "section_appliance_type") {
                            SectionHeader(
                                stringResource(R.string.home_import_appliance_type_header),
                                modifier = Modifier.padding(start = 4.dp, top = sectionTop, bottom = 8.dp)
                            )
                        }
                        item(key = "appliance_type_selector") {
                            ImportApplianceTypeCard(
                                selectedType = checkNotNull(selectedApplianceType),
                                enabled = !busy,
                                onSelect = { selectedApplianceType = it }
                            )
                        }
                        hasPreviousSection = true
                    }

                    if (displayedRemotes.isNotEmpty()) {
                        val sectionTop = if (hasPreviousSection) 16.dp else 0.dp
                        item(key = "section_remotes") {
                            SectionHeader(
                                stringResource(R.string.search_filter_remotes),
                                modifier = Modifier.padding(start = 4.dp, top = sectionTop, bottom = 8.dp)
                            )
                        }
                        itemsIndexed(displayedRemotes, key = { _, it -> it.id }) { index, profile ->
                            val itemTop = if (index == 0) 0.dp else ExpressiveShapeTokens.SegmentedGap
                            if (profile.id in existingIds) {
                                val current = choices[profile.id] ?: ConflictChoice.KEEP
                                ImportConflictRemoteCard(
                                    profile = profile,
                                    current = current,
                                    enabled = !busy,
                                    index = index,
                                    count = displayedRemotes.size,
                                    onSelect = { choice -> choices = choices + (profile.id to choice) },
                                    modifier = Modifier.padding(top = itemTop)
                                )
                            } else {
                                ImportRemoteCard(
                                    profile = profile,
                                    index = index,
                                    count = displayedRemotes.size,
                                    modifier = Modifier.padding(top = itemTop)
                                )
                            }
                        }
                        hasPreviousSection = true
                    }

                    if (document.skippedSignals.isNotEmpty()) {
                        val sectionTop = if (hasPreviousSection) 16.dp else 0.dp
                        item(key = "section_skipped_signals") {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = mutedContainer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = sectionTop)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    document.skippedSignals.forEach { signal ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.Top,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.WarningAmber,
                                                contentDescription = null,
                                                tint = colors.error,
                                                modifier = Modifier.padding(top = smallIconTopPadding).size(16.dp)
                                            )
                                            Text(
                                                stringResource(R.string.migration_skipped_signal, signal.name, signal.protocol),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        hasPreviousSection = true
                    }

                    if (preferenceOptions.isNotEmpty()) {
                        val sectionTop = if (hasPreviousSection) 16.dp else 0.dp
                        item(key = "section_preferences") {
                            SectionHeader(
                                stringResource(R.string.migration_preferences_title),
                                modifier = Modifier.padding(start = 4.dp, top = sectionTop, bottom = 8.dp)
                            )
                        }
                        preferenceOptions.forEachIndexed { index, option ->
                            val itemTop = if (index == 0) 0.dp else ExpressiveShapeTokens.SegmentedGap
                            item(key = option.key) {
                                MigrationToggle(
                                    label = option.label,
                                    valueText = option.valueText,
                                    checked = option.checked,
                                    enabled = !busy,
                                    index = index,
                                    count = preferenceOptions.size,
                                    modifier = Modifier.padding(top = itemTop),
                                    onChange = option.onChange
                                )
                            }
                        }
                        hasPreviousSection = true
                    }
                }
                ScrollBoundaryDivider(visible = { listState.canScrollForward })
                Column(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp)
                ) {
                    InlineNotice(errorMessage) { message ->
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.error,
                            modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    val importBusyLabel = stringResource(R.string.migration_import_busy)
                    ExpandSection(visible = busy) {
                        Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) {
                            LoadingIndicator(Modifier.semantics {
                                contentDescription = importBusyLabel
                                liveRegion = LiveRegionMode.Polite
                            })
                        }
                    }
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shapes = ButtonDefaults.shapes()
                        ) { Text(stringResource(R.string.cancel)) }
                        Button(
                            enabled = !busy && (
                                document.backup.remotes.isNotEmpty() ||
                                    document.backup.rooms.isNotEmpty() ||
                                    (showTouchpadPreferences && touchpadPreferences) ||
                                    (showDynamic && dynamic) ||
                                    (showBlack && black) ||
                                    (showVolumeKeyMapping && volumeKeyMapping) ||
                                    (showHomeCardSubtitle && homeCardSubtitle)
                                ),
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                val prefs = document.backup.preferences?.let {
                                    PortablePreferences(
                                        dynamicColors = it.dynamicColors.takeIf { showDynamic && dynamic },
                                        pureBlack = it.pureBlack.takeIf { showBlack && black },
                                        volumeKeyMapping = it.volumeKeyMapping.takeIf { showVolumeKeyMapping && volumeKeyMapping },
                                        homeCardSubtitleMode = it.homeCardSubtitleMode.takeIf { showHomeCardSubtitle && homeCardSubtitle },
                                        touchpadEnabledRemoteIds = if (showTouchpadPreferences && touchpadPreferences) {
                                            it.touchpadEnabledRemoteIds
                                        } else {
                                            emptySet()
                                        }
                                    )
                                }?.takeIf { it.hasAny() }
                                onImport(choices, prefs, selectedApplianceType)
                            },
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(if (busy) importBusyLabel else stringResource(R.string.migration_import_confirm))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScrollBoundaryDivider(visible: () -> Boolean) {
    val motion = AppMotion.current
    val shown by remember { derivedStateOf(visible) }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = motion.fastEffectsSpec(),
        label = "ImportDialogScrollDivider"
    )
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.graphicsLayer { this.alpha = alpha }
    )
}

@Composable
private fun ImportStatBadge(pill: ImportStatPill) {
    Surface(
        shape = CircleShape,
        color = pill.containerColor,
        contentColor = pill.contentColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            pill.icon?.let { icon ->
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            }
            Text(pill.text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ImportApplianceTypeCard(
    selectedType: ApplianceType,
    enabled: Boolean,
    onSelect: (ApplianceType) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = selectedType.label()
    val headerLabel = stringResource(R.string.home_import_appliance_type_header)
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "ImportApplianceTypeArrow"
    )

    ExpressiveSegmentedSurface(
        index = 0,
        count = 1,
        containerColor = ExpressiveSurface.dialogCard,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                FilledTonalButton(
                    onClick = { expanded = true },
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("import_appliance_type_selector")
                        .semantics { stateDescription = headerLabel },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.surfaceContainer,
                        contentColor = colors.onSurface
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Icon(
                        imageVector = getCategoryIcon(selectedType),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = selectedLabel,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.graphicsLayer { rotationZ = arrowRotation }
                    )
                }
                val allTypes = ApplianceType.entries
                ExpressiveDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    selectable = true,
                    modifier = Modifier.heightIn(max = 320.dp)
                ) {
                    allTypes.forEachIndexed { index, type ->
                        ExpressiveSelectableMenuItem(
                            selected = type == selectedType,
                            onClick = {
                                onSelect(type)
                                expanded = false
                            },
                            text = { Text(type.label()) },
                            leadingIcon = {
                                Icon(
                                    imageVector = getCategoryIcon(type),
                                    contentDescription = null,
                                    modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                                )
                            },
                            index = index,
                            count = allTypes.size,
                            modifier = Modifier.testTag("import_appliance_type_option_${type.catalogCode}")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportRemoteCard(
    profile: RemoteProfile,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        containerColor = ExpressiveSurface.dialogCard,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceContainer,
                contentColor = colors.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = getCategoryIcon(profile),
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
                    profile.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (profile.room.isNotBlank()) {
                    Text(
                        profile.room,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun ImportConflictRemoteCard(
    profile: RemoteProfile,
    current: ConflictChoice,
    enabled: Boolean,
    index: Int,
    count: Int,
    onSelect: (ConflictChoice) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val motion = AppMotion.current
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = stringResource(conflictLabel(current))
    val description = stringResource(R.string.migration_conflict_action, profile.name, currentLabel)
    val badgeContainer by animateColorAsState(
        targetValue = when (current) {
            ConflictChoice.KEEP -> colors.errorContainer
            ConflictChoice.OVERWRITE -> colors.tertiaryContainer
            ConflictChoice.COPY -> colors.primaryContainer
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "ConflictBadgeContainer"
    )
    val badgeContent by animateColorAsState(
        targetValue = when (current) {
            ConflictChoice.KEEP -> colors.onErrorContainer
            ConflictChoice.OVERWRITE -> colors.onTertiaryContainer
            ConflictChoice.COPY -> colors.onPrimaryContainer
        },
        animationSpec = motion.fastEffectsSpec(),
        label = "ConflictBadgeContent"
    )
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "ConflictDropdownArrow"
    )

    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        containerColor = ExpressiveSurface.dialogCard,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = badgeContainer,
                    contentColor = badgeContent,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = getCategoryIcon(profile),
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
                        profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (profile.room.isNotBlank()) {
                        Text(
                            profile.room,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Box {
                FilledTonalButton(
                    onClick = { expanded = true },
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = description
                            if (!enabled) {
                                disabled()
                            } else {
                                onClick {
                                    expanded = true
                                    true
                                }
                            }
                        },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.surfaceContainer,
                        contentColor = colors.onSurface
                    ),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(currentLabel, Modifier.weight(1f))
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.graphicsLayer { rotationZ = arrowRotation }
                    )
                }
                val conflictEntries = ConflictChoice.entries
                ExpressiveDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    selectable = true
                ) {
                    conflictEntries.forEachIndexed { choiceIndex, choice ->
                        ExpressiveSelectableMenuItem(
                            selected = choice == current,
                            onClick = { onSelect(choice); expanded = false },
                            text = { Text(stringResource(conflictLabel(choice))) },
                            index = choiceIndex,
                            count = conflictEntries.size
                        )
                    }
                }
            }
        }
    }
}

private fun conflictLabel(choice: ConflictChoice): Int = when (choice) {
    ConflictChoice.KEEP -> R.string.migration_keep
    ConflictChoice.OVERWRITE -> R.string.migration_overwrite
    ConflictChoice.COPY -> R.string.migration_copy
}

@Composable
internal fun MigrationToggle(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    valueText: String? = null,
    index: Int = 0,
    count: Int = 1,
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit
) {
    ExpressiveCheckboxRow(
        styledTitle = { primaryTextColor, secondaryTextColor ->
            remember(label, valueText, primaryTextColor, secondaryTextColor) {
                val valueStart = valueText?.takeIf { it.isNotEmpty() }?.let { label.lastIndexOf(it) } ?: -1
                buildAnnotatedString {
                    append(label)
                    if (valueStart > 0) {
                        addStyle(
                            SpanStyle(fontWeight = FontWeight.Medium, color = primaryTextColor),
                            start = 0,
                            end = valueStart
                        )
                        addStyle(
                            SpanStyle(fontWeight = FontWeight.Normal, color = secondaryTextColor),
                            start = valueStart,
                            end = label.length
                        )
                    } else {
                        addStyle(
                            SpanStyle(fontWeight = FontWeight.Medium, color = primaryTextColor),
                            start = 0,
                            end = label.length
                        )
                    }
                }
            }
        },
        checked = checked,
        onCheckedChange = onChange,
        modifier = modifier,
        index = index,
        count = count,
        enabled = enabled,
        titleStyle = MaterialTheme.typography.bodyMedium
    )
}

@androidx.annotation.StringRes
fun HomeCardSubtitleMode.labelRes(): Int = when (this) {
    HomeCardSubtitleMode.ROOM_AND_BRAND -> R.string.home_card_subtitle_room_and_brand
    HomeCardSubtitleMode.ROOM_ONLY -> R.string.home_card_subtitle_room_only
    HomeCardSubtitleMode.BRAND_ONLY -> R.string.home_card_subtitle_brand_only
    HomeCardSubtitleMode.NONE -> R.string.home_card_subtitle_none
}

@Preview(showBackground = true)
@Preview(showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun MigrationImportDialogPreview() {
    IrRemoteTheme(dynamicColor = false) {
        MigrationImportDialog(
            document = ImportDocument(
                backup = RemoteBackup(
                    remotes = listOf(
                        RemoteProfile(id = "tv_1", name = "Living Room TV", category = DeviceCategory.TV, room = "Living Room"),
                        RemoteProfile(id = "ac_1", name = "Bedroom AC", category = DeviceCategory.AC)
                    ),
                    rooms = listOf("Living Room"),
                    preferences = PortablePreferences(
                        dynamicColors = true,
                        pureBlack = true,
                        volumeKeyMapping = true
                    )
                )
            ),
            existingIds = setOf("ac_1"),
            busy = false,
            onDismiss = {},
            onImport = { _, _, _ -> },
            dynamicColorSupported = true
        )
    }
}
