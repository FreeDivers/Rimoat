package org.qinyan.rimoat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveCanvas

/**
 * Container-level interaction guard driven solely by each NavEntry's standard [LocalLifecycleOwner].
 * Any entering, exiting, or backgrounded entry drops below RESUMED and automatically blocks pointer
 * bleed, focus retention, IME persistence, and accessibility semantics without custom CompositionLocals.
 */
@Composable
internal fun rememberNavEntryInteractionGuardDecorator(): NavEntryDecorator<NavKey> = remember {
    NavEntryDecorator { entry ->
        val resumed = isLifecycleResumed()
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var pageHasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(resumed, pageHasFocus) {
            if (!resumed && pageHasFocus) {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (LocalExpressiveCanvas.current) ExpressiveSurface.canvas
                    else MaterialTheme.colorScheme.background
                )
                .focusProperties { canFocus = resumed }
                .onFocusChanged { pageHasFocus = it.hasFocus }
                .then(if (resumed) Modifier else Modifier.clearAndSetSemantics { })
        ) {
            entry.Content()
            if (!resumed) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        }
                )
            }
        }
    }
}
