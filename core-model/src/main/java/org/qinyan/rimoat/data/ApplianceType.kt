package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable

/** Specific appliance identity, independent of the broad remote-list filters. */
@Serializable
enum class ApplianceType(val catalogCode: String, val category: DeviceCategory) {
    TV("tv", DeviceCategory.TV),
    AC("air", DeviceCategory.AC),
    FAN("fan", DeviceCategory.FAN),
    AUDIO("amp", DeviceCategory.AUDIO),
    PROJECTOR("pjt", DeviceCategory.PROJECTOR),
    SET_TOP_BOX("stb", DeviceCategory.TV),
    DVD("dvd", DeviceCategory.AUDIO),
    CAMERA("cam", DeviceCategory.CUSTOM),
    LIGHT("light", DeviceCategory.CUSTOM),
    STREAMING_BOX("box", DeviceCategory.TV),
    IPTV("ipt", DeviceCategory.TV),
    AIR_PURIFIER("purifier", DeviceCategory.FAN),
    WATER_HEATER("heater", DeviceCategory.CUSTOM),
    ROBOT_VACUUM("vacuum", DeviceCategory.CUSTOM),
    CUSTOM("custom", DeviceCategory.CUSTOM);

    /** True when this type narrows its broad [category] (e.g. set-top box under TV, camera under Custom). */
    val isSpecificSubtype: Boolean
        get() = this != fromCategory(category)

    companion object {
        private val sourceRemoteCodeRegex = Regex("^R_(?:(?:compat|spec)_)?([a-zA-Z]+)_.*$")

        fun fromCategory(category: DeviceCategory): ApplianceType = when (category) {
            DeviceCategory.TV -> TV
            DeviceCategory.AC -> AC
            DeviceCategory.FAN -> FAN
            DeviceCategory.AUDIO -> AUDIO
            DeviceCategory.PROJECTOR -> PROJECTOR
            DeviceCategory.CUSTOM -> CUSTOM
        }

        fun fromCatalogCategoryId(categoryId: Int): ApplianceType? = when (categoryId) {
            1 -> TV
            2 -> AC
            3 -> FAN
            4 -> PROJECTOR
            5 -> SET_TOP_BOX
            6 -> DVD
            7 -> CAMERA
            8 -> LIGHT
            9 -> AUDIO
            10 -> IPTV
            11 -> STREAMING_BOX
            12 -> AIR_PURIFIER
            13 -> WATER_HEATER
            14 -> ROBOT_VACUUM
            else -> null
        }

        fun fromCatalogCode(code: String?): ApplianceType? {
            val normalized = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.catalogCode == normalized }
        }

        fun fromSourceRemoteId(sourceRemoteId: String?): ApplianceType? {
            val trimmed = sourceRemoteId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val code = sourceRemoteCodeRegex.matchEntire(trimmed)?.groupValues?.get(1) ?: return null
            return fromCatalogCode(code)
        }

        /**
         * Resolves the effective [ApplianceType] for [profile] without mutating saved fields:
         * explicit [RemoteProfile.applianceType] -> legacy catalog prefix from [RemoteProfile.sourceRemoteId]
         * or legacy catalog button IDs -> broad [RemoteProfile.category] fallback.
         */
        fun resolve(profile: RemoteProfile): ApplianceType {
            profile.applianceType?.let { return it }
            fromSourceRemoteId(profile.sourceRemoteId)?.let { return it }
            val buttonInferred = profile.buttons
                .asSequence()
                .mapNotNull { fromSourceRemoteId(it.id) }
                .distinct()
                .take(2)
                .toList()
                .singleOrNull()
            if (buttonInferred != null) return buttonInferred
            return fromCategory(profile.category)
        }
    }
}

fun RemoteProfile.effectiveApplianceType(): ApplianceType = ApplianceType.resolve(this)

fun RemoteProfile.effectiveCategory(): DeviceCategory = effectiveApplianceType().category
