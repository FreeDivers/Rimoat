package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.hardware.IrSignal
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
enum class WizardStep {
    SETUP,
    LEARNING,
    REVIEW
}

@Serializable
enum class KeyLearnStatus {
    PENDING,
    LEARNING,
    CAPTURED,
    LEARNED,
    SKIPPED
}

@Serializable
data class WizardKeyItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val iconName: String? = null,
    val status: KeyLearnStatus = KeyLearnStatus.PENDING,
    val capturedSignal: IrSignal.Raw? = null,
    val pulseCount: Int = 0,
    val durationMs: Double = 0.0,
    val builtinLabel: String? = null,
    val key: ButtonKey? = null,
    val acAction: AcAction? = null
) {
    val needsRerecord: Boolean
        get() = capturedSignal?.isDemo == true &&
            (status == KeyLearnStatus.CAPTURED || status == KeyLearnStatus.LEARNED)
}

@Serializable
data class CustomRemoteWizardUiState(
    val step: WizardStep = WizardStep.SETUP,
    val remoteName: String = "",
    val room: String = "",
    val brand: String = "",
    val catalogBrand: org.qinyan.rimoat.data.db.IrBrand? = null,
    val initialBrand: String = "",
    val initialCatalogBrandIdx: Int? = null,
    val category: DeviceCategory = DeviceCategory.CUSTOM,
    val keyQueue: List<WizardKeyItem> = emptyList(),
    val currentIndex: Int = 0,
    val isTestingTransmit: Boolean = false,
    @kotlinx.serialization.Transient val errorMessage: UiText? = null,
    @kotlinx.serialization.Transient val learningNotice: UiText? = null,
    val isSaving: Boolean = false,
    val isRestoring: Boolean = false,
    val applianceType: ApplianceType? = null,
    val templateApplianceType: ApplianceType? = null,
    val keySchemaVersion: Int = 0,
    @kotlinx.serialization.Transient val pendingApplianceType: ApplianceType? = null
) {
    val selectedApplianceType: ApplianceType
        get() = applianceType ?: ApplianceType.fromCategory(category)

    val currentKey: WizardKeyItem?
        get() = keyQueue.getOrNull(currentIndex)

    val learnedCount: Int
        get() = keyQueue.count { it.status == KeyLearnStatus.LEARNED && it.capturedSignal != null }

    val canFinishEarly: Boolean
        get() = learnedCount >= 1

    val firstKeyToRerecord: Int
        get() = keyQueue.indexOfFirst { it.needsRerecord }

    val hasLearningProgress: Boolean
        get() = keyQueue.any {
            it.capturedSignal != null ||
                it.status != KeyLearnStatus.PENDING ||
                it.builtinLabel == null ||
                it.id.startsWith("custom_")
        }

    private val hasBrandProgress: Boolean
        get() = brand.trim() != initialBrand.trim() || catalogBrand?.brandIdx != initialCatalogBrandIdx

    val hasDraftProgress: Boolean
        get() = step != WizardStep.SETUP ||
            remoteName.isNotBlank() ||
            room.isNotBlank() ||
            hasBrandProgress ||
            hasLearningProgress
}
