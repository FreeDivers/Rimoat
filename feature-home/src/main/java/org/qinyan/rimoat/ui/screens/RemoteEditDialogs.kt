@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.RoomPickerField
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

@Composable
@androidx.annotation.VisibleForTesting
fun RemoteEditNameDialog(
    profile: RemoteProfile,
    displayedError: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    busy: Boolean = false,
    onInputChanged: () -> Unit = {}
) {
    var name by rememberSaveable(profile.id) { mutableStateOf(profile.name) }
    val canSave = !busy && name.isNotBlank()
    MotionAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.screen_edit_name)) },
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ExpressiveTextField(
                    value = name,
                    onValueChange = {
                        name = it.take(100)
                        onInputChanged()
                    },
                    label = { Text(stringResource(R.string.screen_remote_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (canSave) onSave(name)
                    })
                )
                InlineNotice(displayedError) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = { onSave(name) },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_cancel))
            }
        }
    )
}

@Composable
@androidx.annotation.VisibleForTesting
fun RemoteEditRoomDialog(
    profile: RemoteProfile,
    displayedError: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    busy: Boolean = false,
    onInputChanged: () -> Unit = {},
    rooms: List<String> = emptyList()
) {
    var room by rememberSaveable(profile.id) { mutableStateOf(profile.room) }
    MotionAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.screen_edit_room)) },
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RoomPickerField(
                    room = room,
                    rooms = rooms,
                    onRoomChange = {
                        room = it
                        onInputChanged()
                    },
                    enabled = !busy,
                    showLabel = false
                )
                InlineNotice(displayedError) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = { onSave(room) },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_cancel))
            }
        }
    )
}

@Composable
@androidx.annotation.VisibleForTesting
fun RemoteEditApplianceTypeDialog(
    profile: RemoteProfile,
    displayedError: String?,
    onDismiss: () -> Unit,
    onSave: (ApplianceType) -> Unit,
    busy: Boolean = false,
    onInputChanged: () -> Unit = {}
) {
    var selectedType by rememberSaveable(profile.id) { mutableStateOf(profile.effectiveApplianceType()) }
    MotionAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.home_edit_appliance_type_title)) },
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .selectableGroup()
                        .testTag("edit_appliance_type_list"),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    val allTypes = ApplianceType.entries
                    allTypes.forEachIndexed { index, type ->
                        ExpressiveSingleChoiceRow(
                            title = type.label(),
                            selected = selectedType == type,
                            enabled = !busy,
                            onClick = {
                                selectedType = type
                                onInputChanged()
                            },
                            index = index,
                            count = allTypes.size,
                            icon = getCategoryIcon(type),
                            modifier = Modifier.testTag("edit_appliance_type_${type.catalogCode}")
                        )
                    }
                }
                InlineNotice(displayedError) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = { onSave(selectedType) },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_save))
            }
        },
        dismissButton = {
            TextButton(
                enabled = !busy,
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_cancel))
            }
        }
    )
}
