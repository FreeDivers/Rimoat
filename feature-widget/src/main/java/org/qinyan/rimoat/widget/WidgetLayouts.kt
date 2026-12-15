package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.rounded.*
import androidx.glance.*
import androidx.glance.appwidget.*
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import org.qinyan.rimoat.data.*

@Composable
internal fun SingleContent(id: Int, profile: RemoteProfile, config: WidgetConfiguration, state: WidgetSnapshot,
                          feedback: WidgetFeedback?, compact: Boolean, wide: Boolean) {
    val ac = profile.isWidgetDynamicAc
    val largeFont = LocalWidgetFontScale.current >= WidgetLayoutSpec.LargeFontScale
    val largeIdentity = !compact && wide && largeFont
    val showRoom = !(largeIdentity && ac && LocalSize.current.height < 208.dp)
    val identityHeight = when {
        largeIdentity && showRoom -> 80.dp
        largeIdentity -> 56.dp
        else -> 48.dp
    }
    val showTimer = ac && !compact && wide && (!largeFont || LocalSize.current.height >= WidgetLayoutSpec.TallHeight)
    val hasTimer = showTimer && widgetAcTimerRecordState(profile, state) !is AcTimerRecordState.None
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Column(GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
            Identity(profile, GlanceModifier.fillMaxWidth().height(identityHeight),
                compact = compact || !wide, showRoom = showRoom)
            if (!compact && ac) {
                Spacer(GlanceModifier.height(if (hasTimer) 4.dp else 8.dp))
                AcReading(profile, state, compact = true, showMode = wide, showTimer = showTimer)
            }
        }
        Spacer(GlanceModifier.width(8.dp))
        ShortcutIcon(id, config.shortcuts.first(), state, feedback?.busy == true || state.sending,
            primary = true, size = if (!compact && wide) 56.dp else 48.dp)
    }
}

@Composable
internal fun PanelContent(id: Int, config: WidgetConfiguration, state: WidgetSnapshot,
                         feedback: WidgetFeedback?, compact: Boolean, wide: Boolean) {
    val largeFont = LocalWidgetFontScale.current >= WidgetLayoutSpec.LargeFontScale
    val busy = feedback?.busy == true || state.sending
    val size = LocalSize.current
    val contentWidth = size.width.value - if (compact) 16 else 24
    val contentHeight = size.height.value - if (compact) 8 else 24
    val list = config.arrangement == WidgetArrangement.LIST || largeFont || config.shortcuts.size <= 2
    if (compact) {
        val capacity = if (wide && !largeFont) 2 else 1
        val overflow = config.shortcuts.size > capacity
        Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            config.shortcuts.take(capacity).forEachIndexed { index, shortcut ->
                if (index > 0) Spacer(GlanceModifier.width(8.dp))
                Box(GlanceModifier.defaultWeight()) {
                    PanelKey(id, shortcut, state, busy, list = true, showRemote = false,
                        showRoom = false, more = overflow && index == capacity - 1)
                }
            }
        }
    } else {
        val columns = if (list) 1 else ((contentWidth + 8) / 64).toInt().coerceIn(1, minOf(4, config.shortcuts.size))
        val commonRemote = config.shortcuts.map { it.remoteId }.distinct().singleOrNull()
            ?.let { remote -> state.profiles.firstOrNull { it.id == remote } }
        val heading = !list && commonRemote != null
        val showRemote = !list && commonRemote == null
        val rowHeight = if (list) (if (largeFont) 64 else 56) else if (showRemote) 96 else 80
        val rows = widgetCommandRows(config.shortcuts, columns, state.commands, state.profiles)
        val availableHeight = contentHeight - if (heading) 28 else 0
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            if (heading) {
                Text(commonRemote!!.name, style = TextStyle(color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                Spacer(GlanceModifier.height(8.dp))
            }
            if (rows.size * rowHeight <= availableHeight) {
                rows.forEach { row -> PanelRow(id, row, state, busy, list, showRemote, columns, rowHeight) }
            } else LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                rows.forEachIndexed { index, row -> item(itemId = index.toLong()) {
                    PanelRow(id, row, state, busy, list, showRemote, columns, rowHeight)
                } }
            }
        }
    }
}

