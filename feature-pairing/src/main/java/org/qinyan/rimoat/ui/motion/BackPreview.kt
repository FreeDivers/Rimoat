package org.qinyan.rimoat.ui.motion

import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.CaptureMatchState

/** Pure snapshots: creating a preview must never cancel a job or edit a learned signal. */
@androidx.annotation.VisibleForTesting
fun AddRemoteUiState.backPreview(): AddRemoteUiState? {
    if (isSaving || isSendingTest || isAutoSweeping || captureMatchState != CaptureMatchState.Idle) return null
    val previous = when (step) {
        AddRemoteStep.CATEGORY -> return null
        AddRemoteStep.BRAND -> AddRemoteStep.CATEGORY
        AddRemoteStep.WIZARD -> when {
            isCaptureMatchedSession && captureMatchReturnStep != null -> captureMatchReturnStep
            lockedBrand != null -> if (categories.size <= 1) return null else AddRemoteStep.CATEGORY
            else -> AddRemoteStep.BRAND
        }
        AddRemoteStep.CONFIRM -> AddRemoteStep.WIZARD
    }
    return copy(step = previous, isLoading = false, error = null)
}
