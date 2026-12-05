@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ShortcutSelectionMode
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.CategoryIconBadge
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.LauncherShortcutsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LauncherShortcutsScreen(
    viewModel: LauncherShortcutsViewModel,
    onBack: () -> Unit
) {
    val remotes by viewModel.remotes.collectAsStateWithLifecycle()
    val mode by viewModel.shortcutMode.collectAsStateWithLifecycle()
    val manualIds by viewModel.manualShortcutIds.collectAsStateWithLifecycle()
    val maxCount = viewModel.maxShortcutCount
    val screenActive = LocalMotionActive.current
    val wide = rememberWideLayout()

    val orderedRemotes = remember(remotes) {
        remotes.filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedWith(compareByDescending<RemoteProfile> { it.isFavorite }.thenByDescending { it.lastUsedAt })
    }
    val activeIds = remember(orderedRemotes) { orderedRemotes.mapTo(mutableSetOf()) { it.id } }
    val effectiveSelectedIds = remember(manualIds, activeIds) {
        manualIds.filterTo(mutableSetOf()) { it in activeIds }
    }
    val selectedCount = effectiveSelectedIds.size
    val limitReached = selectedCount >= maxCount
    val autoPreviewRemotes = remember(orderedRemotes, maxCount) {
        orderedRemotes.take(maxCount.coerceAtLeast(0))
    }

    val portraitListState = rememberLazyListState()
    val primaryListState = rememberLazyListState()
    val secondaryListState = rememberLazyListState()
    val scrollBehavior = rememberContentTopAppBarScrollBehavior(portraitListState, enabled = !wide)

    ProvideExpressiveCanvas {
        Scaffold(
            modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
            containerColor = ExpressiveSurface.canvas,
            topBar = {
                ExpressivePageTopBar(
                    title = stringResource(R.string.settings_launcher_shortcuts),
                    wide = wide,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        ActionIconButton(stringResource(R.string.screen_back), onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.screen_back))
                        }
                    }
                )
            }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                if (wide) {
                    TwoPaneLayout(
                        primary = {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                state = primaryListState,
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)
                            ) {
                                item("mode") {
                                    ShortcutModeSection(
                                        mode = mode,
                                        enabled = screenActive,
                                        onSelectMode = viewModel::setMode
                                    )
                                }
                            }
                        },
                        secondary = {
                            StateFade(target = mode, modifier = Modifier.fillMaxSize()) { currentMode ->
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    state = secondaryListState,
                                    contentPadding = PaddingValues(bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    shortcutListItems(
                                        mode = currentMode,
                                        orderedRemotes = orderedRemotes,
                                        autoPreviewRemotes = autoPreviewRemotes,
                                        selectedIds = effectiveSelectedIds,
                                        maxCount = maxCount,
                                        limitReached = limitReached,
                                        enabled = screenActive,
                                        onToggle = viewModel::toggleRemote
                                    )
                                }
                            }
                        }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.contentWidth().fillMaxSize(),
                        state = portraitListState,
                        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                    ) {
                        item("mode") {
                            ShortcutModeSection(
                                mode = mode,
                                enabled = screenActive,
                                onSelectMode = viewModel::setMode
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                        shortcutListItems(
                            mode = mode,
                            orderedRemotes = orderedRemotes,
                            autoPreviewRemotes = autoPreviewRemotes,
                            selectedIds = effectiveSelectedIds,
                            maxCount = maxCount,
                            limitReached = limitReached,
                            enabled = screenActive,
                            onToggle = viewModel::toggleRemote
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutModeSection(
    mode: ShortcutSelectionMode,
    enabled: Boolean,
    onSelectMode: (ShortcutSelectionMode) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionHeader(
            text = stringResource(R.string.settings_launcher_shortcuts_mode_section),
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
        ) {
            ExpressiveSingleChoiceRow(
                title = stringResource(R.string.settings_launcher_shortcuts_mode_auto),
                icon = Icons.Rounded.AutoAwesome,
                selected = mode == ShortcutSelectionMode.AUTO,
                enabled = enabled,
                index = 0,
                count = 2,
                onClick = { onSelectMode(ShortcutSelectionMode.AUTO) }
            )
            ExpressiveSingleChoiceRow(
                title = stringResource(R.string.settings_launcher_shortcuts_mode_manual),
                icon = Icons.Rounded.Checklist,
                selected = mode == ShortcutSelectionMode.MANUAL,
                enabled = enabled,
                index = 1,
                count = 2,
                onClick = { onSelectMode(ShortcutSelectionMode.MANUAL) }
            )
        }
    }
}

private fun LazyListScope.shortcutListItems(
    mode: ShortcutSelectionMode,
    orderedRemotes: List<RemoteProfile>,
    autoPreviewRemotes: List<RemoteProfile>,
    selectedIds: Set<String>,
    maxCount: Int,
    limitReached: Boolean,
    enabled: Boolean,
    onToggle: (String) -> Unit
) {
    item("list_header") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionHeader(
                text = stringResource(
                    if (mode == ShortcutSelectionMode.MANUAL) {
                        R.string.settings_launcher_shortcuts_select_title
                    } else {
                        R.string.settings_launcher_shortcuts_auto_preview_title
                    }
                ),
                modifier = Modifier.weight(1f)
            )
            if (mode == ShortcutSelectionMode.MANUAL) {
                Text(
                    text = stringResource(R.string.settings_launcher_shortcuts_count_ratio, selectedIds.size, maxCount),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
        }
    }

    val displayedRemotes = if (mode == ShortcutSelectionMode.MANUAL) orderedRemotes else autoPreviewRemotes
    if (displayedRemotes.isEmpty()) {
        item("empty") {
            ShortcutEmptyCard()
        }
    } else if (mode == ShortcutSelectionMode.MANUAL) {
        itemsIndexed(displayedRemotes, key = { _, remote -> "manual:${remote.id}" }) { index, remote ->
            val motion = AppMotion.current
            ManualShortcutRemoteRow(
                remote = remote,
                checked = remote.id in selectedIds,
                enabled = enabled && (remote.id in selectedIds || !limitReached),
                index = index,
                count = displayedRemotes.size,
                onToggle = { onToggle(remote.id) },
                modifier = Modifier.animateItem(
                    fadeInSpec = motion.defaultEffectsSpec(),
                    placementSpec = motion.defaultSpatialSpec(),
                    fadeOutSpec = motion.fastEffectsSpec()
                )
            )
        }
    } else {
        itemsIndexed(displayedRemotes, key = { _, remote -> "auto:${remote.id}" }) { index, remote ->
            val motion = AppMotion.current
            AutoPreviewShortcutRow(
                remote = remote,
                index = index,
                count = displayedRemotes.size,
                modifier = Modifier.animateItem(
                    fadeInSpec = motion.defaultEffectsSpec(),
                    placementSpec = motion.defaultSpatialSpec(),
                    fadeOutSpec = motion.fastEffectsSpec()
                )
            )
        }
    }
}

@Composable
private fun ManualShortcutRemoteRow(
    remote: RemoteProfile,
    checked: Boolean,
    enabled: Boolean,
    index: Int,
    count: Int,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val motion = AppMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val rowColor by animateColorAsState(
        targetValue = if (checked) ExpressiveSurface.selectedCard else ExpressiveSurface.card,
        animationSpec = motion.fastEffectsSpec(),
        label = "shortcutRowColor"
    )
    val headlineColor = when {
        checked -> MaterialTheme.colorScheme.onPrimaryContainer
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = when {
        checked -> MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        interactionSource = interactionSource,
        containerColor = rowColor,
        modifier = modifier.fillMaxWidth()
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = remote.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingContent = {
                Text(
                    text = remoteSupportingLabel(remote),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingContent = {
                CategoryIconBadge(
                    icon = getCategoryIcon(remote),
                    size = 40.dp,
                    modifier = Modifier.alpha(if (enabled) 1f else 0.38f)
                )
            },
            trailingContent = {
                Checkbox(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled
                )
            },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent,
                headlineColor = headlineColor,
                supportingColor = supportingColor
            ),
            modifier = Modifier
                .toggleable(
                    value = checked,
                    interactionSource = interactionSource,
                    indication = ripple(),
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { onToggle() }
                )
                .padding(vertical = 4.dp)
        )
    }
}

@Composable
private fun AutoPreviewShortcutRow(
    remote: RemoteProfile,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier
) {
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        containerColor = ExpressiveSurface.card,
        modifier = modifier.fillMaxWidth()
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = remote.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingContent = {
                Text(
                    text = remoteSupportingLabel(remote),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            leadingContent = {
                CategoryIconBadge(
                    icon = getCategoryIcon(remote),
                    size = 40.dp
                )
            },
            trailingContent = if (remote.isFavorite) {
                {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = stringResource(R.string.settings_launcher_shortcuts_favorite_cd),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                null
            },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent,
                headlineColor = MaterialTheme.colorScheme.onSurface,
                supportingColor = MaterialTheme.colorScheme.onSurfaceVariant
            ),
            modifier = Modifier.padding(vertical = 4.dp)
        )
    }
}

@Composable
private fun ShortcutEmptyCard() {
    ExpressiveSegmentedSurface(
        index = 0,
        count = 1,
        containerColor = ExpressiveSurface.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.SettingsRemote,
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.settings_launcher_shortcuts_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun remoteSupportingLabel(remote: RemoteProfile): String {
    val roomLabel = remote.room.ifBlank { stringResource(R.string.screen_unassigned) }
    return if (remote.isFavorite) {
        stringResource(R.string.settings_launcher_shortcuts_room_favorite, roomLabel)
    } else {
        roomLabel
    }
}
