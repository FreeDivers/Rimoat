package org.qinyan.rimoat.ui.learning

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable

/** A restored or previously visited capture is not a new reception. */
@Composable
@androidx.annotation.VisibleForTesting
fun CapturedSignalFeedback(key: WizardKeyItem?, active: Boolean = true, onCaptured: () -> Unit) {
    val token = key?.takeIf { it.status == KeyLearnStatus.CAPTURED }?.let {
        it.capturedSignal?.let { signal -> "${it.id}:${signal.hashCode()}" }
    }
    var delivered by rememberSaveable { mutableStateOf(listOfNotNull(token)) }
    val notify by rememberUpdatedState(onCaptured)
    LaunchedEffect(token, active) {
        if (active && token != null && token !in delivered) {
            delivered = delivered + token
            notify()
        }
    }
}
