package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.expandSearchQueries
import org.qinyan.rimoat.data.matchesAnyQuery
import org.qinyan.rimoat.data.matchingJapaneseBrandIds
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.screens.BrandSelectionView
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WizardBrandPicker(
    viewModel: CustomRemoteWizardViewModel,
    state: CustomRemoteWizardUiState,
    wide: Boolean,
    onBack: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val active = LocalMotionActive.current
    var brands by remember(state.selectedApplianceType) { mutableStateOf<List<IrBrand>>(emptyList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<UiText?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var showCustomDialog by rememberSaveable { mutableStateOf(false) }
    var customDraft by rememberSaveable { mutableStateOf("") }

    val currentBrandText = state.catalogBrand?.displayText?.asString() ?: state.brand.trim()
    val hasSelectedBrand = currentBrandText.isNotBlank()

    LaunchedEffect(state.selectedApplianceType, retry) {
        loading = true
        error = null
        try { brands = viewModel.brandsFor(state.selectedApplianceType) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = UiText.Resource(R.string.screen_brand_load_failed) }
        finally { loading = false }
    }
    val filteredBrands = remember(brands, query) {
        val expandedQueries = expandSearchQueries(query)
        if (expandedQueries.isEmpty()) {
            brands
        } else {
            val matchedJpIds = matchingJapaneseBrandIds(query)
            brands.filter {
                matchesAnyQuery(it.nameCn, expandedQueries) ||
                    matchesAnyQuery(it.nameEn, expandedQueries) ||
                    matchesAnyQuery(it.pinyin, expandedQueries) ||
                    it.brandIdx in matchedJpIds
            }
        }
    }
    val type = state.selectedApplianceType
    val label = type.label()
    val category = remember(type, label) {
        org.qinyan.rimoat.data.db.IrCategory(0, label, "", type.catalogCode)
    }
    val brandListState = rememberSaveable(query, saver = LazyListState.Saver) { LazyListState() }
    val brandScrollBehavior = rememberContentTopAppBarScrollBehavior(
        brandListState, enabled = !wide && filteredBrands.isNotEmpty()
    )

    fun applyCustomBrand(brand: String) {
        keyboard?.hide()
        HapticHelper.performSelection(haptic, context)
        viewModel.setBrand(brand.trim())
        onBack()
    }

    val customBrandAccessory: @Composable () -> Unit = {
        val trimmedQuery = query.trim()
        StateSwap(
            target = trimmedQuery.isNotBlank() to hasSelectedBrand,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (wide) 8.dp else 16.dp)
                .padding(bottom = Spacing.small),
            compact = true
        ) { (hasQuery, canClear) ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                if (hasQuery) {
                    val useInteraction = remember { MutableInteractionSource() }
                    ExpressiveSegmentedSurface(
                        index = 0,
                        count = 1,
                        interactionSource = useInteraction,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ListItem(
                            modifier = Modifier
                                .clickable(
                                    interactionSource = useInteraction,
                                    indication = ripple(),
                                    role = Role.Button,
                                    onClick = { applyCustomBrand(trimmedQuery) }
                                )
                                .heightIn(min = 56.dp),
                            headlineContent = {
                                Text(
                                    text = stringResource(R.string.screen_use_custom_brand, trimmedQuery),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingContent = {
                                Icon(Icons.Rounded.Edit, contentDescription = null)
                            },
                            trailingContent = {
                                Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = Color.Transparent,
                                headlineColor = MaterialTheme.colorScheme.primary,
                                leadingIconColor = MaterialTheme.colorScheme.primary,
                                trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                } else {
                    val rowCount = if (canClear) 2 else 1
                    val customInteraction = remember { MutableInteractionSource() }
                    ExpressiveSegmentedSurface(
                        index = 0,
                        count = rowCount,
                        interactionSource = customInteraction,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ListItem(
                            modifier = Modifier
                                .clickable(
                                    interactionSource = customInteraction,
                                    indication = ripple(),
                                    role = Role.Button,
                                    onClick = {
                                        keyboard?.hide()
                                        customDraft = currentBrandText
                                        showCustomDialog = true
                                    }
                                )
                                .heightIn(min = 56.dp),
                            headlineContent = { Text(stringResource(R.string.screen_custom_brand)) },
                            leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                            trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                            colors = ListItemDefaults.colors(
                                containerColor = Color.Transparent,
                                leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                    if (canClear) {
                        val clearInteraction = remember { MutableInteractionSource() }
                        ExpressiveSegmentedSurface(
                            index = 1,
                            count = rowCount,
                            interactionSource = clearInteraction,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ListItem(
                                modifier = Modifier
                                    .clickable(
                                        interactionSource = clearInteraction,
                                        indication = ripple(),
                                        role = Role.Button,
                                        onClick = { applyCustomBrand("") }
                                    )
                                    .heightIn(min = 56.dp),
                                headlineContent = { Text(stringResource(R.string.screen_clear_brand)) },
                                leadingContent = { Icon(Icons.Rounded.Close, contentDescription = null) },
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                    leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    ProvideExpressiveCanvas {
    Scaffold(
        modifier = Modifier.let { if (brandScrollBehavior != null) it.nestedScroll(brandScrollBehavior.nestedScrollConnection) else it },
        containerColor = ExpressiveSurface.canvas,
        topBar = {
            ExpressivePageTopBar(
                title = stringResource(R.string.screen_choose_brand),
                wide = wide,
                scrollBehavior = brandScrollBehavior,
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.screen_back_to_brand), { onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { brandPadding ->
        val showStandaloneError = error != null && filteredBrands.isEmpty() && !loading
        StateSwap(
            target = showStandaloneError to error,
            contentKey = { (standalone, _) -> standalone },
            modifier = Modifier.fillMaxSize().padding(brandPadding)
        ) { (standalone, activeError) ->
            if (standalone && activeError != null) {
                Column(
                    modifier = Modifier.fillMaxSize().contentWidth(720.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(Spacing.small))
                    customBrandAccessory()
                    Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = activeError.asString(),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            FilledTonalButton(
                                onClick = { HapticHelper.performSelection(haptic, context); retry++ },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.screen_retry))
                            }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    InlineNotice(activeError) { err ->
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                err.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            TextButton(
                                onClick = { HapticHelper.performSelection(haptic, context); retry++ },
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.screen_retry))
                            }
                        }
                    }
                    BrandSelectionView(
                        brands = filteredBrands,
                        listState = brandListState,
                        searchQuery = query,
                        category = category,
                        isLoading = loading,
                        onSearchChange = { query = it },
                        onBrandClick = {
                            HapticHelper.performRemoteClick(haptic, context)
                            viewModel.selectCatalogBrand(it)
                            onBack()
                        },
                        searchAccessory = customBrandAccessory
                    )
                }
            }
        }
    }
    }

    if (showCustomDialog && active) {
        val trimmedDraft = customDraft.trim()
        MotionAlertDialog(
            onDismissRequest = { showCustomDialog = false },
            modifier = Modifier.safeDrawingPadding(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text(stringResource(R.string.screen_custom_brand)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ExpressiveTextField(
                        value = customDraft,
                        onValueChange = { customDraft = it.take(100) },
                        label = { Text(stringResource(R.string.screen_brand_name)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (trimmedDraft.isNotBlank()) {
                                showCustomDialog = false
                                applyCustomBrand(trimmedDraft)
                            }
                        }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCustomDialog = false
                        applyCustomBrand(trimmedDraft)
                    },
                    enabled = trimmedDraft.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCustomDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }
}
