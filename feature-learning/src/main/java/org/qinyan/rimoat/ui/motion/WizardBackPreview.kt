package org.qinyan.rimoat.ui.motion

import org.qinyan.rimoat.ui.learning.CustomRemoteWizardUiState
import org.qinyan.rimoat.ui.learning.WizardStep

@get:androidx.annotation.VisibleForTesting
val CustomRemoteWizardUiState.motionKey: String
    get() = step.name

@get:androidx.annotation.VisibleForTesting
val CustomRemoteWizardUiState.motionOrder: Int
    get() = when (step) {
        WizardStep.SETUP -> -1
        WizardStep.LEARNING -> currentIndex
        WizardStep.REVIEW -> keyQueue.size + 1
    }

@androidx.annotation.VisibleForTesting
fun CustomRemoteWizardUiState.backPreview(): CustomRemoteWizardUiState? {
    if (isSaving || isRestoring) return null
    return when (step) {
        WizardStep.SETUP -> null
        WizardStep.REVIEW -> copy(step = WizardStep.LEARNING, isTestingTransmit = false)
        WizardStep.LEARNING -> copy(step = WizardStep.SETUP, isTestingTransmit = false)
    }
}
