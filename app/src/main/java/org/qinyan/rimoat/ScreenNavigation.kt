package org.qinyan.rimoat

internal fun AppScreen.motionKey(): String = when (this) {
    AppScreen.Rooms, AppScreen.SearchRooms -> "rooms"
    AppScreen.Trash -> "trash"
    AppScreen.Settings -> "settings"
    AppScreen.LauncherShortcuts -> "launcher_shortcuts"
    AppScreen.About -> "about"
    AppScreen.OpenSourceLicenses -> "licenses"
    is AppScreen.LibraryLicense -> "licenses"
    AppScreen.RemoteList -> "list"
    AppScreen.AddRemote -> "add"
    is AppScreen.RemoteControl -> "control:$remoteId"
    is AppScreen.CustomRemoteWizard -> "wizard:$sessionId"
}

internal fun AppScreen.backDestination(wide: Boolean = false): AppScreen? = when (this) {
    AppScreen.Rooms, AppScreen.Trash, AppScreen.LauncherShortcuts, AppScreen.About -> AppScreen.Settings
    AppScreen.SearchRooms -> AppScreen.RemoteList
    AppScreen.OpenSourceLicenses -> AppScreen.About
    is AppScreen.LibraryLicense -> if (wide) AppScreen.About else AppScreen.OpenSourceLicenses
    AppScreen.RemoteList -> null // Leave root back to Android's back-to-home animation.
    else -> AppScreen.RemoteList
}

internal fun AppScreen.ancestorMotionKeys(wide: Boolean = false): Set<String> = buildSet {
    val visited = mutableSetOf<AppScreen>()
    var cursor: AppScreen? = this@ancestorMotionKeys
    while (cursor != null && visited.add(cursor)) {
        add(cursor.motionKey())
        cursor = cursor.backDestination(wide)
    }
}
