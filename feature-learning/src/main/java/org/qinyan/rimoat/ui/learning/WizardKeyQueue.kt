package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText

@androidx.annotation.VisibleForTesting
fun CustomRemoteWizardUiState.withApplianceType(
    type: ApplianceType,
    keepLearnedKeys: Boolean
): CustomRemoteWizardUiState {
    val retained = if (keepLearnedKeys) keyQueue.filter { item ->
        item.capturedSignal != null || !item.isDefaultTemplateKey || item.id.startsWith("custom_")
    } else emptyList()
    val defaults = WizardKeyTemplates.generateDefaultQueue(type)
    val queue = retained + defaults.filter { item ->
        retained.none { existing ->
            when {
                item.preset != null -> existing.preset == item.preset
                item.acAction != null -> existing.acAction == item.acAction
                else -> existing.key == item.key && existing.acAction == null
            }
        }
    }
    if (queue.size > 256) return copy(errorMessage = UiText.Resource(R.string.screen_key_limits))
    return copy(
        category = type.category,
        applianceType = type,
        templateApplianceType = if (retained.isEmpty()) type else templateApplianceType.takeIf { origin -> origin == type },
        keySchemaVersion = 1,
        pendingApplianceType = null,
        acQuickMatch = null,
        currentIndex = queue.indexOfFirst { item -> item.id == currentKey?.id }.coerceAtLeast(0),
        keyQueue = queue,
        errorMessage = null
    )
}
