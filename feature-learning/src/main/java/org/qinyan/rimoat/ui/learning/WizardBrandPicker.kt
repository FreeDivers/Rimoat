package org.qinyan.rimoat.ui.learning

import androidx.compose.runtime.Composable
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.screens.RemoteBrandPickerContent

@Composable
@androidx.annotation.VisibleForTesting
fun WizardBrandPicker(
    viewModel: CustomRemoteWizardViewModel,
    state: CustomRemoteWizardUiState,
    wide: Boolean,
    onBack: () -> Unit,
    onCatalogBrandChosen: ((IrBrand) -> Unit)? = null
) {
    val currentBrandText = state.catalogBrand?.displayText?.asString() ?: state.brand.trim()
    RemoteBrandPickerContent(
        applianceType = state.selectedApplianceType,
        currentBrandText = currentBrandText,
        wide = wide,
        loadBrands = viewModel::brandsFor,
        onSelectCatalogBrand = { brand ->
            if (onCatalogBrandChosen != null) {
                onCatalogBrandChosen(brand)
            } else {
                viewModel.selectCatalogBrand(brand)
                onBack()
            }
        },
        onApplyCustomBrand = { brand ->
            if (onCatalogBrandChosen == null) {
                viewModel.setBrand(brand)
            }
            onBack()
        },
        onBack = onBack
    )
}