@Composable
private fun PanelRow(id: Int, shortcuts: List<WidgetShortcut>, state: WidgetSnapshot, busy: Boolean,
                     list: Boolean, showRemote: Boolean, columns: Int, height: Int) {
    Row(GlanceModifier.fillMaxWidth().height(height.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(columns) { index ->
            if (index > 0) Spacer(GlanceModifier.width(8.dp))
            val shortcut = shortcuts.getOrNull(index)
            if (shortcut == null) Spacer(GlanceModifier.defaultWeight())
            else Box(GlanceModifier.defaultWeight()) { PanelKey(id, shortcut, state, busy, list, showRemote) }
        }
    }
}

@Composable
private fun PanelKey(id: Int, shortcut: WidgetShortcut, state: WidgetSnapshot, busy: Boolean,
                     list: Boolean, showRemote: Boolean, showRoom: Boolean = true, more: Boolean = false) {
    val context = LocalContext.current
    val profile = state.profiles.firstOrNull { it.id == shortcut.remoteId }
    if (list) {
        Row(GlanceModifier.fillMaxWidth().height(48.dp).widgetContainer(LocalWidgetSurfaces.current.container),
            verticalAlignment = Alignment.CenterVertically) {
            if (profile != null) Identity(profile, GlanceModifier.defaultWeight().fillMaxHeight().padding(start = 8.dp),
                compact = true, showRoom = showRoom)
            else Text(context.getString(R.string.widget_removed), modifier = GlanceModifier.defaultWeight().padding(start = 8.dp),
                style = TextStyle(color = GlanceTheme.colors.error, fontSize = 14.sp), maxLines = 1)
            Spacer(GlanceModifier.width(8.dp))
            if (more) MoreControls(nested = true) else ShortcutIcon(id, shortcut, state, busy, nested = true)
        }
    } else Column(GlanceModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val command = WidgetCommands.resolveCommand(profile, state.commands[shortcut.remoteId].orEmpty(), shortcut)
        ShortcutIcon(id, shortcut, state, busy)
        Spacer(GlanceModifier.height(4.dp))
        Text(command?.panelGridLabel(profile, context) ?: context.getString(R.string.widget_removed),
            modifier = GlanceModifier.fillMaxWidth(),
            style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                textAlign = androidx.glance.text.TextAlign.Center), maxLines = 1)
        if (showRemote && profile != null) Text(profile.name,
            modifier = GlanceModifier.fillMaxWidth(), style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 11.sp, textAlign = androidx.glance.text.TextAlign.Center), maxLines = 1)
    }
}

