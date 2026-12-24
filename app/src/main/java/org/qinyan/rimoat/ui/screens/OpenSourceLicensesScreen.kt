@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.content.ClipData
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.OpenSourceLicenseCatalog
import org.qinyan.rimoat.data.OpenSourceLibrary
import androidx.compose.ui.tooling.preview.Preview
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ContentMaxWidth
import org.qinyan.rimoat.ui.components.ExpressiveEmptyState
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.RemoteSearchBar
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.clearSearchFocusOnTapOutside
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberSearchFocusController
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.StateFade

private val licenseJson = Json { ignoreUnknownKeys = true }
private data class LicensePage(val libraryId: String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenSourceLicensesScreen(
    onBack: () -> Unit,
    onLibraryClick: ((String) -> Unit)? = null,
    libraryId: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val wide = rememberWideLayout()
    var internalLibraryId by rememberSaveable { mutableStateOf(libraryId) }
    val resolvedLibraryId = if (onLibraryClick != null) libraryId else internalLibraryId
    val resolvedOnLibraryClick: (String) -> Unit = onLibraryClick ?: { id -> internalLibraryId = id }
    val resolvedOnBack: () -> Unit = if (onLibraryClick != null) {
        onBack
    } else {
        {
            if (!wide && internalLibraryId != null) {
                internalLibraryId = null
            } else {
                onBack()
            }
        }
    }
    val result by produceState<Result<OpenSourceLicenseCatalog>?>(null, context) {
        value = try {
            Result.success(withContext(Dispatchers.IO) {
                val json = context.assets.open("open_source_licenses.json").bufferedReader().use { it.readText() }
                licenseJson.decodeFromString<OpenSourceLicenseCatalog>(json).validateDocuments()
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    OpenSourceLicensesContent(result, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        resolvedOnBack, resolvedOnLibraryClick, resolvedLibraryId, modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenSourceLicensesContent(
    result: Result<OpenSourceLicenseCatalog>?,
    isDebug: Boolean,
    onBack: () -> Unit,
    onLibraryClick: (String) -> Unit,
    libraryId: String? = null,
    modifier: Modifier = Modifier
) {
    val active = isLifecycleResumed()
    val motion = AppMotion.current
    val wide = rememberWideLayout()
    val listState = rememberLazyListState()
    val listTopBarState = rememberTopAppBarState()
    val catalog = result?.getOrNull()
    val libraries = remember(catalog, isDebug) { catalog?.libraries.orEmpty().filter { isDebug || !it.debugOnly } }
    var selectedId by rememberSaveable { mutableStateOf(libraryId) }
    LaunchedEffect(libraryId) { if (libraryId != null) selectedId = libraryId }
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(libraries, query) {
        val search = query.trim()
        libraries.filter { it.name.contains(search, true) || it.id.contains(search, true) || it.license.contains(search, true) }
    }
    val wideSelection = if (wide) filtered.firstOrNull { it.id == selectedId } ?: filtered.firstOrNull() else null
    LaunchedEffect(wideSelection?.id, active) {
        if (active && wideSelection != null) {
            selectedId = wideSelection.id
        }
    }
    val fadeSpec = motion.slowEffectsSpec<Float>()

    ProvideExpressiveCanvas {
        MotionContent(
            targetState = LicensePage(libraryId),
            modifier = modifier,
            contentKey = { if (wide) "wide" else if (it.libraryId == null) "list" else "detail" },
            isBack = { _, to -> to.libraryId == null },
            backTarget = if (!wide && libraryId != null) LicensePage(null) else null,
            onBack = onBack
        ) { page ->
            val isListRoot = !wide && page.libraryId == null
            val scrollBehavior = if (isListRoot) {
                rememberContentTopAppBarScrollBehavior(
                    listState,
                    enabled = catalog != null,
                    appBarState = listTopBarState
                )
            } else null
            Scaffold(
                modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
                containerColor = ExpressiveSurface.canvas,
                topBar = {
                    ExpressivePageTopBar(
                        title = stringResource(R.string.licenses_title),
                        wide = !isListRoot,
                        scrollBehavior = scrollBehavior,
                        navigationIcon = {
                            ActionIconButton(stringResource(R.string.common_back), onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                            }
                        }
                    )
                }
            ) { padding ->
                val searchFocus = rememberSearchFocusController()
                val screenState = when {
                    result == null -> 0
                    catalog == null || (!wide && page.libraryId != null && libraries.none { it.id == page.libraryId }) -> 1
                    else -> 2
                }
                StateFade(
                    target = screenState,
                    modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                        .clearSearchFocusOnTapOutside(searchFocus),
                    enterSpec = fadeSpec,
                    exitSpec = fadeSpec
                ) { state ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        when (state) {
                            0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                ContainedLoadingIndicator(Modifier.padding(24.dp))
                            }
                            1 -> ExpressiveEmptyState(
                                message = stringResource(R.string.licenses_unavailable),
                                icon = Icons.Rounded.ErrorOutline,
                                iconContainerColor = MaterialTheme.colorScheme.errorContainer,
                                iconTint = MaterialTheme.colorScheme.onErrorContainer,
                                liveRegionPolite = true
                            )
                            else -> {
                                val activeCatalog = checkNotNull(catalog)
                                val paneContentPadding = PaddingValues(horizontal = if (wide) 0.dp else 16.dp, vertical = 12.dp)
                                val list: @Composable () -> Unit = {
                                    LazyColumn(
                                        Modifier.fillMaxSize(),
                                        state = listState,
                                        contentPadding = paneContentPadding,
                                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                    ) {
                                        item(key = "search") {
                                            RemoteSearchBar(
                                                query = query,
                                                onQueryChange = { query = it },
                                                placeholder = stringResource(R.string.licenses_search),
                                                modifier = Modifier.padding(bottom = 10.dp),
                                                focusController = searchFocus
                                            )
                                        }
                                        if (filtered.isEmpty()) item {
                                            ExpressiveEmptyState(
                                                message = stringResource(R.string.licenses_empty),
                                                icon = Icons.Rounded.SearchOff,
                                                badgeSize = 72.dp,
                                                fillMaxSize = false,
                                                scrollable = false,
                                                liveRegionPolite = true,
                                                modifier = Modifier.fillParentMaxWidth().padding(top = 24.dp)
                                            )
                                        }
                                        itemsIndexed(filtered, key = { _, entry -> entry.id }) { index, entry ->
                                            val isSelected = wide && entry.id == wideSelection?.id
                                            val containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card
                                            val contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                            val supportingColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                            ExpressiveSegmentedListItem(
                                                index = index,
                                                count = filtered.size,
                                                onClick = {
                                                    selectedId = entry.id
                                                    onLibraryClick(entry.id)
                                                },
                                                minHeight = 64.dp,
                                                containerColor = containerColor,
                                                contentColor = contentColor,
                                                supportingContentColor = supportingColor,
                                                trailingContentColor = supportingColor,
                                                modifier = Modifier
                                                    .animateItem(
                                                        fadeInSpec = motion.defaultEffectsSpec(),
                                                        placementSpec = motion.defaultSpatialSpec(),
                                                        fadeOutSpec = motion.fastEffectsSpec()
                                                    )
                                                    .semantics { if (wide) selected = isSelected },
                                                headlineContent = { Text(entry.name) },
                                                supportingContent = {
                                                    Column {
                                                        Text(stringResource(R.string.licenses_version_license, entry.version, entry.license))
                                                        if (entry.debugOnly) Text(stringResource(R.string.licenses_debug_only))
                                                    }
                                                },
                                                trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                                            )
                                        }
                                    }
                                }
                                val detail: @Composable (String?) -> Unit = { id ->
                                    val shownLibrary = libraries.firstOrNull { it.id == id }
                                    if (shownLibrary == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text(
                                            stringResource(R.string.licenses_empty),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(24.dp)
                                        )
                                    } else key(shownLibrary.id) {
                                        val detailState = rememberLazyListState()
                                        LazyColumn(Modifier.fillMaxSize(), state = detailState, contentPadding = paneContentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            item {
                                                Surface(
                                                    shape = RoundedCornerShape(24.dp),
                                                    color = ExpressiveSurface.card,
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        Text(shownLibrary.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                                                        val clipboard = LocalClipboard.current
                                                        val sanitizingClipboard = remember(clipboard) {
                                                            object : Clipboard {
                                                                override suspend fun getClipEntry(): ClipEntry? = clipboard.getClipEntry()
                                                                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                                                                    clipboard.setClipEntry(clipEntry?.let(::sanitizeZeroWidthSpaces))
                                                                }
                                                                override val nativeClipboard = clipboard.nativeClipboard
                                                            }
                                                        }
                                                        CompositionLocalProvider(LocalClipboard provides sanitizingClipboard) {
                                                            SelectionContainer {
                                                                Text(
                                                                    licenseCoordinateDisplay(shownLibrary.id),
                                                                    modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(shownLibrary.id) },
                                                                    style = MaterialTheme.typography.bodyMedium,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                        }
                                                        Surface(
                                                            shape = RoundedCornerShape(100),
                                                            color = if (ExpressiveSurface.isDark) {
                                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                                            } else {
                                                                MaterialTheme.colorScheme.surfaceContainer
                                                            },
                                                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                                        ) {
                                                            Text(
                                                                shownLibrary.license,
                                                                style = MaterialTheme.typography.labelLarge,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            shownLibrary.documents.forEach { docId ->
                                                item(key = docId) {
                                                    Surface(
                                                        shape = RoundedCornerShape(20.dp),
                                                        color = ExpressiveSurface.card,
                                                        modifier = Modifier.fillMaxWidth()
                                                    ) {
                                                        SelectionContainer {
                                                            Text(activeCatalog.documents.getValue(docId), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (wide) {
                                    TwoPaneLayout(
                                        Modifier.fillMaxSize(),
                                        primaryFraction = .4f,
                                        primaryMaxWidth = 320.dp,
                                        primary = list,
                                        secondary = {
                                            StateFade(wideSelection?.id, Modifier.fillMaxSize(), enterSpec = fadeSpec, exitSpec = fadeSpec) { selected ->
                                                detail(selected)
                                            }
                                        }
                                    )
                                } else {
                                    Box(Modifier.widthIn(max = ContentMaxWidth).fillMaxSize()) {
                                        if (isListRoot) list() else detail(page.libraryId)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun licenseCoordinateDisplay(coordinate: String): String = coordinate.replace(":", ":\u200B")

internal fun sanitizeZeroWidthSpaces(entry: ClipEntry): ClipEntry {
    val clipData = entry.clipData
    var changed = false
    val sanitizedItems = ArrayList<ClipData.Item>(clipData.itemCount)
    for (index in 0 until clipData.itemCount) {
        val item = clipData.getItemAt(index)
        val rawText = item.text
        val rawHtml = item.htmlText
        val cleanText = rawText?.toString()?.replace("\u200B", "")
        val cleanHtml = rawHtml?.replace("\u200B", "")
        val itemChanged = (rawText != null && cleanText != rawText.toString()) ||
            (rawHtml != null && cleanHtml != rawHtml)
        if (itemChanged) {
            changed = true
            sanitizedItems.add(
                when {
                    cleanHtml != null -> ClipData.Item(cleanText, cleanHtml, item.intent, item.uri)
                    item.intent != null || item.uri != null -> ClipData.Item(cleanText, item.intent, item.uri)
                    else -> ClipData.Item(cleanText)
                }
            )
        } else {
            sanitizedItems.add(item)
        }
    }
    if (!changed) return entry
    val sanitized = ClipData(clipData.description, sanitizedItems.first())
    for (index in 1 until sanitizedItems.size) {
        sanitized.addItem(sanitizedItems[index])
    }
    return ClipEntry(sanitized)
}

@Preview(widthDp = 640, heightDp = 360, showBackground = true)
@Preview(widthDp = 480, heightDp = 320, fontScale = 2f, uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OpenSourceLicensesLandscapePreview() {
    val catalog = OpenSourceLicenseCatalog(
        libraries = listOf(OpenSourceLibrary("androidx.compose.ui:ui", "Jetpack Compose UI", "1.8.3", "Apache-2.0", documents = listOf("apache"))),
        documents = mapOf("apache" to "Apache License\nVersion 2.0, January 2004\n\nTerms and conditions for use, reproduction, and distribution.")
    )
    IrRemoteTheme { OpenSourceLicensesContent(Result.success(catalog), false, {}, {}) }
}
