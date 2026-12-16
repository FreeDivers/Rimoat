package org.qinyan.rimoat.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.PackageManager
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAppWidgetManager
import org.xmlpull.v1.XmlPullParser

/** Robolectric does not implement provider metadata updates. Parse the real manifest and XML. */
@Implements(AppWidgetManager::class)
class PickerMetadataShadow : ShadowAppWidgetManager() {
    val updates = mutableListOf<ComponentName>()
    val visibleCounts = mutableListOf<Int>()
    var failComponent: ComponentName? = null
    var omitHiddenProviders = false

    private val app get() = RuntimeEnvironment.getApplication()

    fun installProviders() {
        WidgetPickerPreviews.entries.forEach { entry ->
            addInstalledProvider(readInfo(ComponentName(app, entry.receiver), AppWidgetManager.META_DATA_APPWIDGET_PROVIDER))
        }
    }

    fun readInfo(component: ComponentName, key: String): AppWidgetProviderInfo {
        val receiver = app.packageManager.getReceiverInfo(component, PackageManager.GET_META_DATA)
        val resource = receiver.metaData.getInt(key)
        check(resource != 0) { "Missing provider metadata $key for $component" }
        return app.resources.getXml(resource).use { parser ->
            while (parser.eventType != XmlPullParser.START_TAG) parser.next()
            val namespace = "http://schemas.android.com/apk/res/android"
            AppWidgetProviderInfo().apply {
                provider = component
                label = receiver.loadLabel(app.packageManager).toString()
                widgetFeatures = parser.getAttributeIntValue(namespace, "widgetFeatures", 0)
                previewImage = parser.getAttributeResourceValue(namespace, "previewImage", 0)
                previewLayout = parser.getAttributeResourceValue(namespace, "previewLayout", 0)
            }
        }
    }

    @Implementation
    override fun getInstalledProviders(): List<AppWidgetProviderInfo> = super.getInstalledProviders().filter {
        val enabledState = app.packageManager.getComponentEnabledSetting(it.provider)
        val enabled = enabledState != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        enabled && (!omitHiddenProviders || it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0)
    }

    @Implementation(minSdk = 28)
    protected fun updateAppWidgetProviderInfo(component: ComponentName, metadataKey: String?) {
        if (component == failComponent) throw IllegalArgumentException("Provider metadata temporarily unavailable")
        val current = super.getInstalledProviders().first { it.provider == component }
        val replacement = readInfo(component, metadataKey ?: AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)
        current.widgetFeatures = replacement.widgetFeatures
        current.previewImage = replacement.previewImage
        current.previewLayout = replacement.previewLayout
        updates += component
        visibleCounts += super.getInstalledProviders().count {
            it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0
        }
    }
}
