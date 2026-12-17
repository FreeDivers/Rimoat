package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.isOtherCatalogBrand
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayName
import org.qinyan.rimoat.i18n.displayText

/** UI helpers share the same resolver as deferred ViewModel messages. */
fun catalogPrefersEnglish(context: Context): Boolean =
    org.qinyan.rimoat.i18n.catalogPrefersEnglish(context)

fun catalogPrefersTraditionalChinese(context: Context): Boolean =
    org.qinyan.rimoat.i18n.catalogPrefersTraditionalChinese(context)

fun IrBrand.displayName(context: Context): String = displayText.resolve(context)

fun IrBrand.displayName(
    preferEnglish: Boolean,
    otherBrandLabel: String,
    preferTraditionalChinese: Boolean = false
): String = displayText.displayName(preferEnglish, otherBrandLabel, preferTraditionalChinese)

fun IrRemoteModel.brandDisplayName(context: Context): String =
    UiText.CatalogBrand(brandCn, brandEn, isOtherCatalogBrand(brandIdx)).resolve(context)

fun IrCategory.displayName(context: Context): String = displayText.resolve(context)

@Composable
fun chooseCategoryTitle(brand: IrBrand?): String {
    val context = LocalContext.current
    return when {
        brand == null -> stringResource(R.string.screen_choose_category)
        brand.isOther -> stringResource(R.string.screen_choose_other_brand_category)
        else -> stringResource(R.string.screen_choose_brand_category_for, brand.displayName(context))
    }
}
