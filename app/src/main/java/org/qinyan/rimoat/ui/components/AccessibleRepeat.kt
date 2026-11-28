package org.qinyan.rimoat.ui.components

import androidx.compose.runtime.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class AccessibleRepeat(private val start: () -> Boolean, val cancel: () -> Unit) {
    operator fun invoke(): Boolean = start()
}

/** A short, bounded burst through the existing busy-aware repeat pipeline. Never queues bursts. */
@Composable
internal fun rememberAccessibleRepeat(
    enabled: Boolean,
    action: (() -> Unit)?,
    canRepeat: () -> Boolean
): AccessibleRepeat {
    val scope = rememberCoroutineScope()
    val latestAction by rememberUpdatedState(action)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestCanRepeat by rememberUpdatedState(canRepeat)
    var job by remember { mutableStateOf<Job?>(null) }
    return remember(scope) { AccessibleRepeat(start = {
        if (!latestEnabled || latestAction == null || job?.isActive == true ||
            !latestCanRepeat()) false
        else {
            job = scope.launch {
                repeat(3) {
                    if (!latestEnabled || !latestCanRepeat()) return@launch
                    latestAction?.invoke()
                    delay(300)
                }
            }
            true
        }
    }, cancel = { job?.cancel() }) }
}
