package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.ui.screens.brandMonogram
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import android.content.res.Configuration
import java.util.Locale
import org.qinyan.rimoat.ui.screens.displayName
import org.qinyan.rimoat.ui.screens.catalogPrefersEnglish
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.localizedBrand

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BrandMonogramTest {
    @Test fun catalogLabelsShareOneLocaleResolverAndStableOtherIdentity() {
        val app = RuntimeEnvironment.getApplication()
        val brand = IrBrand(59, "示例", "Example", "example", 1)
        for (tag in listOf("en", "zh-CN", "zh-Hant", "ja")) {
            val context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            })
            val preferEnglish = !tag.startsWith("zh")
            assertEquals(preferEnglish, catalogPrefersEnglish(context))
            val otherLabel = context.getString(R.string.screen_other_brand)
            val expected = if (preferEnglish) "Example" else "示例"
            assertEquals(expected, brand.displayName(context))
            assertEquals(expected, brand.displayText.resolve(context))
            assertEquals(expected, brand.displayName(preferEnglish, otherLabel))
            for (id in listOf(0, 1745)) {
                val other = brand.copy(brandIdx = id, nameCn = "Unspecified", nameEn = "Unspecified")
                assertTrue(other.isOther)
                assertEquals(otherLabel, other.displayName(context))
                assertEquals(otherLabel, other.displayName(preferEnglish, otherLabel))
            }
            val remote = org.qinyan.rimoat.data.RemoteProfile("example", "Personal name",
                brand = brand.canonicalName, brandIdx = brand.brandIdx)
            assertEquals(expected, remote.localizedBrand(brand, context))
            assertEquals("Personal brand", remote.copy(brand = "Personal brand").localizedBrand(brand, context))
            assertEquals("Example", brand.copy(nameCn = "").displayName(context))
            assertEquals("示例", brand.copy(nameEn = "").displayName(context))
            assertEquals(context.getString(R.string.screen_category_tv),
                org.qinyan.rimoat.data.db.IrCategory(1, "Source", "Source", "tv").displayName(context))
        }
    }

    private fun mark(en: String, cn: String = "", pinyin: String = "") = brandMonogram(IrBrand(1, cn, en, pinyin, 1))
    @Test fun usesSameTwoLetterRuleForFullNamesAndMultipleWords() {
        assertEquals("SO", mark("SONY")); assertEquals("PH", mark("Philips"))
        assertEquals("AC", mark("Acoustic Research")); assertEquals("BO", mark("B&O"))
        assertEquals("LG", mark("L.G.")); assertEquals("MI", mark("mi小米"))
    }
    @Test fun missingOrShortLatinNameFallsBackToPinyinThenNeutralMark() {
        assertEquals("XI", mark("X", "小米", "xiaomi"))
        assertEquals("IR", mark("&", "未知")); assertEquals("IR", mark("A"))
    }
}
