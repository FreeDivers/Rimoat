@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.resolveRoomName
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

@Composable
fun RoomPickerField(
    room: String,
    rooms: List<String>,
    onRoomChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var createdRooms by rememberSaveable(
        stateSaver = listSaver(save = { it }, restore = { it })
    ) { mutableStateOf(emptyList<String>()) }
    val choices = remember(rooms, room, createdRooms) {
        listOf("") + (rooms + createdRooms + room).filter { it.isNotBlank() }.distinct()
    }
    val colorScheme = MaterialTheme.colorScheme
    val isDark = ExpressiveSurface.isDark
    val inDialog = LocalExpressiveDialogSurface.current
    val uncheckedContainerColor = when {
        inDialog && isDark -> colorScheme.surfaceContainerLow
        inDialog -> colorScheme.surfaceContainerLowest
        isDark -> colorScheme.surfaceContainerHigh
        else -> colorScheme.surfaceContainer
    }
    val chipColors = ToggleButtonDefaults.colors(
        containerColor = uncheckedContainerColor,
        contentColor = colorScheme.onSurface,
        checkedContainerColor = colorScheme.primary,
        checkedContentColor = colorScheme.onPrimary
    )
    val scrollState = rememberScrollState()

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.screen_room_optional),
            style = MaterialTheme.typography.labelLarge,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() }
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 144.dp)
                .scrollEdgeFade(scrollState, vertical = true)
                .verticalScroll(scrollState)
                .selectableGroup()
                .testTag("room_picker"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            choices.forEach { choice ->
                val isSelected = room == choice
                val label = choice.ifBlank { stringResource(R.string.room_picker_none) }
                ToggleButton(
                    checked = isSelected,
                    onCheckedChange = {
                        if (room != choice) onRoomChange(choice)
                    },
                    enabled = enabled,
                    colors = chipColors,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            selected = isSelected
                            role = Role.RadioButton
                        }
                ) {
                    Text(label)
                }
            }
            OutlinedButton(
                onClick = {
                    name = ""
                    creating = true
                },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = colorScheme.onSurfaceVariant
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (enabled) colorScheme.outlineVariant else colorScheme.outlineVariant.copy(alpha = 0.38f)
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.room_picker_create))
            }
        }
    }

    if (creating && enabled) {
        MotionAlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.screen_add_room)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ExpressiveTextField(
                        value = name,
                        onValueChange = { name = it.take(60) },
                        label = { Text(stringResource(R.string.screen_room_name)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val resolved = resolveRoomName(name, choices)
                        if (resolved.isNotBlank()) {
                            if (resolved !in createdRooms) createdRooms = createdRooms + resolved
                            onRoomChange(resolved)
                        }
                        creating = false
                    },
                    enabled = name.isNotBlank(),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { creating = false },
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }
}
