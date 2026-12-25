package org.qinyan.rimoat.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import kotlinx.coroutines.launch
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf

class SingleRemoteWidgetReceiver : RemoteAppWidgetReceiver() { override val glanceAppWidget = SingleRemoteWidget() }
class RemotePanelWidgetReceiver : RemoteAppWidgetReceiver() { override val glanceAppWidget = RemotePanelWidget() }
class DeviceStatusWidgetReceiver : RemoteAppWidgetReceiver() { override val glanceAppWidget = DeviceStatusWidget() }

abstract class RemoteAppWidgetReceiver : GlanceAppWidgetReceiver() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: android.appwidget.AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        runCatching { context.applicationContext.widgetEntry.widgets.refreshEvaluationTime() }
        super.onUpdate(context, appWidgetManager, appWidgetIds)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<RestoreWidgetsWorker>()
            .setInputData(workDataOf("old" to oldWidgetIds, "new" to newWidgetIds)).build())
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetPickerPreviews.onReceiverDisabled(context, this::class.java)
    }
}

/** Only restores instance metadata. Never schedules or retries an IR command. */
class RestoreWidgetsWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val widgets = applicationContext.widgetEntry.widgets
        return try {
            val oldIds = inputData.getIntArray("old") ?: return Result.failure()
            val newIds = inputData.getIntArray("new") ?: return Result.failure()
            widgets.store.remap(oldIds, newIds, id.toString())
            val manager = safeAppWidgetManager(applicationContext)
            if (manager != null) {
                for (widgetId in newIds) {
                    manager.safeCall("updateAppWidgetOptions($widgetId)") {
                        it.updateAppWidgetOptions(widgetId, android.os.Bundle().apply {
                            putBoolean(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true)
                        })
                    }
                }
            }
            widgets.updateAll()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.e("RimoatWidget", "Restore configuration failed", e)
            Result.failure()
        }
    }
}
