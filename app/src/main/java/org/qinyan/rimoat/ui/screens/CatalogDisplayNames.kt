package org.qinyan.rimoat.ui.screens

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.isOtherCatalogBrand
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayName
import org.qinyan.rimoat.i18n.displayText

/** UI helpers share the same resolver as deferred ViewModel messages. */
internal fun catalogPrefersEnglish(context: Context): Boolean =
    org.qinyan.rimoat.i18n.catalogPrefersEnglish(context)

internal fun IrBrand.displayName(context: Context): String = displayText.resolve(context)

internal fun IrBrand.displayName(preferEnglish: Boolean, otherBrandLabel: String): String =
    displayText.displayName(preferEnglish, otherBrandLabel)

internal fun IrRemoteModel.brandDisplayName(context: Context): String =
    UiText.CatalogBrand(brandCn, brandEn, isOtherCatalogBrand(brandIdx)).resolve(context)

internal fun IrCategory.displayName(context: Context): String = displayText.resolve(context)

@Composable
internal fun chooseCategoryTitle(brand: IrBrand?): String {
    val context = LocalContext.current
    return when {
        brand == null -> stringResource(R.string.screen_choose_category)
        brand.isOther -> stringResource(R.string.screen_choose_other_brand_category)
        else -> stringResource(R.string.screen_choose_brand_category_for, brand.displayName(context))
    }
}
