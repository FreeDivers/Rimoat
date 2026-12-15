package org.qinyan.rimoat

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.ui.learning.WizardDrafts
import org.qinyan.rimoat.widget.WidgetRuntime

internal class AppStartup(
    private val context: Context,
    private val applicationScope: CoroutineScope,
    private val shortcuts: ShortcutSync,
    private val widgets: WidgetRuntime,
    private val acSignals: AcSignalStore,
    private val transmitterManager: IrTransmitterManager,
    private val learnerManager: IrLearnerManager
) {
    fun start() {
        shortcuts.start()
        widgets.start()
        val filesDir = context.filesDir
        applicationScope.launch { WizardDrafts.pruneExpired(filesDir) }
        applicationScope.launch {
            runCatching { File(filesDir, "pairing-progress.json").delete() }
            try {
                acSignals.compactExistingCache()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { android.util.Log.w("RimoatCatalog", "Cache compaction deferred", e) }
        }
    }

    fun refreshWidgets() {
        applicationScope.launch { widgets.configurationChanged() }
    }

    fun onConfigurationChanged() {
        shortcuts.refresh()
        refreshWidgets()
    }

    fun onResume(justCreatedProcess: Boolean) {
        refreshWidgets()
        if (!justCreatedProcess) {
            applicationScope.launch {
                transmitterManager.refreshHardware(fromForegroundResume = true)
                learnerManager.scanUsbDevices()
            }
            shortcuts.refresh()
        }
    }
}
