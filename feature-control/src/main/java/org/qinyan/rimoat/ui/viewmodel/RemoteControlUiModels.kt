package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.StaticButtonSignalPayload
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.UiText

typealias AcMode = org.qinyan.rimoat.data.AcMode
typealias AcFanSpeed = org.qinyan.rimoat.data.AcFanSpeed
typealias AcControlState = org.qinyan.rimoat.data.AcSettings

enum class MatchReverifyPhase {
    IDLE,
    SENDING,
    AWAITING_CONFIRMATION,
    DEMO_BLOCKED,
    SEND_FAILED,
    SAVING
}

data class MatchReverifyUiState(
    val buttonId: String? = null,
    val phase: MatchReverifyPhase = MatchReverifyPhase.IDLE,
    val notice: UiText? = null
)

enum class ButtonRepairSourceKind {
    ORIGINAL,
    CATALOG_CANDIDATE,
    LEARNED_CAPTURE
}

enum class ButtonRepairTrialPhase {
    IDLE,
    SENDING,
    AWAITING_CONFIRMATION,
    DEMO_BLOCKED,
    SEND_FAILED,
    SAVING,
    CONFLICT,
    SAVE_FAILED
}

data class ButtonRepairOption(
    val optionId: String,
    val sourceKind: ButtonRepairSourceKind,
    val signalPayload: StaticButtonSignalPayload,
    val supportingRemoteCount: Int = 0,
    val sampleModelName: String? = null,
    val sourceRemoteIds: List<String> = emptyList(),
    val candidateIndex: Int = 0
)

data class ButtonRepairUiState(
    val isOpen: Boolean = false,
    val buttonId: String? = null,
    val originalButtonSnapshot: RemoteButton? = null,
    val isLoadingCandidates: Boolean = false,
    val catalogLookupStatus: CatalogButtonRepairLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
    val catalogLoadError: UiText? = null,
    val originalOption: ButtonRepairOption? = null,
    val catalogOptions: List<ButtonRepairOption> = emptyList(),
    val learnedOption: ButtonRepairOption? = null,
    val selectedOptionId: String? = null,
    val trialPhase: ButtonRepairTrialPhase = ButtonRepairTrialPhase.IDLE,
    val confirmedRealTrialOptionId: String? = null,
    val notice: UiText? = null,
    val conflictKind: ButtonRepairConflictKind? = null,
    val isLearningCaptureOpen: Boolean = false,
    val canPickTemporaryBrand: Boolean = false,
    val isBrandPickerOpen: Boolean = false,
    val availableCategories: List<IrCategory> = emptyList(),
    val selectedLookupCategory: IrCategory? = null,
    val availableBrands: List<IrBrand> = emptyList(),
    val isLoadingBrands: Boolean = false,
    val brandSearchQuery: String = "",
    val temporaryBrand: IrBrand? = null,
    val temporaryFunctionKey: ButtonKey? = null,
    val brandPickerError: UiText? = null
) {
    val allOptions: List<ButtonRepairOption>
        get() = listOfNotNull(originalOption) + catalogOptions + listOfNotNull(learnedOption)

    val selectedOption: ButtonRepairOption?
        get() = allOptions.firstOrNull { it.optionId == selectedOptionId }

    val isBusy: Boolean
        get() = trialPhase == ButtonRepairTrialPhase.SENDING || trialPhase == ButtonRepairTrialPhase.SAVING

    val canConfirmSave: Boolean
        get() = isOpen &&
            (trialPhase == ButtonRepairTrialPhase.AWAITING_CONFIRMATION ||
                trialPhase == ButtonRepairTrialPhase.SAVE_FAILED) &&
            confirmedRealTrialOptionId != null &&
            confirmedRealTrialOptionId == selectedOptionId &&
            selectedOption != null &&
            originalButtonSnapshot != null
}

fun hasPhysicalIrReceiver(learnerType: LearnerType, isAvailable: Boolean): Boolean =
    isAvailable && learnerType in setOf(
        LearnerType.USB_TIQIAA,
        LearnerType.USB_ELKSMART,
        LearnerType.HUAWEI_OEM
    )
