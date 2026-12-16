package org.qinyan.rimoat.ui.learning

import java.util.UUID
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.i18n.AppStrings

@androidx.annotation.VisibleForTesting
fun CustomRemoteWizardUiState.toLearnedProfile(
    resolvedName: String,
    rooms: List<String>,
    resolvePresetLabel: (WizardKeyPreset) -> String = { preset -> AppStrings.get(preset.labelRes) }
): RemoteProfile {
    val learnedItems = keyQueue.filter { it.status == KeyLearnStatus.LEARNED && it.capturedSignal != null }
    val learnedButtons = learnedItems.mapIndexed { idx, item ->
        val sig = item.capturedSignal!!
        val label = item.preset?.let(resolvePresetLabel) ?: item.label
        val base = RemoteButton(
            id = item.id,
            label = label,
            builtinLabel = item.builtinLabel,
            key = item.key,
            acAction = item.acAction,
            iconName = item.iconName,
            row = idx / 3,
            col = idx % 3,
            spanCol = 1
        )
        val alt = item.alternateSignal
        when {
            alt != null -> IrSignalSanitizer.DualCaptureResult(
                primarySignal = sig,
                alternateSignal = alt
            ).applyTo(base)
            else -> applySanitizedLearnedSignal(base, sig)
        }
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
