package org.qinyan.rimoat.data.db

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.CatalogLabelMetadata
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.CaptureSource

internal val compactStorageJson = Json {
    prettyPrint = false
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal object RemoteEntityMapper {
    private val buttonsListSerializer = ListSerializer(RemoteButton.serializer())
    private val intListSerializer = ListSerializer(Int.serializer())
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
        brandIdx = profile.brandIdx
    )

    fun toButtonEntity(
        remoteId: String,
        sortOrder: Int,
        button: RemoteButton
    ): RemoteButtonEntity = RemoteButtonEntity(
        remoteId = remoteId,
        buttonId = button.id,
        sortOrder = sortOrder,
        label = button.label,
        iconName = button.iconName,
        row = button.row,
        col = button.col,
        spanCol = button.spanCol,
        signalType = button.signalType.name,
        frequencyHz = button.frequencyHz,
        rawPatternJson = encodeIntList(button.rawPattern),
        necAddress = button.necAddress,
        necCommand = button.necCommand,
        necExtended = button.necExtended,
        sourceKeyType = button.sourceKeyType,
        sourceSlot = button.sourceSlot,
        alternateRawPatternJson = encodeIntList(button.alternateRawPattern),
        alternateFrequencyHz = button.alternateFrequencyHz,
        isLearned = button.isLearned,
        acAction = button.acAction?.name,
        builtinLabel = button.builtinLabel,
        buttonKey = button.key?.name,
        catalogLabelJson = encodeCatalogLabel(button.catalogLabel),
        captureSource = button.captureSource?.name,
        matchConclusionJson = encodeMatchConclusion(button.matchConclusion)
    )

    fun toButtonEntities(profile: RemoteProfile): List<RemoteButtonEntity> =
        profile.buttons.mapIndexed { index, button ->
            toButtonEntity(remoteId = profile.id, sortOrder = index, button = button)
        }

    fun toButton(entity: RemoteButtonEntity): RemoteButton {
        val context = "remote '${entity.remoteId}', button '${entity.buttonId}'"
        return RemoteButton(
            id = entity.buttonId,
            label = entity.label,
            iconName = entity.iconName,
            row = entity.row,
            col = entity.col,
            spanCol = entity.spanCol,
            signalType = requireEnumByName<SignalType>(entity.signalType, "signalType", context),
            frequencyHz = entity.frequencyHz,
            rawPattern = compactStorageJson.decodeFromString(intListSerializer, entity.rawPatternJson),
            necAddress = entity.necAddress,
            necCommand = entity.necCommand,
            sourceKeyType = entity.sourceKeyType,
            sourceSlot = entity.sourceSlot,
            alternateRawPattern = compactStorageJson.decodeFromString(intListSerializer, entity.alternateRawPatternJson),
            alternateFrequencyHz = entity.alternateFrequencyHz,
            isLearned = entity.isLearned,
            acAction = entity.acAction?.let { requireEnumByName<AcAction>(it, "acAction", context) },
            builtinLabel = entity.builtinLabel,
            necExtended = entity.necExtended,
            key = entity.buttonKey?.let { enumByNameOrNull<ButtonKey>(it) },
            catalogLabel = entity.catalogLabelJson?.let {
                compactStorageJson.decodeFromString(CatalogLabelMetadata.serializer(), it)
            },
            captureSource = entity.captureSource?.let {
                requireEnumByName<CaptureSource>(it, "captureSource", context)
            },
            matchConclusion = entity.matchConclusionJson?.let {
                compactStorageJson.decodeFromString(ButtonMatchConclusion.serializer(), it)
            }
        )
    }

    fun toProfile(
        entity: RemoteEntity,
        buttonEntities: List<RemoteButtonEntity>
    ): RemoteProfile = RemoteProfile(
        id = entity.id,
        name = entity.name,
        brand = entity.brand,
        category = enumByNameOrNull<DeviceCategory>(entity.category) ?: DeviceCategory.CUSTOM,
        buttons = buttonEntities.sortedBy { it.sortOrder }.map(::toButton),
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
        applianceType = entity.applianceType?.let { enumByNameOrNull<ApplianceType>(it) },
        keySchemaVersion = entity.keySchemaVersion,
        brandIdx = entity.brandIdx
    )

    private inline fun <reified T : Enum<T>> enumByNameOrNull(value: String): T? =
        enumValues<T>().firstOrNull { it.name == value }

    private inline fun <reified T : Enum<T>> requireEnumByName(
        value: String,
        field: String,
        context: String
    ): T = enumByNameOrNull<T>(value)
        ?: throw IllegalArgumentException("Unknown $field '$value' for $context")

    fun encodeIntList(values: List<Int>): String =
        compactStorageJson.encodeToString(intListSerializer, values)

    fun encodeCatalogLabel(metadata: CatalogLabelMetadata?): String? =
        metadata?.let { compactStorageJson.encodeToString(CatalogLabelMetadata.serializer(), it) }

    fun encodeMatchConclusion(conclusion: ButtonMatchConclusion?): String? =
        conclusion?.let { compactStorageJson.encodeToString(ButtonMatchConclusion.serializer(), it) }

    fun encodeAcSettings(settings: AcSettings): String =
        compactStorageJson.encodeToString(AcSettings.serializer(), settings)

    fun encodePanelLayout(layout: RemotePanelLayout): String =
        compactStorageJson.encodeToString(RemotePanelLayout.serializer(), layout)

    fun encodeVerifiedFunctions(functions: List<String>): String =
        compactStorageJson.encodeToString(stringListSerializer, functions)

    fun decodeButtonsJson(buttonsJson: String): List<RemoteButton> =
        compactStorageJson.decodeFromString(buttonsListSerializer, buttonsJson)

    fun encodeProfile(profile: RemoteProfile): String =
        compactStorageJson.encodeToString(RemoteProfile.serializer(), profile)

    fun decodeProfile(json: String): RemoteProfile =
        compactStorageJson.decodeFromString(RemoteProfile.serializer(), json)
}
