package org.qinyan.rimoat.ui.learning

import androidx.compose.runtime.Composable
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.screens.RemoteBrandPickerContent

@Composable
internal fun WizardBrandPicker(
    viewModel: CustomRemoteWizardViewModel,
    state: CustomRemoteWizardUiState,
    wide: Boolean,
    onBack: () -> Unit
) {
    val currentBrandText = state.catalogBrand?.displayText?.asString() ?: state.brand.trim()
    RemoteBrandPickerContent(
        applianceType = state.selectedApplianceType,
        currentBrandText = currentBrandText,
        wide = wide,
        loadBrands = viewModel::brandsFor,
        onSelectCatalogBrand = { brand ->
            viewModel.selectCatalogBrand(brand)
            onBack()
        },
        onApplyCustomBrand = { brand ->
            viewModel.setBrand(brand)
            onBack()
        },
        onBack = onBack
    )
}
