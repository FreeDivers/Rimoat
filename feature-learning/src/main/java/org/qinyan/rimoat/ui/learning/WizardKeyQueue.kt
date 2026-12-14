package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.data.ApplianceType
import kotlinx.coroutines.flow.filter

internal fun CustomRemoteWizardUiState.withApplianceType(
    type: ApplianceType,
    keepLearnedKeys: Boolean
): CustomRemoteWizardUiState {
    val retained = if (keepLearnedKeys) keyQueue.filter { item ->
        item.capturedSignal != null || item.builtinLabel == null || item.id.startsWith("custom_")
    } else emptyList()
    val defaults = WizardKeyTemplates.generateDefaultQueue(type)
    val queue = retained + defaults.filter { item ->
        retained.none { existing ->
            if (item.acAction != null) existing.acAction == item.acAction
            else existing.key == item.key && existing.acAction == null
        }
    }
    if (queue.size > 256) return copy(errorMessage = UiText.Resource(R.string.screen_key_limits))
    return copy(
        category = type.category,
        applianceType = type,
        templateApplianceType = if (retained.isEmpty()) type else templateApplianceType.takeIf { origin -> origin == type },
        keySchemaVersion = 1,
        pendingApplianceType = null,
        currentIndex = queue.indexOfFirst { item -> item.id == currentKey?.id }.coerceAtLeast(0),
        keyQueue = queue,
        errorMessage = null
    )
}