@Composable
internal fun DeviceContent(id: Int, profile: RemoteProfile, config: WidgetConfiguration, state: WidgetSnapshot,
                          feedback: WidgetFeedback?, compact: Boolean, wide: Boolean, tall: Boolean) {
    val context = LocalContext.current
    val ac = profile.isWidgetDynamicAc
    val largeFont = LocalWidgetFontScale.current >= WidgetLayoutSpec.LargeFontScale
    val hasTimer = ac && widgetAcTimerRecordState(profile, state) !is AcTimerRecordState.None
    val busy = feedback?.busy == true || state.sending
    val first = config.shortcuts.first()
    val rest = config.shortcuts.drop(1)
    val width = LocalSize.current.width.value - if (compact) 16 else 24
    val height = LocalSize.current.height.value - if (compact) 16 else 24
    val columns = ((width + 8) / 56).toInt().coerceIn(1, 5)
    if (compact) {
        Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight(), verticalAlignment = Alignment.CenterVertically) {
                if (!largeFont) Text(profile.name, style = TextStyle(color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                if (ac) AcReading(profile, state, compact = true, showMode = wide && !largeFont)
                else if (largeFont) Text(profile.name, style = TextStyle(color = GlanceTheme.colors.onSurface,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                else IndependentReading(profile, state, compact = true)
            }
            Spacer(GlanceModifier.width(8.dp))
            if (rest.isNotEmpty()) MoreControls(profile.id) else ShortcutIcon(id, first, state, busy, primary = true)
        }
    } else if (tall && !wide && !hasTimer && widgetCommandRows(rest, columns, state.commands, state.profiles).size <= 2) {
        // Keep the reading and both rows of common controls visible in narrow previews.
        Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            DeviceHeader(id, profile, first, state, busy, 48)
            Spacer(GlanceModifier.height(8.dp))
            Box(GlanceModifier.fillMaxWidth().height(48.dp).widgetContainer(LocalWidgetSurfaces.current.container),
                contentAlignment = Alignment.Center) {
                if (ac) AcReading(profile, state, compact = true) else IndependentReading(profile, state, compact = true)
            }
            widgetCommandRows(rest, columns, state.commands, state.profiles).forEach { row ->
                Spacer(GlanceModifier.height(8.dp))
                KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth().height(48.dp))
            }
        }
    } else if (!tall && !wide && (!largeFont || LocalSize.current.width < 224.dp)) {
        // At 160dp two 48dp keys plus a temperature cannot share one padded row.
        // Put the reading next to the primary key; keep secondary controls on their own row.
        // Taller two-column buckets (152x208) get a second key row instead of centering
        // one row inside the extra height.
        val timerPresentation = if (hasTimer) widgetAcTimerPresentation(profile, state, context, compact = true) else null
        val headerHeight = if (largeFont) 80 else 56
        val cardHeight = if (timerPresentation != null) headerHeight + (if (largeFont) 36 else 26) else headerHeight
        val available = height - cardHeight - if (rest.isEmpty()) 0 else 8
        val rowCount = if (rest.isEmpty()) 0 else ((available + 8) / 56).toInt().coerceIn(0, 2)
        val rows = widgetCommandRows(rest, columns, state.commands, state.profiles)
        val headerCard: @Composable (Boolean) -> Unit = { useMoreControls ->
            if (timerPresentation != null) {
                Column(GlanceModifier.fillMaxWidth().widgetContainer(LocalWidgetSurfaces.current.container)) {
                    Row(GlanceModifier.fillMaxWidth().height(headerHeight.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(GlanceModifier.defaultWeight().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(profile.name, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp,
                                fontWeight = FontWeight.Bold), maxLines = 1)
                            AcReading(profile, state, compact = true, showMode = false)
                        }
                        Spacer(GlanceModifier.width(8.dp))
                        if (useMoreControls) MoreControls(profile.id, nested = true)
                        else ShortcutIcon(id, first, state, busy, primary = true, nested = true)
                    }
                    AcTimerReadingRow(
                        timerPresentation,
                        GlanceModifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 6.dp)
                    )
                }
            } else {
                Row(GlanceModifier.fillMaxWidth().height(headerHeight.dp)
                    .widgetContainer(LocalWidgetSurfaces.current.container), verticalAlignment = Alignment.CenterVertically) {
                    Column(GlanceModifier.defaultWeight().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(profile.name, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp,
                            fontWeight = FontWeight.Bold), maxLines = 1)
                        if (ac) AcReading(profile, state, compact = true, showMode = false)
                        else IndependentReading(profile, state, compact = true)
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    if (useMoreControls) MoreControls(profile.id, nested = true)
                    else ShortcutIcon(id, first, state, busy, primary = true, nested = true)
                }
            }
        }
        if (timerPresentation != null && rowCount == 0 && rows.isNotEmpty()) {
            LazyColumn(GlanceModifier.fillMaxSize()) {
                item(itemId = 0) { headerCard(false) }
                rows.forEachIndexed { index, row ->
                    item(itemId = index.toLong() + 1) {
                        KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth().padding(top = 8.dp))
                    }
                }
            }
        } else Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            headerCard(rowCount == 0 && rest.isNotEmpty())
            if (rowCount > 0) {
                Spacer(GlanceModifier.height(8.dp))
                if (rows.size <= rowCount) rows.forEachIndexed { index, row ->
                    if (index > 0) Spacer(GlanceModifier.height(8.dp))
                    KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth())
                } else LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    rows.forEachIndexed { index, row -> item(itemId = index.toLong()) {
                        KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth().height(56.dp))
                    } }
                }
            }
        }
    } else {
        val narrowTall = tall && LocalSize.current.width < 224.dp
        val rows = widgetCommandRows(rest, columns, state.commands, state.profiles)
        val headerHeight = when {
            largeFont && tall && !narrowTall -> 80
            largeFont -> 56
            else -> 48
        }
        val readingHeight = when {
            largeFont && tall && hasTimer -> if (narrowTall) 92 else 116
            largeFont -> 56
            tall && ac && narrowTall -> if (hasTimer) 72 else 48
            tall && ac -> if (hasTimer) 112 else 88
            else -> 40
        }
        val needed = headerHeight + 12 + readingHeight + if (rows.isEmpty()) 0 else 12 + rows.size * 56
        if ((tall && needed > height) || (!tall && rest.size > 3)) {
            Column(GlanceModifier.fillMaxSize()) {
                DeviceHeader(id, profile, first, state, busy, headerHeight)
                Spacer(GlanceModifier.height(12.dp))
                LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
                    item(itemId = 0) {
                        Box(
                            GlanceModifier.fillMaxWidth()
                                .widgetContainer(LocalWidgetSurfaces.current.container)
                                .padding(
                                    horizontal = if (narrowTall) 6.dp else 12.dp,
                                    vertical = if (narrowTall && largeFont) 6.dp else 8.dp
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (ac) AcReading(
                                profile,
                                state,
                                compact = narrowTall,
                                expanded = !largeFont && !narrowTall,
                                showTimer = true
                            ) else IndependentReading(profile, state)
                        }
                    }
                    rows.forEachIndexed { index, row -> item(itemId = index.toLong() + 1) {
                        KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth().padding(top = 8.dp))
                    } }
                }
            }
        } else Column(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            DeviceHeader(id, profile, first, state, busy, headerHeight)
            if (!tall) {
                val showWideShortTimer = wide && !largeFont && hasTimer && rest.size <= 2
                Spacer(GlanceModifier.height(8.dp))
                Row(GlanceModifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(GlanceModifier.defaultWeight().fillMaxHeight().widgetContainer(LocalWidgetSurfaces.current.container),
                        contentAlignment = Alignment.Center) {
                        if (ac) AcReading(profile, state, compact = true, showMode = !largeFont, showTimer = showWideShortTimer)
                        else IndependentReading(profile, state, compact = true)
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    KeyRow(id, rest, state, busy)
                }
            } else {
                Spacer(GlanceModifier.height(12.dp))
                Box(GlanceModifier.fillMaxWidth().height(readingHeight.dp).widgetContainer(LocalWidgetSurfaces.current.container),
                    contentAlignment = Alignment.Center) {
                    if (ac) AcReading(
                        profile,
                        state,
                        compact = narrowTall,
                        expanded = !largeFont && !narrowTall,
                        showTimer = true
                    ) else IndependentReading(profile, state)
                }
                if (rows.isNotEmpty()) Spacer(GlanceModifier.height(12.dp))
                rows.forEach { row -> KeyRow(id, row, state, busy, GlanceModifier.fillMaxWidth().height(56.dp)) }
            }
        }
    }
}

@Composable
private fun DeviceHeader(id: Int, profile: RemoteProfile, first: WidgetShortcut, state: WidgetSnapshot,
                         busy: Boolean, height: Int) {
    Row(GlanceModifier.fillMaxWidth().height(height.dp), verticalAlignment = Alignment.CenterVertically) {
        Identity(profile, GlanceModifier.defaultWeight().fillMaxHeight(),
            compact = LocalSize.current.width < 224.dp || (LocalWidgetFontScale.current >= WidgetLayoutSpec.LargeFontScale && height < 56),
            showRoom = LocalWidgetFontScale.current < 1.5f || height >= 80)
        Spacer(GlanceModifier.width(8.dp))
        ShortcutIcon(id, first, state, busy, primary = true)
    }
}
