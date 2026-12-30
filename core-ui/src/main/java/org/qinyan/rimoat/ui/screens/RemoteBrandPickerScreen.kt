package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.expandSearchQueries
import org.qinyan.rimoat.data.matchesAnyQuery
import org.qinyan.rimoat.data.matchingJapaneseBrandIds
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.localizedBrand
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.EditRemoteBrandViewModel

@Composable
fun EditRemoteBrandScreen(
    viewModel: EditRemoteBrandViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    LocalConfiguration.current
    val wide = rememberWideLayout()
    val remote by viewModel.remote.collectAsStateWithLifecycle()
    val catalogBrand by viewModel.catalogBrand.collectAsStateWithLifecycle()
    val isSaving by viewModel.isSaving.collectAsStateWithLifecycle()
    var saveError by remember { mutableStateOf<UiText?>(null) }

    LaunchedEffect(remote == null) {
        if (remote == null) {
            onBack()
        }
    }

    val currentRemote = remote ?: return
    val applianceType = currentRemote.applianceType ?: ApplianceType.fromCategory(currentRemote.category)
    val currentBrandText = currentRemote.localizedBrand(catalogBrand, context).trim()

    RemoteBrandPickerContent(
        applianceType = applianceType,
        currentBrandText = currentBrandText,
        wide = wide,
        loadBrands = viewModel::brandsFor,
        onSelectCatalogBrand = { brand ->
            saveError = null
            viewModel.saveCatalogBrand(
                brand = brand,
                onError = { saveError = it },
                onSaved = onBack
            )
        },
        onApplyCustomBrand = { custom ->
            saveError = null
            viewModel.saveCustomBrand(
                brand = custom,
                onError = { saveError = it },
                onSaved = onBack
            )
        },
        onBack = onBack,
        actionError = saveError,
        busy = isSaving
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RemoteBrandPickerContent(
    applianceType: ApplianceType,
    currentBrandText: String,
    wide: Boolean,
    loadBrands: suspend (ApplianceType) -> List<IrBrand>,
    onSelectCatalogBrand: (IrBrand) -> Unit,
    onApplyCustomBrand: (String) -> Unit,
    onBack: () -> Unit,
    actionError: UiText? = null,
    busy: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val active = isLifecycleResumed()
    var brands by remember(applianceType) { mutableStateOf<List<IrBrand>>(emptyList()) }
    var query by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<UiText?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var showCustomDialog by rememberSaveable { mutableStateOf(false) }
    var customDraft by rememberSaveable { mutableStateOf("") }

    val hasSelectedBrand = currentBrandText.isNotBlank()

    LaunchedEffect(applianceType, retry) {
        loading = true
        loadError = null
        try {
            brands = loadBrands(applianceType)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadError = UiText.Resource(R.string.screen_brand_load_failed)
        } finally {
            loading = false
        }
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
                    matchesAnyQuery(it.nameTw, expandedQueries) ||
                    matchesAnyQuery(it.pinyin, expandedQueries) ||
                    it.brandIdx in matchedJpIds
            }
        }
    }

    val label = applianceType.label()
    val category = remember(applianceType, label) {
        IrCategory(0, label, "", applianceType.catalogCode)
    }
    val brandListState = rememberSaveable(query, saver = LazyListState.Saver) { LazyListState() }
    val brandScrollBehavior = rememberContentTopAppBarScrollBehavior(
        brandListState,
        enabled = !wide && filteredBrands.isNotEmpty()
    )

    fun applyCustomBrand(brand: String) {
        if (busy) return
        keyboard?.hide()
        HapticHelper.performSelection(haptic, context)
        onApplyCustomBrand(brand.trim())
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
                    ExpressiveSegmentedListItem(
                        index = 0,
                        count = 1,
                        minHeight = 56.dp,
                        enabled = !busy,
                        onClick = { applyCustomBrand(trimmedQuery) },
                        contentColor = MaterialTheme.colorScheme.primary,
                        leadingContentColor = MaterialTheme.colorScheme.primary,
                        headlineContent = {
                            Text(
                                text = stringResource(R.string.screen_use_custom_brand, trimmedQuery),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) }
                    )
                } else {
                    val rowCount = if (canClear) 2 else 1
                    ExpressiveSegmentedListItem(
                        index = 0,
                        count = rowCount,
                        minHeight = 56.dp,
                        enabled = !busy,
                        onClick = {
                            keyboard?.hide()
                            customDraft = currentBrandText
                            showCustomDialog = true
                        },
                        headlineContent = { Text(stringResource(R.string.screen_custom_brand)) },
                        leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) }
                    )
                    if (canClear) {
                        ExpressiveSegmentedListItem(
                            index = 1,
                            count = rowCount,
                            minHeight = 56.dp,
                            enabled = !busy,
                            onClick = { applyCustomBrand("") },
                            headlineContent = { Text(stringResource(R.string.screen_clear_brand)) },
                            leadingContent = { Icon(Icons.Rounded.Close, contentDescription = null) }
                        )
                    }
                }
            }
        }
    }

    ProvideExpressiveCanvas {
        Scaffold(
            modifier = Modifier.let {
                if (brandScrollBehavior != null) it.nestedScroll(brandScrollBehavior.nestedScrollConnection) else it
            },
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
            val showStandaloneError = loadError != null && filteredBrands.isEmpty() && !loading
            StateSwap(
                target = showStandaloneError to loadError,
                contentKey = { (standalone, _) -> standalone },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(brandPadding)
            ) { (standalone, activeLoadError) ->
                if (standalone && activeLoadError != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .contentWidth(720.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        InlineNotice(actionError) { err ->
                            Text(
                                text = err.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                        Spacer(Modifier.height(Spacing.small))
                        customBrandAccessory()
                        Box(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = activeLoadError.asString(),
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
                        InlineNotice(actionError) { err ->
                            Text(
                                text = err.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                        InlineNotice(activeLoadError) { err ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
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
                            onBrandClick = { brand ->
                                if (!busy) {
                                    keyboard?.hide()
                                    HapticHelper.performRemoteClick(haptic, context)
                                    onSelectCatalogBrand(brand)
                                }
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
            onDismissRequest = { if (!busy) showCustomDialog = false },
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
                        enabled = !busy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (!busy && trimmedDraft.isNotBlank()) {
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
                    enabled = !busy && trimmedDraft.isNotBlank(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCustomDialog = false },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }
}
