package org.qinyan.rimoat.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidget

/**
 * Exposes only the three standard widget providers in the launcher picker while retaining
 * legacy locale-specific receivers for already-placed desktop instances across upgrades.
 */
object WidgetPickerPreviews {
    data class Entry(
        val kind: WidgetKind,
        val receiver: Class<out RemoteAppWidgetReceiver>,
        val widget: GlanceAppWidget,
        val legacy: Boolean = false
    )

    val primaryEntries = listOf(
        Entry(WidgetKind.SINGLE, SingleRemoteWidgetReceiver::class.java, SingleRemoteWidget(), legacy = false),
        Entry(WidgetKind.PANEL, RemotePanelWidgetReceiver::class.java, RemotePanelWidget(), legacy = false),
        Entry(WidgetKind.STATUS, DeviceStatusWidgetReceiver::class.java, DeviceStatusWidget(), legacy = false),
    )

    val legacyEntries = listOf(
        Entry(WidgetKind.SINGLE, EnSingleRemoteWidgetReceiver::class.java, EnSingleRemoteWidget(), legacy = true),
        Entry(WidgetKind.PANEL, EnRemotePanelWidgetReceiver::class.java, EnRemotePanelWidget(), legacy = true),
        Entry(WidgetKind.STATUS, EnDeviceStatusWidgetReceiver::class.java, EnDeviceStatusWidget(), legacy = true),
        Entry(WidgetKind.SINGLE, JaSingleRemoteWidgetReceiver::class.java, JaSingleRemoteWidget(), legacy = true),
        Entry(WidgetKind.PANEL, JaRemotePanelWidgetReceiver::class.java, JaRemotePanelWidget(), legacy = true),
        Entry(WidgetKind.STATUS, JaDeviceStatusWidgetReceiver::class.java, JaDeviceStatusWidget(), legacy = true),
        Entry(WidgetKind.SINGLE, HansSingleRemoteWidgetReceiver::class.java, HansSingleRemoteWidget(), legacy = true),
        Entry(WidgetKind.PANEL, HansRemotePanelWidgetReceiver::class.java, HansRemotePanelWidget(), legacy = true),
        Entry(WidgetKind.STATUS, HansDeviceStatusWidgetReceiver::class.java, HansDeviceStatusWidget(), legacy = true),
        Entry(WidgetKind.SINGLE, HantSingleRemoteWidgetReceiver::class.java, HantSingleRemoteWidget(), legacy = true),
        Entry(WidgetKind.PANEL, HantRemotePanelWidgetReceiver::class.java, HantRemotePanelWidget(), legacy = true),
        Entry(WidgetKind.STATUS, HantDeviceStatusWidgetReceiver::class.java, HantDeviceStatusWidget(), legacy = true),
    )

    val entries = primaryEntries + legacyEntries

    fun kind(component: ComponentName?): WidgetKind? = entries.firstOrNull {
        it.receiver.name == component?.className
    }?.kind

    fun isLegacy(receiver: Class<out RemoteAppWidgetReceiver>): Boolean =
        legacyEntries.any { it.receiver == receiver }

    fun isLegacy(component: ComponentName?): Boolean =
        legacyEntries.any { it.receiver.name == component?.className }

    /**
     * Ensures the three standard providers use their default visible localized metadata, keeps
     * any legacy receiver with active desktop instances enabled (hidden from picker), and
     * disables unbound legacy receivers so third-party launchers never list duplicate entries.
     */
    @Synchronized
    fun synchronize(context: Context) {
        if (Build.VERSION.SDK_INT < 28) return
        val manager = safeAppWidgetManager(context) ?: return
        val packageManager = context.packageManager
        try {
            val initialProviders = manager.installedProviders.associateBy { it.provider }
            for (entry in primaryEntries) {
                val component = ComponentName(context, entry.receiver)
                val current = initialProviders[component]
                if (current == null || current.isHiddenFromPicker()) {
                    manager.updateAppWidgetProviderInfo(component, null)
                }
            }
            val updatedProviders = manager.installedProviders.associateBy { it.provider }
            val primaryReady = primaryEntries.all { entry ->
                val current = updatedProviders[ComponentName(context, entry.receiver)]
                current != null && !current.isHiddenFromPicker()
            }
            if (!primaryReady) return

            for (entry in legacyEntries) {
                val component = ComponentName(context, entry.receiver)
                val current = updatedProviders[component]
                if (current != null && !current.isHiddenFromPicker()) {
                    manager.updateAppWidgetProviderInfo(component, null)
                }
                disableLegacyIfUnbound(manager, packageManager, component)
            }
        } catch (error: RuntimeException) {
            Log.w("RimoatWidget", "Picker synchronization deferred", error)
        }
    }

    /** Disables a legacy receiver after its last desktop instance is removed by the user. */
    @Synchronized
    fun onReceiverDisabled(context: Context, receiver: Class<out RemoteAppWidgetReceiver>) {
        if (Build.VERSION.SDK_INT < 28 || !isLegacy(receiver)) return
        try {
            val manager = safeAppWidgetManager(context) ?: return
            disableLegacyIfUnbound(manager, context.packageManager, ComponentName(context, receiver))
        } catch (error: RuntimeException) {
            Log.w("RimoatWidget", "Legacy receiver cleanup deferred", error)
        }
    }

    private fun disableLegacyIfUnbound(
        manager: AppWidgetManager,
        packageManager: PackageManager,
        component: ComponentName
    ) {
        val boundIds = manager.safeCall("getAppWidgetIds(${component.shortClassName})") {
            it.getAppWidgetIds(component)
        } ?: return
        if (boundIds.isNotEmpty()) return
        if (packageManager.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
            packageManager.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    private fun AppWidgetProviderInfo.isHiddenFromPicker(): Boolean =
        widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0
}

@androidx.annotation.VisibleForTesting
fun safeAppWidgetManager(context: Context): AppWidgetManager? =
    try {
        AppWidgetManager.getInstance(context)
    } catch (error: RuntimeException) {
        Log.w("RimoatWidget", "AppWidgetManager unavailable", error)
        null
    }

internal inline fun <T> AppWidgetManager.safeCall(operation: String, block: (AppWidgetManager) -> T): T? =
    try {
        block(this)
    } catch (error: RuntimeException) {
        Log.w("RimoatWidget", "AppWidgetManager $operation failed", error)
        null
    }
