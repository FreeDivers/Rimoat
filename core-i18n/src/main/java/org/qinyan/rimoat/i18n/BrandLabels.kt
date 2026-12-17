package org.qinyan.rimoat.i18n

import android.content.Context
import java.util.Locale
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

/** The caller supplies the catalog row for the stable brand ID; user-entered brands remain literal. */
fun RemoteProfile.localizedBrand(catalogBrand: IrBrand?, context: Context): String {
    if (catalogBrand == null || catalogBrand.brandIdx != brandIdx) return brand
    val matchesCatalog = brand == catalogBrand.nameCn ||
        brand == catalogBrand.nameEn ||
        (catalogBrand.nameTw.isNotBlank() && brand == catalogBrand.nameTw)
    if (!matchesCatalog) return brand
    return catalogBrand.displayText.resolve(context)
}

/** Resolve the non-blank brand subtitle for a remote card, localizing catalog brands in all cases. */
fun RemoteProfile.cardBrandLabel(catalogBrand: IrBrand?, context: Context): String? =
    localizedBrand(catalogBrand, context).takeIf(String::isNotBlank)

val IrBrand.displayText: UiText.CatalogBrand
    get() = UiText.CatalogBrand(nameCn, nameEn, isOther, nameTw)

fun Locale.prefersEnglishCatalogBrand(): Boolean = !language.equals("zh", ignoreCase = true)

fun Locale.prefersTraditionalChineseCatalogBrand(): Boolean {
    if (!language.equals("zh", ignoreCase = true)) return false
    if (script.equals("Hant", ignoreCase = true)) return true
    if (country.uppercase(Locale.ROOT) in TRADITIONAL_CHINESE_REGIONS) return true
    return toLanguageTag().split('-').any { it.equals("Hant", ignoreCase = true) }
}

private fun Context.primaryCatalogLocale(): Locale {
    val locales = resources.configuration.locales
    return if (locales.isEmpty) Locale.getDefault() else locales[0]
}

fun catalogPrefersEnglish(context: Context): Boolean =
    context.primaryCatalogLocale().prefersEnglishCatalogBrand()

fun catalogPrefersTraditionalChinese(context: Context): Boolean =
    context.primaryCatalogLocale().prefersTraditionalChineseCatalogBrand()

fun UiText.CatalogBrand.displayName(locale: Locale, otherBrandLabel: String): String =
    displayName(
        preferEnglish = locale.prefersEnglishCatalogBrand(),
        otherBrandLabel = otherBrandLabel,
        preferTraditionalChinese = locale.prefersTraditionalChineseCatalogBrand()
    )

fun UiText.CatalogBrand.displayName(
    preferEnglish: Boolean,
    otherBrandLabel: String,
    preferTraditionalChinese: Boolean = false
): String = when {
    isOther -> otherBrandLabel
    preferEnglish -> english.ifBlank { chinese.ifBlank { nameTw } }
    preferTraditionalChinese -> nameTw.ifBlank { chinese }.ifBlank { english }
    else -> chinese.ifBlank { nameTw }.ifBlank { english }
}
