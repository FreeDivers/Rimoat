package org.qinyan.rimoat.widget

import android.app.Application
import android.app.LocaleManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 35], qualifiers = "en-rUS", application = Application::class,
    shadows = [PickerMetadataShadow::class])
class WidgetPickerLanguageTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val manager get() = AppWidgetManager.getInstance(app)
    private val shadow get() = Shadow.extract<PickerMetadataShadow>(manager)

    @Before
    fun installProviders() { shadow.installProviders() }

    private fun select(tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            app.getSharedPreferences("rimoat_language", Context.MODE_PRIVATE)
                .edit().putString("language_tag", tag).commit()
        }
        WidgetPickerPreviews.synchronize(app)
    }

    private fun visible() = manager.installedProviders.filter {
        it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0
    }

    private fun assertPrimaryThreeVisible() {
        val expected = WidgetPickerPreviews.primaryEntries.map { ComponentName(app, it.receiver) }.toSet()
        assertEquals(expected, visible().map { it.provider }.toSet())
        assertEquals(3, visible().size)
        visible().forEach { actual ->
            val info = shadow.readInfo(actual.provider, AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)
            assertEquals(info.label, actual.label)
            assertEquals(info.previewImage, actual.previewImage)
            assertEquals(info.previewLayout, actual.previewLayout)
            assertTrue(actual.previewImage != 0 && actual.previewLayout != 0)
        }
    }

    @Test
    fun languageChangesAlwaysExposeOnlyTheThreeStandardProvidersAndDisableUnboundLegacyReceivers() {
        listOf("en", "ja", "zh-CN", "zh-Hant", "en", "ja", "").forEach { tag ->
            select(tag)
            assertPrimaryThreeVisible()
        }
        // Unbound legacy receivers are disabled so third-party launchers ignoring HIDE_FROM_PICKER show only 3 entries.
        val pm = app.packageManager
        WidgetPickerPreviews.legacyEntries.forEach { entry ->
            val component = ComponentName(app, entry.receiver)
            assertEquals(
                "Unbound legacy receiver ${entry.receiver.simpleName} must be disabled",
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                pm.getComponentEnabledSetting(component)
            )
        }
        WidgetPickerPreviews.primaryEntries.forEach { entry ->
            val component = ComponentName(app, entry.receiver)
            assertNotEquals(
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                pm.getComponentEnabledSetting(component)
            )
        }
        assertEquals(3, manager.installedProviders.size)
    }

    @Test
    fun boundLegacyReceiverStaysActiveForExistingDesktopWidgetsAndDisablesAfterLastRemoval() {
        val legacyComponent = ComponentName(app, HansSingleRemoteWidgetReceiver::class.java)
        shadow.bindAppWidgetId(17, legacyComponent)

        // Simulate upgrade state where the legacy receiver was previously visible and standard providers were hidden.
        manager.installedProviders.forEach { info ->
            if (info.provider == legacyComponent) {
                info.widgetFeatures = info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER.inv()
            } else if (!WidgetPickerPreviews.isLegacy(info.provider)) {
                info.widgetFeatures = info.widgetFeatures or AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER
            }
        }

        WidgetPickerPreviews.synchronize(app)

        assertPrimaryThreeVisible()
        assertEquals(legacyComponent, manager.getAppWidgetInfo(17).provider)
        assertEquals(WidgetKind.SINGLE, WidgetPickerPreviews.kind(legacyComponent))
        assertNotEquals(
            "Bound legacy receiver must stay enabled so existing widget #17 continues receiving updates",
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            app.packageManager.getComponentEnabledSetting(legacyComponent)
        )
        val boundLegacyInfo = manager.installedProviders.first { it.provider == legacyComponent }
        assertTrue(
            "Bound legacy receiver stays hidden from the picker",
            boundLegacyInfo.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0
        )

        // Other 11 unbound legacy receivers are disabled.
        val disabledLegacyCount = WidgetPickerPreviews.legacyEntries.count { entry ->
            app.packageManager.getComponentEnabledSetting(ComponentName(app, entry.receiver)) ==
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        assertEquals(11, disabledLegacyCount)

        // Once the user deletes the last bound instance of that legacy receiver, onDisabled cleans it up.
        val unboundComponent = ComponentName(app, JaDeviceStatusWidgetReceiver::class.java)
        app.packageManager.setComponentEnabledSetting(
            unboundComponent,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP
        )
        JaDeviceStatusWidgetReceiver().onDisabled(app)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            app.packageManager.getComponentEnabledSetting(unboundComponent)
        )
    }

    @Test
    fun publishingFailureKeepsExistingEntriesAndNextSynchronizationRecovers() {
        val primaryHidden = ComponentName(app, RemotePanelWidgetReceiver::class.java)
        val legacyVisible = ComponentName(app, JaRemotePanelWidgetReceiver::class.java)
        manager.installedProviders.forEach { info ->
            if (info.provider == primaryHidden) {
                info.widgetFeatures = info.widgetFeatures or AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER
            }
            if (info.provider == legacyVisible) {
                info.widgetFeatures = info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER.inv()
            }
        }
        shadow.failComponent = primaryHidden

        WidgetPickerPreviews.synchronize(app)
        assertTrue("Legacy provider stays untouched until all primary providers are ready",
            visible().any { it.provider == legacyVisible })

        shadow.failComponent = null
        WidgetPickerPreviews.synchronize(app)
        assertPrimaryThreeVisible()
        assertFalse(visible().any { it.provider == legacyVisible })
    }

    @Test
    fun allHiddenProvidersRecoverToThreeStandardPickerEntries() {
        manager.installedProviders.forEach {
            it.widgetFeatures = it.widgetFeatures or AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER
        }
        shadow.omitHiddenProviders = true
        select("zh-CN")
        assertPrimaryThreeVisible()
        assertTrue(shadow.visibleCounts.last() == 3)
    }

    @Test
    fun standardPreviewDrawablesResolveForAllFourLocalesAndNightModes() {
        val drawables = listOf(
            org.qinyan.rimoat.widgets.R.drawable.widget_preview_single,
            org.qinyan.rimoat.widgets.R.drawable.widget_preview_panel,
            org.qinyan.rimoat.widgets.R.drawable.widget_preview_status
        )
        for (tag in listOf("en", "ja", "zh-CN", "zh-Hant")) {
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                val config = Configuration(app.resources.configuration).apply {
                    setLocales(LocaleList.forLanguageTags(tag))
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                }
                val localized = app.createConfigurationContext(config)
                drawables.forEach { resId ->
                    val drawable = localized.getDrawable(resId)
                    assertTrue("Missing preview drawable for $tag night=$night", drawable != null)
                }
            }
        }
    }
}
