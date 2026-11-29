package org.qinyan.rimoat.data

/** Reuse an existing room's spelling when a new name differs only in case or whitespace. */
fun resolveRoomName(name: String, rooms: List<String>): String {
    val trimmed = name.trim()
    return rooms.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: trimmed
}
