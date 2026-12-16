package org.qinyan.rimoat.ui.learning

import java.util.UUID
import kotlinx.serialization.Serializable
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.UiText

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

sealed interface AcQuickMatchPhase {
    data object Prompt : AcQuickMatchPhase
    data object Listening : AcQuickMatchPhase
    data object Matching : AcQuickMatchPhase
    data class Matched(
        val capturedSignal: IrSignal.Raw,
        val candidates: List<IrSignalMatchCandidate>,
        val selectedIndex: Int = 0,
        val isTesting: Boolean = false,
        val isAdopting: Boolean = false,
        val feedbackMessage: UiText? = null,
        val feedbackIsError: Boolean = false
    ) : AcQuickMatchPhase {
        val selectedCandidate: IrSignalMatchCandidate?
            get() = candidates.getOrNull(selectedIndex) ?: candidates.firstOrNull()
    }

    data class NoMatch(
        val capturedSignal: IrSignal.Raw? = null,
        val errorMessage: UiText? = null
    ) : AcQuickMatchPhase
}

data class AcQuickMatchState(
    val phase: AcQuickMatchPhase = AcQuickMatchPhase.Prompt,
    val triggeredFromSetup: Boolean = true
)

data class CatalogFallbackState(
    val brand: IrBrand,
    val models: List<IrRemoteModel> = emptyList(),
    val selectedIndex: Int = 0,
    val isLoading: Boolean = true,
    val isTesting: Boolean = false,
    val isAdopting: Boolean = false,
    val feedbackMessage: UiText? = null,
    val feedbackIsError: Boolean = false
) {
    val selectedModel: IrRemoteModel?
        get() = models.getOrNull(selectedIndex) ?: models.firstOrNull()
}

@Serializable
data class WizardKeyItem(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val iconName: String? = null,
    val status: KeyLearnStatus = KeyLearnStatus.PENDING,
    val capturedSignal: IrSignal.Raw? = null,
    val alternateSignal: IrSignal.Raw? = null,
    val detectedToggleProtocol: String? = null,
    val pulseCount: Int = 0,
    val durationMs: Double = 0.0,
    val builtinLabel: String? = null,
    val key: ButtonKey? = null,
    val acAction: AcAction? = null,
    val preset: WizardKeyPreset? = null
) {
    val needsRerecord: Boolean
        get() = capturedSignal?.isDemo == true &&
            (status == KeyLearnStatus.CAPTURED || status == KeyLearnStatus.LEARNED)

    val isDefaultTemplateKey: Boolean
        get() = builtinLabel != null || preset != null
}

@Serializable
data class CustomRemoteWizardUiState(
    val step: WizardStep = WizardStep.SETUP,
    val remoteName: String = "",
    val room: String = "",
    val brand: String = "",
    val catalogBrand: IrBrand? = null,
    val initialBrand: String = "",
    val initialCatalogBrandIdx: Int? = null,
    val category: DeviceCategory = DeviceCategory.CUSTOM,
    val keyQueue: List<WizardKeyItem> = emptyList(),
    val currentIndex: Int = 0,
    val continuousCapture: Boolean = false,
    val isTestingTransmit: Boolean = false,
    @kotlinx.serialization.Transient val errorMessage: UiText? = null,
    @kotlinx.serialization.Transient val learningNotice: UiText? = null,
    val isSaving: Boolean = false,
    val isRestoring: Boolean = false,
    val applianceType: ApplianceType? = null,
    val templateApplianceType: ApplianceType? = null,
    val keySchemaVersion: Int = 0,
    @kotlinx.serialization.Transient val pendingApplianceType: ApplianceType? = null,
    @kotlinx.serialization.Transient val acQuickMatch: AcQuickMatchState? = null,
    @kotlinx.serialization.Transient val catalogFallback: CatalogFallbackState? = null
) {
    val selectedApplianceType: ApplianceType
        get() = applianceType ?: ApplianceType.fromCategory(category)

    val currentKey: WizardKeyItem?
        get() = keyQueue.getOrNull(currentIndex)

    val learnedCount: Int
        get() = keyQueue.count { it.status == KeyLearnStatus.LEARNED && it.capturedSignal != null }

    val realLearnedCount: Int
        get() = keyQueue.count {
            it.status == KeyLearnStatus.LEARNED && it.capturedSignal != null && !it.capturedSignal.isDemo
        }

    val saveableRealKeyCount: Int
        get() = keyQueue.count {
            it.capturedSignal != null && !it.capturedSignal.isDemo &&
                (it.status == KeyLearnStatus.LEARNED || it.status == KeyLearnStatus.CAPTURED)
        }

    val hasRealLearnedKeys: Boolean
        get() = realLearnedCount >= 1

    val hasUnlearnedKeys: Boolean
        get() = keyQueue.any { it.status != KeyLearnStatus.LEARNED }

    val canFinishEarly: Boolean
        get() = learnedCount >= 1

    val firstKeyToRerecord: Int
        get() = keyQueue.indexOfFirst { it.needsRerecord }

    /** Index of the next unlearned key after [currentIndex], or -1 if none remain ahead. */
    val nextPendingIndex: Int
        get() {
            val ahead = ((currentIndex + 1) until keyQueue.size)
                .firstOrNull { keyQueue[it].status == KeyLearnStatus.PENDING }
            if (ahead != null) return ahead
            return (0 until currentIndex.coerceAtMost(keyQueue.size))
                .firstOrNull { keyQueue[it].status == KeyLearnStatus.PENDING }
                ?: -1
        }

    val hasLearningProgress: Boolean
        get() = keyQueue.any {
            it.capturedSignal != null ||
                it.status != KeyLearnStatus.PENDING ||
                !it.isDefaultTemplateKey ||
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
