package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.RemoteRepository

class RoomViewModel(
    private val repository: RemoteRepository,
    private val onRoomEdited: (String?, String?) -> Unit = { _, _ -> }
) : OperationViewModel() {
    val rooms = repository.rooms
    val allRemotes = repository.remotes
    fun editRoom(oldName: String?, newName: String?, onError: ((org.qinyan.rimoat.i18n.UiText) -> Unit)? = null, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.editRoom(oldName, newName)
        onRoomEdited(oldName, newName?.trim())
        onSaved()
    }
    fun moveToRoom(id: String, room: String) = performStorageOperation { repository.moveToRoom(id, room) }
}
