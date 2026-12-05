package org.qinyan.rimoat.widget

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WidgetShortcutPicker(
    choosingRemote: Boolean,
    choosing: Boolean,
    currentDraft: WidgetConfiguration?,
    snapshot: WidgetSnapshot,
    kind: WidgetKind,
    wide: Boolean,
    chooseRemoteId: String,
    change: (WidgetConfiguration) -> Unit,
    onChooseRemote: (String) -> Unit,
    onDismissRemote: () -> Unit,
    onDismissShortcut: () -> Unit
) {
    val context = LocalContext.current
    if (choosingRemote && currentDraft != null) {
        var pendingRemoteId by rememberSaveable { mutableStateOf("") }
        val pendingRemote = snapshot.profiles.firstOrNull { it.id == pendingRemoteId }
        fun selectRemote(profile: RemoteProfile) {
            val commands = snapshot.commands[profile.id].orEmpty()
            val primary = WidgetCommands.default(profile, commands, context)
            val keys = if (kind == WidgetKind.SINGLE) listOfNotNull(primary) else
                (listOfNotNull(primary) + commands.take(6).map { WidgetShortcut(profile.id, it.id) }).distinct().take(6)
            change(currentDraft.copy(remoteId = profile.id, shortcuts = keys))
            onDismissRemote()
        }
        if (pendingRemote != null) {
            MotionAlertDialog(
                onDismissRequest = { pendingRemoteId = "" },
                title = { Text(stringResource(R.string.widget_change_remote)) },
                text = { Text(stringResource(R.string.widget_replace_shortcuts_confirmation, pendingRemote.name)) },
                confirmButton = {
                    Button(
                        onClick = { selectRemote(pendingRemote) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.widget_done))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { pendingRemoteId = "" },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.widget_cancel))
                    }
                }
            )
        } else MotionAlertDialog(
            onDismissRequest = onDismissRemote,
            title = { Text(stringResource(R.string.widget_select_remote)) },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    itemsIndexed(snapshot.profiles, key = { _, profile -> profile.id }) { index, profile ->
                        ExpressiveSingleChoiceRow(
                            title = profile.name, description = profile.room.takeIf(String::isNotBlank),
                            icon = getCategoryIcon(profile), iconShape = MaterialTheme.shapes.medium,
                            index = index, count = snapshot.profiles.size,
                            selected = profile.id == currentDraft.remoteId,
                            onClick = {
                                when {
                                    profile.id == currentDraft.remoteId -> onDismissRemote()
                                    currentDraft.shortcuts.isNotEmpty() -> pendingRemoteId = profile.id
                                    else -> selectRemote(profile)
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissRemote, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.widget_cancel))
                }
            }
        )
    }
    if (choosing && currentDraft != null) {
        // Dialog edits survive recreation but only replace the screen draft on Done.
        var selection by rememberSaveable(stateSaver = Saver<WidgetConfiguration, String>(
            save = { Json.encodeToString(it) }, restore = { Json.decodeFromString(it) }
        )) { mutableStateOf(currentDraft) }
        val multiple = kind != WidgetKind.SINGLE
        val boundProfile = snapshot.profiles.firstOrNull { it.id == currentDraft.remoteId }
        val lockedToRemote = kind == WidgetKind.STATUS && boundProfile != null
        val showTwoPane = wide && !lockedToRemote
        val selectedProfile = if (lockedToRemote) boundProfile else
            snapshot.profiles.firstOrNull { it.id == chooseRemoteId }
                ?: if (showTwoPane) snapshot.profiles.firstOrNull() else null
        MotionAlertDialog(
            onDismissRequest = onDismissShortcut,
            title = { Text(selectedProfile?.name ?: stringResource(R.string.widget_select_remote)) },
            modifier = if (showTwoPane) Modifier.safeDrawingPadding().widthIn(max = 840.dp).fillMaxWidth() else Modifier,
            properties = DialogProperties(usePlatformDefaultWidth = !showTwoPane),
            text = {
                val remotes: @Composable () -> Unit = {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                        itemsIndexed(snapshot.profiles, key = { _, profile -> profile.id }) { index, profile ->
                            ExpressiveSingleChoiceRow(
                                title = profile.name, description = profile.room.takeIf(String::isNotBlank),
                                icon = getCategoryIcon(profile), iconShape = MaterialTheme.shapes.medium,
                                index = index, count = snapshot.profiles.size,
                                selected = profile.id == selectedProfile?.id,
                                onClick = { onChooseRemote(profile.id) }
                            )
                        }
                    }
                }
                val buttons: @Composable () -> Unit = {
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                    ) {
                        if (!showTwoPane && !lockedToRemote && selectedProfile != null) item {
                            TextButton(
                                onClick = { onChooseRemote("") },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.widget_change_remote))
                            }
                        }
                        if (selectedProfile != null) {
                            val commands = snapshot.commands[selectedProfile.id].orEmpty()
                            if (commands.isEmpty()) item {
                                Text(
                                    stringResource(R.string.widget_no_buttons),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                            if (multiple && selection.shortcuts.size >= WidgetConfiguration.MAX_SHORTCUTS) item {
                                Text(
                                    stringResource(R.string.widget_max_shortcuts, WidgetConfiguration.MAX_SHORTCUTS),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                            itemsIndexed(commands, key = { _, it -> it.id }) { index, command ->
                                val shortcut = WidgetShortcut(selectedProfile.id, command.id)
                                val checked = shortcut in selection.shortcuts
                                val enabled = checked || selection.shortcuts.size < WidgetConfiguration.MAX_SHORTCUTS
                                val clickLabel = stringResource(R.string.widget_select_shortcut)
                                ExpressiveSegmentedSurface(
                                    index = index,
                                    count = commands.size,
                                    containerColor = ExpressiveSurface.dialogCard
                                ) {
                                    ListItem(
                                        headlineContent = { Text(command.displayLabel(selectedProfile, context)) },
                                        trailingContent = if (multiple) ({ Checkbox(checked, onCheckedChange = null, enabled = enabled) }) else null,
                                        colors = ListItemDefaults.colors(
                                            containerColor = Color.Transparent,
                                            headlineColor = if (enabled) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            }
                                        ),
                                        modifier = if (multiple) Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) {
                                            val keys = if (checked) selection.shortcuts - shortcut else
                                                (if (kind == WidgetKind.STATUS) selection.shortcuts.filter { it.remoteId == selectedProfile.id }
                                                    else selection.shortcuts) + shortcut
                                            selection = selection.copy(shortcuts = keys,
                                                remoteId = if (kind == WidgetKind.PANEL) selection.remoteId else selectedProfile.id)
                                        } else Modifier.clickable(role = Role.Button, onClickLabel = clickLabel) {
                                            change(currentDraft.copy(remoteId = selectedProfile.id, shortcuts = listOf(shortcut)))
                                            onDismissShortcut()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (showTwoPane) BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    TwoPaneLayout(Modifier.fillMaxSize(), primaryFraction = .4f, primary = remotes, secondary = buttons)
                } else if (selectedProfile == null) remotes() else buttons()
            },
            confirmButton = {
                if (multiple) {
                    Button(
                        onClick = {
                            change(selection)
                            onDismissShortcut()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.widget_done))
                    }
                } else {
                    TextButton(
                        onClick = onDismissShortcut,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Text(stringResource(R.string.widget_cancel))
                    }
                }
            },
            dismissButton = if (multiple) ({
                TextButton(
                    onClick = onDismissShortcut,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.widget_cancel))
                }
            }) else null
        )
    }
}
