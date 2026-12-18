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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Input
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ComboRemoteBindings
import org.qinyan.rimoat.data.ComboRemoteRole
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedComboTargets
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSheetHeader
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveToggleButtonColors
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing

data class ComboPanelState(
    val targets: ResolvedComboTargets = ResolvedComboTargets(),
    val onSendAuxiliaryButton: (targetRemoteId: String, button: RemoteButton) -> Unit = { _, _ -> },
    val onOpenLinkingSheet: () -> Unit = {}
)

/**
 * Compact borderless combo indicator + auxiliary linked-display Power & Input Source quick bar
 * surfaced on AV panels when one or more combo bindings are active.
 */
@Composable
internal fun ComboActiveQuickBar(
    comboState: ComboPanelState,
    modifier: Modifier = Modifier
) {
    val targets = comboState.targets
    if (!targets.hasAnyActive) return
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val powerTarget = targets.powerAndSource
    val auxPowerButton = remember(powerTarget) { powerTarget?.let(::findComboAuxiliaryPowerButton) }
    val auxSourceButton = remember(powerTarget) { powerTarget?.let(::findComboAuxiliarySourceButton) }
    val hasAuxControls = powerTarget != null && (auxPowerButton != null || auxSourceButton != null)

    Surface(
        shape = ExpressiveShapeTokens.Card24,
        color = ExpressiveSurface.card,
        modifier = modifier
            .fillMaxWidth()
            .testTag("combo_active_quick_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.control_combo_bar_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                ActionIconButton(
                    label = stringResource(R.string.control_combo_bar_edit),
                    onClick = comboState.onOpenLinkingSheet,
                    modifier = Modifier.testTag("combo_bar_configure_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            if (hasAuxControls && powerTarget != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = getCategoryIcon(powerTarget),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = powerTarget.name,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (auxPowerButton != null) {
                        val cd = stringResource(R.string.control_combo_aux_power_desc, powerTarget.name)
                        FilledTonalButton(
                            onClick = {
                                HapticHelper.performRemoteClick(haptic, context)
                                comboState.onSendAuxiliaryButton(powerTarget.id, auxPowerButton)
                            },
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("combo_aux_power_button")
                                .semantics { contentDescription = cd }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.control_power),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (auxSourceButton != null) {
                        val cd = stringResource(R.string.control_combo_aux_source_desc, powerTarget.name)
                        FilledTonalButton(
                            onClick = {
                                HapticHelper.performRemoteClick(haptic, context)
                                comboState.onSendAuxiliaryButton(powerTarget.id, auxSourceButton)
                            },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("combo_aux_source_button")
                                .semantics { contentDescription = cd }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Input,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.control_source),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            val roleBadges = buildList {
                targets.navigationAndChannel?.let { navTarget ->
                    add(
                        Triple(
                            getCategoryIcon(navTarget),
                            stringResource(R.string.control_combo_badge_nav, navTarget.name),
                            "combo_badge_nav"
                        )
                    )
                }
                targets.volume?.let { volTarget ->
                    add(
                        Triple(
                            getCategoryIcon(volTarget),
                            stringResource(R.string.control_combo_badge_volume, volTarget.name),
                            "combo_badge_volume"
                        )
                    )
                }
            }
            if (roleBadges.isNotEmpty()) {
                if (hasAuxControls) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    roleBadges.forEach { (icon, text, tag) ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag(tag)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ComboRemoteLinkingBottomSheet(
    primary: RemoteProfile,
    allRemotes: List<RemoteProfile>,
    resolvedTargets: ResolvedComboTargets,
    sheetState: SheetState,
    onUpdateBindings: (ComboRemoteBindings) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var selectedRole by rememberSaveable(primary.id) { mutableStateOf(ComboRemoteRole.VOLUME) }
    val currentBindings = primary.comboBindings
    val selectedTargetId = currentBindings.remoteIdFor(selectedRole)
    val candidates = remember(primary, allRemotes, selectedRole) {
        rankComboCandidates(primary, allRemotes, selectedRole)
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
                        .testTag("combo_linking_sheet")
                ) {
                    ExpressiveSheetHeader(
                        title = stringResource(R.string.control_combo_sheet_title),
                        modifier = Modifier.padding(bottom = Spacing.compact),
                        trailingAction = if (currentBindings.hasAnyBinding) {
                            {
                                TextButton(
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        onUpdateBindings(ComboRemoteBindings())
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("combo_clear_all_button")
                                ) {
                                    Text(stringResource(R.string.control_combo_clear_all))
                                }
                            }
                        } else null
                    )

                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.page, vertical = Spacing.compact),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                    ) {
                        ComboRoleToggle(
                            label = stringResource(R.string.control_combo_role_power_source),
                            icon = Icons.Rounded.PowerSettingsNew,
                            checked = selectedRole == ComboRemoteRole.POWER_AND_SOURCE,
                            onCheckedChange = { selectedRole = ComboRemoteRole.POWER_AND_SOURCE },
                            testTag = "combo_role_power_source"
                        )
                        ComboRoleToggle(
                            label = stringResource(R.string.control_combo_role_nav_channel),
                            icon = Icons.Rounded.Tv,
                            checked = selectedRole == ComboRemoteRole.NAVIGATION_AND_CHANNEL,
                            onCheckedChange = { selectedRole = ComboRemoteRole.NAVIGATION_AND_CHANNEL },
                            testTag = "combo_role_nav_channel"
                        )
                        ComboRoleToggle(
                            label = stringResource(R.string.control_combo_role_volume),
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            checked = selectedRole == ComboRemoteRole.VOLUME,
                            onCheckedChange = { selectedRole = ComboRemoteRole.VOLUME },
                            testTag = "combo_role_volume"
                        )
                    }

                    StateSwap(
                        target = selectedRole,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.page, vertical = Spacing.compact),
                        enterSpec = AppMotion.current.fastEffectsSpec(),
                        crossfade = false,
                        compact = true
                    ) { role ->
                        Text(
                            text = stringResource(roleDescriptionRes(role)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    val missingNotice = if (resolvedTargets.isMissing(selectedRole)) {
                        stringResource(R.string.control_combo_missing_target_notice)
                    } else null
                    InlineNotice(missingNotice) { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.page, vertical = Spacing.compact)
                                .testTag("combo_missing_target_notice")
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .animateLayoutChange()
                            .testTag("combo_candidate_list"),
                        contentPadding = PaddingValues(
                            start = Spacing.page,
                            end = Spacing.page,
                            top = Spacing.small,
                            bottom = Spacing.large
                        ),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                    ) {
                        item(key = "combo_use_current") {
                            ExpressiveSingleChoiceRow(
                                title = stringResource(R.string.control_combo_use_current),
                                description = stringResource(R.string.control_combo_use_current_desc),
                                selected = selectedTargetId == null || resolvedTargets.isMissing(selectedRole),
                                onClick = {
                                    HapticHelper.performSelection(haptic, context)
                                    onUpdateBindings(currentBindings.withRole(selectedRole, null))
                                },
                                index = 0,
                                count = 1,
                                icon = getCategoryIcon(primary),
                                modifier = Modifier.testTag("combo_option_use_current")
                            )
                        }

                        if (candidates.isEmpty) {
                            item(key = "combo_empty") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.large),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = stringResource(R.string.control_combo_empty_candidates),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            if (candidates.sameRoom.isNotEmpty()) {
                                item(key = "combo_section_same_room") {
                                    SectionHeader(
                                        text = stringResource(R.string.control_combo_section_same_room),
                                        modifier = Modifier.padding(top = Spacing.medium, bottom = Spacing.compact)
                                    )
                                }
                                itemsIndexed(
                                    items = candidates.sameRoom,
                                    key = { _, item -> "same_${item.profile.id}" }
                                ) { index, candidate ->
                                    ComboCandidateRow(
                                        candidate = candidate,
                                        selected = selectedTargetId == candidate.profile.id,
                                        index = index,
                                        count = candidates.sameRoom.size,
                                        onClick = {
                                            HapticHelper.performSelection(haptic, context)
                                            onUpdateBindings(
                                                currentBindings.withRole(selectedRole, candidate.profile.id)
                                            )
                                        }
                                    )
                                }
                            }

                            if (candidates.otherRemotes.isNotEmpty()) {
                                item(key = "combo_section_other") {
                                    SectionHeader(
                                        text = stringResource(R.string.control_combo_section_other_remotes),
                                        modifier = Modifier.padding(top = Spacing.medium, bottom = Spacing.compact)
                                    )
                                }
                                itemsIndexed(
                                    items = candidates.otherRemotes,
                                    key = { _, item -> "other_${item.profile.id}" }
                                ) { index, candidate ->
                                    ComboCandidateRow(
                                        candidate = candidate,
                                        selected = selectedTargetId == candidate.profile.id,
                                        index = index,
                                        count = candidates.otherRemotes.size,
                                        onClick = {
                                            HapticHelper.performSelection(haptic, context)
                                            onUpdateBindings(
                                                currentBindings.withRole(selectedRole, candidate.profile.id)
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

@Composable
private fun ComboRoleToggle(
    label: String,
    icon: ImageVector,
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
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ComboCandidateRow(
    candidate: ComboRoleCandidate,
    selected: Boolean,
    index: Int,
    count: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val typeLabel = localizedLabel(candidate.profile.effectiveApplianceType(), context)
    val room = candidate.profile.room.trim()
    val subtitle = if (room.isNotEmpty()) {
        stringResource(R.string.control_combo_candidate_meta, room, typeLabel)
    } else {
        typeLabel
    }
    ExpressiveSingleChoiceRow(
        title = candidate.profile.name,
        description = subtitle,
        selected = selected,
        onClick = onClick,
        index = index,
        count = count,
        icon = getCategoryIcon(candidate.profile),
        modifier = Modifier.testTag("combo_candidate_${candidate.profile.id}")
    )
}

private fun roleDescriptionRes(role: ComboRemoteRole): Int = when (role) {
    ComboRemoteRole.POWER_AND_SOURCE -> R.string.control_combo_role_power_source_desc
    ComboRemoteRole.NAVIGATION_AND_CHANNEL -> R.string.control_combo_role_nav_channel_desc
    ComboRemoteRole.VOLUME -> R.string.control_combo_role_volume_desc
}
