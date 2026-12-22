package org.qinyan.rimoat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState

@androidx.annotation.VisibleForTesting
data class AddRemoteRotationState(val step: AddRemoteStep, val brandIdx: Int?)

private fun AddRemoteUiState.rotationState() = AddRemoteRotationState(
    step,
    if (isCaptureMatchedSession) captureSession?.query?.brandIdx else selectedBrand?.brandIdx
)

@androidx.annotation.VisibleForTesting
fun Flow<AddRemoteUiState>.rotationStates(): Flow<AddRemoteRotationState> =
    map { it.rotationState() }.distinctUntilChanged()

@Composable
@androidx.annotation.VisibleForTesting
fun rememberAddRemoteRotationState(uiState: StateFlow<AddRemoteUiState>): AddRemoteRotationState {
    val states = remember(uiState) { uiState.rotationStates() }
    return states.collectAsStateWithLifecycle(initialValue = uiState.value.rotationState()).value
}
