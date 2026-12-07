package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable

/** Controls which metadata fields appear in the subtitle of home screen remote cards. */
@Serializable
enum class HomeCardSubtitleMode(
    val showRoom: Boolean,
    val showBrand: Boolean
) {
    ROOM_AND_BRAND(showRoom = true, showBrand = true),
    ROOM_ONLY(showRoom = true, showBrand = false),
    BRAND_ONLY(showRoom = false, showBrand = true),
    NONE(showRoom = false, showBrand = false);

    companion object {
        fun fromPreference(value: String?): HomeCardSubtitleMode =
            entries.firstOrNull { it.name == value } ?: ROOM_AND_BRAND
    }
}
