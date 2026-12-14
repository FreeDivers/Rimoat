package org.qinyan.rimoat.data.db

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile

internal val compactStorageJson = Json {
    prettyPrint = false
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal object RemoteEntityMapper {
    private val buttonsListSerializer = ListSerializer(RemoteButton.serializer())
    private val stringListSerializer = ListSerializer(String.serializer())

    fun toEntity(profile: RemoteProfile): RemoteEntity = RemoteEntity(
        id = profile.id,
        name = profile.name,
        brand = profile.brand,
        category = profile.category.name,
        room = profile.room,
        isFavorite = profile.isFavorite,
        updatedAt = profile.updatedAt,
        lastUsedAt = profile.lastUsedAt,
        lastSentAt = profile.lastSentAt,
        sourceRemoteId = profile.sourceRemoteId,
        acProtocolId = profile.acProtocolId,
        acSettingsJson = encodeAcSettings(profile.acSettings),
        useStaticAcButtons = profile.useStaticAcButtons,
        verifiedFunctionsJson = encodeVerifiedFunctions(profile.verifiedFunctions),
        catalogVersion = profile.catalogVersion,
        panelLayoutJson = encodePanelLayout(profile.panelLayout),
        applianceType = profile.applianceType?.name,
        keySchemaVersion = profile.keySchemaVersion,
        brandIdx = profile.brandIdx,
        buttonsJson = encodeButtons(profile.buttons)
    )

    fun toProfile(entity: RemoteEntity): RemoteProfile = RemoteProfile(
        id = entity.id,
        name = entity.name,
        brand = entity.brand,
        category = DeviceCategory.valueOf(entity.category),
        buttons = compactStorageJson.decodeFromString(buttonsListSerializer, entity.buttonsJson),
        updatedAt = entity.updatedAt,
        isFavorite = entity.isFavorite,
        sourceRemoteId = entity.sourceRemoteId,
        acProtocolId = entity.acProtocolId,
        acSettings = compactStorageJson.decodeFromString(AcSettings.serializer(), entity.acSettingsJson),
        useStaticAcButtons = entity.useStaticAcButtons,
        room = entity.room,
        lastUsedAt = entity.lastUsedAt,
        lastSentAt = entity.lastSentAt,
        verifiedFunctions = compactStorageJson.decodeFromString(stringListSerializer, entity.verifiedFunctionsJson),
        catalogVersion = entity.catalogVersion,
        panelLayout = compactStorageJson.decodeFromString(RemotePanelLayout.serializer(), entity.panelLayoutJson),
        applianceType = entity.applianceType?.let(ApplianceType::valueOf),
        keySchemaVersion = entity.keySchemaVersion,
        brandIdx = entity.brandIdx
    )

    fun encodeAcSettings(settings: AcSettings): String =
        compactStorageJson.encodeToString(AcSettings.serializer(), settings)

    fun encodePanelLayout(layout: RemotePanelLayout): String =
        compactStorageJson.encodeToString(RemotePanelLayout.serializer(), layout)

    fun encodeVerifiedFunctions(functions: List<String>): String =
        compactStorageJson.encodeToString(stringListSerializer, functions)

    fun encodeButtons(buttons: List<RemoteButton>): String =
        compactStorageJson.encodeToString(buttonsListSerializer, buttons)

    fun encodeProfile(profile: RemoteProfile): String =
        compactStorageJson.encodeToString(RemoteProfile.serializer(), profile)

    fun decodeProfile(json: String): RemoteProfile =
        compactStorageJson.decodeFromString(RemoteProfile.serializer(), json)
}
