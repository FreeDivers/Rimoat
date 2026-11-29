@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.resolveRoomName
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

@Composable
fun RoomPickerField(
    room: String,
    rooms: List<String>,
    onRoomChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var expanded by remember { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val choices = remember(rooms, room) { listOf("") + (rooms + room).filter { it.isNotBlank() }.distinct() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.screen_room_optional), style = MaterialTheme.typography.bodyMedium)
        Box {
            FilledTonalButton(
                onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("room_picker"),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(room.ifBlank { stringResource(R.string.room_picker_none) }, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Rounded.ExpandMore, null)
            }
            ExpressiveDropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }, selectable = true) {
                choices.forEachIndexed { index, choice ->
                    ExpressiveSelectableMenuItem(
                        selected = room == choice,
                        onClick = { expanded = false; onRoomChange(choice) },
                        text = { Text(choice.ifBlank { stringResource(R.string.room_picker_none) }) },
                        index = index, count = choices.size + 1
                    )
                }
                ExpressiveMenuItem(
                    onClick = { expanded = false; name = ""; creating = true },
                    text = { Text(stringResource(R.string.room_picker_create)) },
                    index = choices.size, count = choices.size + 1
                )
            }
        }
    }
    if (creating && enabled) MotionAlertDialog(
        onDismissRequest = { creating = false },
        title = { Text(stringResource(R.string.screen_add_room)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ExpressiveTextField(name, { name = it.take(60) },
                    label = { Text(stringResource(R.string.screen_room_name)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = false)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onRoomChange(resolveRoomName(name, choices)); creating = false
            }, enabled = name.isNotBlank(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_save)) }
        },
        dismissButton = {
            TextButton(onClick = { creating = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_cancel)) }
        }
    )
}
