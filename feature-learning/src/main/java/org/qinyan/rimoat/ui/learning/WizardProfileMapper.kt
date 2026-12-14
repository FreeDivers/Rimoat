package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import kotlinx.coroutines.flow.filter
import java.util.UUID

internal fun CustomRemoteWizardUiState.toLearnedProfile(resolvedName: String, rooms: List<String>): RemoteProfile {
    val learnedButtons = keyQueue
        .filter { it.status == KeyLearnStatus.LEARNED && it.capturedSignal != null }
        .mapIndexed { idx, item ->
            val sig = item.capturedSignal!!
            RemoteButton(
                id = item.id,
                label = item.label,
                builtinLabel = item.builtinLabel,
                key = item.key,
                acAction = item.acAction,
                iconName = item.iconName,
                row = idx / 3,
                col = idx % 3,
                spanCol = 1,
                signalType = SignalType.RAW,
                isLearned = true,
                frequencyHz = sig.frequencyHz,
                rawPattern = sig.patternMicros.toList()
            )
        }

    return RemoteProfile(
        id = UUID.randomUUID().toString(),
        name = resolvedName,
        room = org.qinyan.rimoat.data.resolveRoomName(room, rooms),
        brand = brand.trim(),
        brandIdx = catalogBrand?.brandIdx,
        category = category,
        applianceType = selectedApplianceType,
        useStaticAcButtons = category == DeviceCategory.AC && templateApplianceType == ApplianceType.AC,
        keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION,
        buttons = learnedButtons,
        updatedAt = System.currentTimeMillis()
    )
}
