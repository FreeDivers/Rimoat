@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import org.qinyan.rimoat.ui.components.RemoteSearchBar
import org.qinyan.rimoat.ui.components.clearSearchFocusOnTapOutside
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.rememberSearchFocusController
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberWideLayout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.components.ExpressiveEmptyState
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.MotionPopup
import org.qinyan.rimoat.ui.motion.StateFade
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.PopupProperties
import org.qinyan.rimoat.data.popularCatalogBrands
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private enum class BrandListStateKind { CONTENT, LOADING, EMPTY, NO_MATCH }

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun BrandSelectionView(
    brands: List<IrBrand>,
    listState: LazyListState,
    searchQuery: String,
    category: IrCategory?,
    isLoading: Boolean,
    onSearchChange: (String) -> Unit,
    onBrandClick: (IrBrand) -> Unit,
    containerColor: androidx.compose.ui.graphics.Color = ExpressiveSurface.canvas,
    precomputedGroupsCn: List<BrandIndexGroup>? = null,
    precomputedGroupsEn: List<BrandIndexGroup>? = null,
    searchAccessory: (@Composable () -> Unit)? = null,
    headerContent: (@Composable () -> Unit)? = null
) {
    val motion = AppMotion.current
    val brandContext = androidx.compose.ui.platform.LocalContext.current
    LocalConfiguration.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = rememberSearchFocusController()
    val preferEnglish = catalogPrefersEnglish(brandContext)
    val preferTraditionalChinese = catalogPrefersTraditionalChinese(brandContext)
    val otherBrandLabel = stringResource(R.string.screen_other_brand)
    val precomputed = if (preferEnglish) precomputedGroupsEn else precomputedGroupsCn
    val groups = remember(brands, preferEnglish, precomputed) {
        precomputed ?: groupBrandsByIndex(brands, preferEnglish)
    }
    val wide = rememberWideLayout()
    val density = LocalDensity.current
    val popular = remember(brands, category?.code) { popularCatalogBrands(category?.code, brands) }
    val showPopular = searchQuery.isBlank() && popular.isNotEmpty()
    val leadingItemCount = (if (headerContent != null) 1 else 0) + (if (showPopular && !wide) 1 else 0)
    val positions = remember(groups, leadingItemCount) { brandHeaderPositions(groups, leadingItemCount) }
    val letters = remember(positions) { ('A'..'Z').toList() + if ('#' in positions) listOf('#') else emptyList() }

    val popularContent: @Composable () -> Unit = {
                            Column(Modifier.padding(bottom = 12.dp)) {
                                SectionHeader(
                                    stringResource(R.string.screen_popular_brands),
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                                )
                                val measurer = rememberTextMeasurer()
                                val labelStyle = MaterialTheme.typography.labelLarge
                                val minimumWidth = remember(popular, preferEnglish, preferTraditionalChinese, otherBrandLabel, labelStyle, density) {
                                    with(density) {
                                        (popular.maxOfOrNull {
                                            measurer.measure(
                                                it.displayName(preferEnglish, otherBrandLabel, preferTraditionalChinese),
                                                labelStyle,
                                                softWrap = false
                                            ).size.width
                                        } ?: 0).toDp()
                                    } + 16.dp
                                }
                                BoxWithConstraints(Modifier.fillMaxWidth()) {
                                    val columns = ((maxWidth + 8.dp) / (minimumWidth + 8.dp)).toInt()
                                        .coerceIn(1, if (popular.size >= 6) 3 else 2)
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        popular.chunked(columns).forEach { row ->
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                row.forEach { brand ->
                                                    val interactionSource = remember { MutableInteractionSource() }
                                                    val shape = rememberExpressiveShape(interactionSource, RoundedCornerShape(20.dp), RoundedCornerShape(28.dp))
                                                    Card(
                                                        shape = shape, interactionSource = interactionSource,
                                                        onClick = { keyboard?.hide(); onBrandClick(brand) },
                                                        enabled = !isLoading,
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .semantics(mergeDescendants = true) { role = Role.Button },
                                                        colors = CardDefaults.cardColors(
                                                            containerColor = ExpressiveSurface.card,
                                                            contentColor = MaterialTheme.colorScheme.onSurface,
                                                            disabledContainerColor = ExpressiveSurface.card,
                                                            disabledContentColor = MaterialTheme.colorScheme.onSurface
                                                        )
                                                    ) {
                                                        Column(Modifier.fillMaxWidth().heightIn(min = 92.dp).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                                            verticalArrangement = Arrangement.Center) {
                                                            BrandMark(brand)
                                                            Spacer(Modifier.height(8.dp))
                                                            Text(
                                                                brand.displayName(preferEnglish, otherBrandLabel, preferTraditionalChinese),
                                                                style = MaterialTheme.typography.labelLarge,
                                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                                maxLines = 2,
                                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                            }
                                        }
                                    }
                                }
                            }
    }
    val searchContent: @Composable () -> Unit = {
        RemoteSearchBar(
            query = searchQuery,
            onQueryChange = onSearchChange,
            placeholder = stringResource(R.string.screen_brand_search),
            modifier = Modifier.padding(horizontal = if (wide) 8.dp else 16.dp, vertical = 8.dp),
            focusController = searchFocus
        )
    }
    val results: @Composable ColumnScope.() -> Unit = {
        key(category?.id) {
            val activeLetter by remember(positions, listState) {
                derivedStateOf {
                    positions.entries.lastOrNull { it.value <= listState.firstVisibleItemIndex }?.key
                }
            }
            var indexedLetter by remember(positions) { mutableStateOf<Char?>(null) }
            LaunchedEffect(listState, positions) {
                snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
                    if (scrolling) indexedLetter = null
                }
            }
            val lastNonBlankSearchQueryRef = remember { arrayOf("") }
            val lastNonBlankSearchQuery = if (searchQuery.isNotBlank()) searchQuery else lastNonBlankSearchQueryRef[0]
            SideEffect {
                if (searchQuery.isNotBlank()) {
                    lastNonBlankSearchQueryRef[0] = searchQuery
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val listStateKind = when {
                    brands.isNotEmpty() || headerContent != null -> BrandListStateKind.CONTENT
                    isLoading -> BrandListStateKind.LOADING
                    searchQuery.isNotBlank() -> BrandListStateKind.NO_MATCH
                    else -> BrandListStateKind.EMPTY
                }
                val fadeSpec = motion.slowEffectsSpec<Float>()
                StateFade(listStateKind, Modifier.fillMaxSize(), enterSpec = fadeSpec, exitSpec = fadeSpec) { kind ->
                    Box(Modifier.fillMaxSize()) {
                        when (kind) {
                            BrandListStateKind.CONTENT -> {
                                val startPadding = if (wide) 8.dp else 16.dp
                                BoxWithConstraints(Modifier.fillMaxSize()) {
                                    val compactItem = (maxWidth - 56.dp - startPadding - 12.dp) < 280.dp
                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier.fillMaxSize().padding(end = 56.dp),
                                        verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap),
                                        contentPadding = PaddingValues(start = startPadding, end = 12.dp, bottom = 16.dp)
                                    ) {
                                        if (headerContent != null) item(key = "leading_header", contentType = "leading_header") { headerContent() }
                                        if (showPopular && !wide) item(key = "popular", contentType = "popular") { popularContent() }
                                        groups.forEach { group ->
                                            stickyHeader(key = "header_${group.letter}", contentType = "header") {
                                                Surface(color = containerColor) {
                                                    SectionHeader(
                                                        group.letter.toString(),
                                                        modifier = Modifier.fillMaxWidth().heightIn(min = 36.dp)
                                                            .padding(horizontal = 4.dp, vertical = 8.dp)
                                                    )
                                                }
                                            }
                                            itemsIndexed(group.brands, key = { _, it -> "brand_${it.brandIdx}" },
                                                contentType = { _, _ -> "brand" }) { index, brand ->
                                                BrandListItem(
                                                    brand = brand,
                                                    displayName = brand.displayName(preferEnglish, otherBrandLabel, preferTraditionalChinese),
                                                    enabled = !isLoading,
                                                    compact = compactItem,
                                                    index = index,
                                                    count = group.brands.size,
                                                    modifier = Modifier.animateItem(
                                                        fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(),
                                                        fadeOutSpec = motion.fastEffectsSpec()
                                                    ),
                                                    onClick = {
                                                        keyboard?.hide()
                                                        onBrandClick(brand)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    BrandAlphabetIndexRail(
                                        letters, positions.keys, indexedLetter ?: activeLetter,
                                        onSelect = { letter ->
                                            positions[letter]?.let {
                                                indexedLetter = letter
                                                listState.requestScrollToItem(it)
                                            }
                                        },
                                        enabled = !isLoading,
                                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                                    )
                                }
                            }
                            BrandListStateKind.LOADING -> {
                                ContainedLoadingIndicator(Modifier.align(Alignment.Center))
                            }
                            BrandListStateKind.EMPTY -> {
                                ExpressiveEmptyState(
                                    message = stringResource(R.string.add_brand_empty_category),
                                    liveRegionPolite = true
                                )
                            }
                            BrandListStateKind.NO_MATCH -> {
                                ExpressiveEmptyState(
                                    message = stringResource(R.string.screen_no_brand_match, lastNonBlankSearchQuery),
                                    liveRegionPolite = true,
                                    actions = {
                                        FilledTonalButton(
                                            onClick = { onSearchChange("") },
                                            enabled = !isLoading,
                                            modifier = Modifier.heightIn(min = 48.dp),
                                            shapes = ButtonDefaults.shapes()
                                        ) {
                                            Text(
                                                stringResource(R.string.screen_clear_search),
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                            )
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    val focusDismissModifier = Modifier.clearSearchFocusOnTapOutside(searchFocus)
    if (wide) {
        TwoPaneLayout(
            modifier = Modifier.fillMaxSize().background(containerColor).imePadding().then(focusDismissModifier),
            primaryFraction = .4f, primaryMaxWidth = 320.dp,
            primary = {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    searchContent()
                    searchAccessory?.invoke()
                    ExpandSection(visible = showPopular) { Box(Modifier.padding(horizontal = 8.dp)) { popularContent() } }
                }
            },
            secondary = { Column(Modifier.fillMaxSize()) { results() } }
        )
    } else {
        Column(Modifier.fillMaxSize().background(containerColor).imePadding().then(focusDismissModifier).contentWidth(720.dp)) {
            searchContent()
            searchAccessory?.invoke()
            results()
        }
    }
}

@Composable
private fun BrandListItem(
    brand: IrBrand,
    displayName: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    index: Int = 0,
    count: Int = 1
) {
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrandMark(brand)
            Spacer(Modifier.width(if (compact) 10.dp else 16.dp))
            Text(
                text = displayName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
            if (!compact) Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

/** Typographic brand identifiers; no invented logo assets or decorative category badges. */
@Composable
fun BrandMark(brand: IrBrand) {
    val mark = remember(brand.brandIdx, brand.nameEn, brand.pinyin, brand.nameCn) { brandMonogram(brand) }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.size(40.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(mark, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { }, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/** One 48dp-wide adjustable control: small letters are positions in a scrubber, not tiny buttons. */
@Composable
private fun BrandAlphabetIndexRail(
    letters: List<Char>,
    available: Set<Char>,
    activeLetter: Char?,
    onSelect: (Char) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val select by rememberUpdatedState(onSelect)
    var pressedLetter by remember { mutableStateOf<Char?>(null) }
    val selected = pressedLetter ?: activeLetter
    val selectedIndex = letters.indexOf(selected)
    val usable = remember(letters, available) { letters.filter { it in available } }
    fun step(forward: Boolean): Boolean {
        if (!enabled) return false
        val index = usable.indexOf(selected)
        val next = if (forward) usable.getOrNull(index + 1) else usable.getOrNull(index - 1)
        return next?.let { select(it); true } ?: false
    }
    val colors = MaterialTheme.colorScheme
    val indexDescription = stringResource(R.string.screen_brand_index)
    val popularBrandsLabel = stringResource(R.string.screen_popular_brands)
    val previousLetterLabel = stringResource(R.string.screen_previous_letter)
    val nextLetterLabel = stringResource(R.string.screen_next_letter)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val slotHeight = 18.dp * density.fontScale.coerceAtMost(1.3f)
    val labelStyle = MaterialTheme.typography.labelSmall
    val cachedLayouts = remember(letters, labelStyle, measurer) { arrayOfNulls<List<TextLayoutResult>>(1) }

    Box(modifier.width(48.dp).heightIn(max = slotHeight * letters.size).fillMaxHeight()) {
        Canvas(Modifier.fillMaxSize()
            .drawWithCache {
                val railWidth = 24.dp.toPx()
                val outline = CircleShape.createOutline(Size(railWidth, size.height), layoutDirection, this)
                onDrawBehind {
                    translate((size.width - railWidth) / 2, 0f) { drawOutline(outline, colors.surfaceContainerHigh) }
                }
            }
            .semantics {
                if (!enabled) disabled()
                contentDescription = indexDescription
                stateDescription = selected?.toString() ?: popularBrandsLabel
                progressBarRangeInfo = ProgressBarRangeInfo(selectedIndex.coerceAtLeast(0).toFloat(),
                    0f..letters.lastIndex.toFloat(), letters.size - 2)
                setProgress { value ->
                    if (!enabled) return@setProgress false
                    val index = value.roundToInt().coerceIn(0, letters.lastIndex)
                    usable.minByOrNull { abs(letters.indexOf(it) - index) }?.let { select(it); true } ?: false
                }
                customActions = listOf(
                    CustomAccessibilityAction(previousLetterLabel) { step(false) },
                    CustomAccessibilityAction(nextLetterLabel) { step(true) })
            }
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) false else when (event.key) {
                    Key.DirectionDown, Key.DirectionRight -> step(true)
                    Key.DirectionUp, Key.DirectionLeft -> step(false)
                    Key.MoveHome -> usable.firstOrNull()?.let { select(it); true } ?: false
                    Key.MoveEnd -> usable.lastOrNull()?.let { select(it); true } ?: false
                    else -> false
                }
            }.focusable(enabled)
            .pointerInput(letters, available, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    var previous: Char? = null
                    fun selectAt(y: Float) {
                        val letter = letters[brandIndexAt(y, size.height, letters.size)]
                        if (letter in available && letter != previous) {
                            previous = letter
                            pressedLetter = letter
                            select(letter)
                            org.qinyan.rimoat.ui.HapticHelper.performSelection(haptic, context)
                        }
                    }
                    try {
                        selectAt(down.position.y)
                        do {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.pressed) selectAt(change.position.y)
                            change.consume()
                        } while (change.pressed)
                    } finally { pressedLetter = null }
                }
            }
        ) {
            val layouts = cachedLayouts[0] ?: letters.map { measurer.measure(it.toString(), labelStyle) }
                .also { cachedLayouts[0] = it }
            val step = size.height / letters.size
            val textHeight = layouts.maxOf { it.size.height }.toFloat()
            val stride = ceil(textHeight / step).toInt().coerceAtLeast(1)
            val selectedRadius = (textHeight / 2 + 1.dp.toPx()).coerceAtLeast(11.dp.toPx())
            letters.forEachIndexed { index, letter ->
                val center = Offset(size.width / 2, step * (index + 0.5f))
                val isSelected = index == selectedIndex
                if (isSelected) drawCircle(colors.primary, selectedRadius, center)
                // A short viewport or large font samples labels; every letter remains reachable by drag/accessibility.
                val nearSelected = selectedIndex >= 0 && abs(index - selectedIndex) * step < selectedRadius + textHeight / 2
                if (isSelected || (!nearSelected && (index % stride == 0 || index == letters.lastIndex))) {
                    val layout = layouts[index]
                    drawText(layout, color = when {
                        isSelected -> colors.onPrimary
                        letter in available -> colors.onSurfaceVariant
                        else -> colors.onSurfaceVariant.copy(alpha = 0.3f)
                    }, topLeft = Offset(center.x - layout.size.width / 2, center.y - layout.size.height / 2))
                } else if (!nearSelected) {
                    drawCircle(colors.onSurfaceVariant.copy(alpha = 0.3f), 1.dp.toPx(), center)
                }
            }
        }
        MotionPopup(
            value = pressedLetter,
            alignment = Alignment.CenterStart,
            offset = IntOffset(with(density) { (-64).dp.roundToPx() }, 0),
            properties = PopupProperties(focusable = false)
        ) { letter ->
            Surface(
                modifier = Modifier.requiredSize(56.dp).testTag("brand_index_bubble").clearAndSetSemantics { },
                color = colors.primaryContainer,
                shape = MaterialTheme.shapes.large
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(letter.toString(), style = MaterialTheme.typography.titleLarge,
                        color = colors.onPrimaryContainer)
                }
            }
        }
    }
}
