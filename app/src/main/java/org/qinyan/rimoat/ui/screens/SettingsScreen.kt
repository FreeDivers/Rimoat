@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.components.LocalSettingsRowMaxWidth
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.SettingsChoiceAction
import org.qinyan.rimoat.ui.components.SettingsExpandableCard
import org.qinyan.rimoat.ui.components.UpdateSettingsRow
import org.qinyan.rimoat.ui.components.SettingsValueRow
import org.qinyan.rimoat.ui.components.SettingsAction
import org.qinyan.rimoat.ui.components.ContentMaxWidth
import androidx.compose.material3.ripple
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.ui.viewmodel.UpdatePhase
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.asString
import kotlinx.coroutines.launch
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.components.shortLabelRes
import org.qinyan.rimoat.hardware.ChannelChoice
import org.qinyan.rimoat.ui.screens.settings.BackupExportResolutionDialog
import org.qinyan.rimoat.ui.screens.settings.BackupSavedDialog
import org.qinyan.rimoat.ui.screens.settings.BackupUndoImportDialog
import androidx.compose.material3.Switch
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.recordItems
import org.qinyan.rimoat.ui.components.replay
import org.qinyan.rimoat.ui.components.AutoRotateScreenIcon
import org.qinyan.rimoat.ui.components.ScreenRotationIcon
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberWideLayout
import androidx.compose.foundation.lazy.rememberLazyListState
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.BackupImportUndoStatus
import org.qinyan.rimoat.data.ExternalUsbPermissionMode
import org.qinyan.rimoat.data.HomeCardSubtitleMode
import org.qinyan.rimoat.data.ScreenRotationCondition
import org.qinyan.rimoat.data.ScreenRotationDirection
import org.qinyan.rimoat.data.ScreenRotationScope
import org.qinyan.rimoat.data.ShortcutSelectionMode
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.expandScrollAnchor
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollAnchor
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import org.qinyan.rimoat.ui.viewmodel.SettingsViewModel
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit, onLauncherShortcutsClick: () -> Unit = {}, onRoomsClick: () -> Unit = {}, onTrashClick: () -> Unit = {}, onAboutClick: () -> Unit = {},
    backupViewModel: org.qinyan.rimoat.ui.viewmodel.BackupViewModel,
    onLanguageChanged: () -> Unit = {},
    updateViewModel: org.qinyan.rimoat.ui.viewmodel.AppUpdateViewModel = appUpdateViewModel()) {
    val twoColumn = rememberWideLayout()
    val appearanceScroll = rememberLazyListState()
    val managementScroll = rememberLazyListState()
    val portraitScroll = rememberLazyListState()
    val screenActive = isLifecycleResumed()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val activity = remember(context) { context.findActivity() }
    var selectedLanguage by remember(configuration) {
        mutableStateOf(AppLanguage.choiceTag(AppLanguage.selectedTag(context)))
    }
    LifecycleResumeEffect(Unit) {
        selectedLanguage = AppLanguage.choiceTag(AppLanguage.selectedTag(context))
        onPauseOrDispose { }
    }
    val channelChoice by viewModel.transmitterManager.channelChoice.collectAsStateWithLifecycle()
    val useDynamicColor by viewModel.useDynamicColor.collectAsStateWithLifecycle()
    val colorMode by viewModel.colorMode.collectAsStateWithLifecycle()
    val pureBlackBackground by viewModel.pureBlackBackground.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by viewModel.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val rotationDirection by viewModel.rotationDirection.collectAsStateWithLifecycle()
    val autoRotateScreen by viewModel.autoRotateScreen.collectAsStateWithLifecycle()
    val rotationCondition by viewModel.rotationCondition.collectAsStateWithLifecycle()
    val rotationScope by viewModel.rotationScope.collectAsStateWithLifecycle()
    val suppressRotationPrompt by viewModel.suppressRotationPrompt.collectAsStateWithLifecycle()
    val externalUsbPermissionMode by viewModel.externalUsbPermissionMode.collectAsStateWithLifecycle()
    val volumeKeyMapping by viewModel.volumeKeyMapping.collectAsStateWithLifecycle()
    val openLastUsedRemoteOnLaunch by viewModel.openLastUsedRemoteOnLaunch.collectAsStateWithLifecycle()
    val shortcutMode by viewModel.shortcutMode.collectAsStateWithLifecycle()
    val manualShortcutIds by viewModel.manualShortcutIds.collectAsStateWithLifecycle()
    val errorMessage by backupViewModel.errorMessage.collectAsStateWithLifecycle()
    val errorAppMessage by backupViewModel.errorAppMessage.collectAsStateWithLifecycle()
    val transferMessage by backupViewModel.transferMessage.collectAsStateWithLifecycle()
    val displayedTransfer = transferMessage?.asString()
    val transferBusy by backupViewModel.transferBusy.collectAsStateWithLifecycle()
    val pendingImport by backupViewModel.pendingImport.collectAsStateWithLifecycle()
    val pendingExportResolution by backupViewModel.pendingExportResolution.collectAsStateWithLifecycle()
    val undoImportStatus by backupViewModel.undoImportStatus.collectAsStateWithLifecycle()
    val pendingUndoImport by backupViewModel.pendingUndoImport.collectAsStateWithLifecycle()
    val allRemotes by backupViewModel.allRemotes.collectAsStateWithLifecycle()
    val updateState by updateViewModel.state.collectAsStateWithLifecycle()
    var showIrFormats by rememberSaveable { mutableStateOf(false) }
    var showTransmitterSheet by rememberSaveable { mutableStateOf(false) }
    var rotationExpanded by rememberSaveable { mutableStateOf(false) }
    var backupExpanded by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var exportedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOptionIdForPicker by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) backupViewModel.export(uri, id = null, includePreferences = true) { exportedUri = uri.toString() }
    }
    val exportOptionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val optionId = pendingOptionIdForPicker
        pendingOptionIdForPicker = null
        val option = optionId?.let { id ->
            backupViewModel.pendingExportResolution.value?.blocked?.options?.firstOrNull { it.id == id }
        }
        if (uri != null && option != null) {
            backupViewModel.exportOption(uri, option) { saved -> exportedUri = saved }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backupViewModel.readImport(uri)
    }

    val irImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backupViewModel.readInfraredImport(uri)
    }

    // Only the interactive page consumes its feedback during transitions.
    val activeError = if (pendingImport == null && pendingExportResolution == null && pendingUndoImport == null) {
        errorAppMessage ?: errorMessage?.let { org.qinyan.rimoat.i18n.AppError.Resource(it) }
    } else null
    LaunchedEffect(screenActive, activeError) {
        if (screenActive) activeError?.let { appError ->
            val result = snackbar.showAppError(context, appError)
            if (result == SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> if (!backupViewModel.retryLastExport()) {
                        exportLauncher.launch("Rimoat-backup.json")
                    }
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
            backupViewModel.clearError()
        }
    }
    LaunchedEffect(screenActive, transferMessage, displayedTransfer) {
        if (screenActive) transferMessage?.let {
            snackbar.showSnackbar(checkNotNull(displayedTransfer), duration = SnackbarDuration.Long)
            backupViewModel.clearTransferMessage()
        }
    }

    val scrollBehavior = rememberContentTopAppBarScrollBehavior(portraitScroll, enabled = !twoColumn)

    ProvideExpressiveCanvas {
    Scaffold(
        modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
        containerColor = ExpressiveSurface.canvas,
        topBar = {
            ExpressivePageTopBar(
                title = stringResource(R.string.settings_title),
                wide = twoColumn,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.common_back), onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                }
            )
        },
        snackbarHost = { AppSnackbarHost(snackbar) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ExpandSection(visible = transferBusy) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            ProvideStandardMotionScheme {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val portraitRowWidth = (minOf(maxWidth, ContentMaxWidth) - 32.dp).coerceAtLeast(0.dp)
                val settingsItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                item("appearance") { SettingsSection(stringResource(R.string.settings_group_appearance)) {
                    item { index, count ->
                        val colorModeChoices = SettingsColorModeChoices
                        val selectedColorMode = colorModeChoices.indexOfFirst { it.first == colorMode }.coerceAtLeast(0)
                        SettingsChoiceAction(
                            title = stringResource(R.string.settings_color_mode),
                            icon = Icons.Rounded.Brightness6,
                            value = stringResource(colorModeChoices[selectedColorMode].second),
                            options = colorModeChoices.map { (_, label) -> stringResource(label) },
                            selectedIndex = selectedColorMode,
                            onSelected = { selected -> viewModel.setColorMode(colorModeChoices[selected].first) },
                            index = index,
                            count = count
                        )
                    }
                    item { index, count ->
                        val themeOptions = listOf(
                            stringResource(R.string.theme_default_green),
                            stringResource(R.string.theme_dynamic)
                        )
                        SettingsChoiceAction(
                            title = stringResource(R.string.settings_theme),
                            icon = Icons.Rounded.Palette,
                            value = themeOptions[if (useDynamicColor) 1 else 0],
                            options = themeOptions,
                            selectedIndex = if (useDynamicColor) 1 else 0,
                            optionEnabled = { selected -> selected == 0 || viewModel.isDynamicColorSupported },
                            onSelected = { selected -> viewModel.setUseDynamicColor(selected == 1) },
                            index = index,
                            count = count
                        )
                    }
                    item(visible = colorMode != AppColorMode.LIGHT) { index, count ->
                        ExpressiveSegmentedListItem(
                            index = index,
                            count = count,
                            onClick = { viewModel.setPureBlackBackground(!pureBlackBackground) },
                            role = Role.Switch,
                            minHeight = 64.dp,
                            modifier = Modifier.semantics {
                                toggleableState = ToggleableState(pureBlackBackground)
                            },
                            headlineContent = { Text(stringResource(R.string.settings_switch_pure_black)) },
                            leadingContent = {
                                Icon(Icons.Rounded.DarkMode, null, Modifier.size(24.dp))
                            },
                            trailingContent = { Switch(checked = pureBlackBackground, onCheckedChange = null) }
                        )
                    }
                    item { index, count ->
                        val languageChoices = SettingsLanguageChoices
                        SettingsChoiceAction(
                            title = stringResource(R.string.settings_language),
                            icon = Icons.Rounded.Language,
                            value = stringResource(languageChoices.firstOrNull { (tag, _) ->
                                selectedLanguage == tag
                            }?.second ?: R.string.language_system),
                            options = languageChoices.map { (_, label) -> stringResource(label) },
                            selectedIndex = languageChoices.indexOfFirst { (tag, _) ->
                                selectedLanguage == tag
                            }.coerceAtLeast(0),
                            onSelected = { selected ->
                                activity?.let {
                                    AppLanguage.set(it, languageChoices[selected].first)
                                    // The selected option can change even when the effective language stays the same.
                                    selectedLanguage = languageChoices[selected].first
                                    onLanguageChanged()
                                }
                            },
                            index = index,
                            count = count
                        )
                    }
                    item { index, count ->
                        val subtitleChoices = SettingsHomeCardSubtitleChoices
                        val selectedSubtitle = subtitleChoices.indexOfFirst { it.first == homeCardSubtitleMode }.coerceAtLeast(0)
                        SettingsChoiceAction(
                            title = stringResource(R.string.settings_home_card_subtitle),
                            icon = Icons.Rounded.Subtitles,
                            value = stringResource(subtitleChoices[selectedSubtitle].second),
                            options = subtitleChoices.map { (_, label) -> stringResource(label) },
                            selectedIndex = selectedSubtitle,
                            onSelected = { selected -> viewModel.setHomeCardSubtitleMode(subtitleChoices[selected].first) },
                            index = index,
                            count = count
                        )
                    }
                } }
                item("controls") { SettingsSection(stringResource(R.string.settings_group_controls)) {
                    item { index, count ->
                        SettingsValueRow(
                            title = stringResource(R.string.control_ir_channel),
                            icon = Icons.Rounded.SettingsInputAntenna,
                            value = currentTransmitterLabel(channelChoice),
                            trailingIcon = Icons.Rounded.ChevronRight,
                            trailingIconSize = 24.dp,
                            enabled = screenActive,
                            onClick = { showTransmitterSheet = true },
                            index = index,
                            count = count
                        )
                    }
                    item { index, count ->
                        val rotationInteraction = remember { MutableInteractionSource() }
                        SettingsExpandableCard(
                            title = stringResource(R.string.settings_group_rotation),
                            icon = ScreenRotationIcon,
                            summary = stringResource(
                                if (autoRotateScreen) R.string.control_toggle_on else R.string.control_toggle_off
                            ),
                            expanded = rotationExpanded,
                            onToggle = { rotationExpanded = !rotationExpanded },
                            enabled = screenActive,
                            index = index,
                            count = count
                        ) {
                            val rotationAnchor = rememberExpandScrollAnchor()
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                            )
                            val directionChoices = SettingsDirectionChoices
                            val selectedDirection = directionChoices.indexOfFirst { it.first == rotationDirection }.coerceAtLeast(0)
                            SettingsChoiceAction(
                                title = stringResource(R.string.settings_rotation_direction),
                                icon = ScreenRotationIcon,
                                value = stringResource(directionChoices[selectedDirection].second),
                                options = directionChoices.map { (_, label) -> stringResource(label) },
                                selectedIndex = selectedDirection,
                                onSelected = { selected -> viewModel.setRotationDirection(directionChoices[selected].first) },
                                segmented = false
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                            )
                            ListItem(
                                modifier = Modifier.expandScrollAnchor(rotationAnchor).toggleable(
                                    value = autoRotateScreen,
                                    interactionSource = rotationInteraction,
                                    indication = ripple(),
                                    enabled = screenActive,
                                    role = Role.Switch,
                                    onValueChange = viewModel::setAutoRotateScreen
                                ).heightIn(min = 64.dp),
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                headlineContent = { Text(stringResource(R.string.settings_auto_rotate_screen)) },
                                leadingContent = {
                                    Icon(AutoRotateScreenIcon, null, Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                },
                                trailingContent = { Switch(checked = autoRotateScreen, onCheckedChange = null) }
                            )
                            ExpandSection(visible = autoRotateScreen, revealOnExpand = true, anchor = rotationAnchor) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                                    )
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = if (ExpressiveSurface.isDark) {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerLow
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 12.dp)
                                    ) {
                                        val parentRowWidth = LocalSettingsRowMaxWidth.current
                                        val nestedRowWidth = if (parentRowWidth != androidx.compose.ui.unit.Dp.Unspecified) {
                                            (parentRowWidth - 28.dp).coerceAtLeast(0.dp)
                                        } else androidx.compose.ui.unit.Dp.Unspecified
                                        CompositionLocalProvider(LocalSettingsRowMaxWidth provides nestedRowWidth) {
                                            Column(Modifier.fillMaxWidth()) {
                                                val conditionChoices = SettingsConditionChoices
                                                val selectedCondition = conditionChoices.indexOfFirst { it.first == rotationCondition }.coerceAtLeast(0)
                                                SettingsChoiceAction(
                                                    title = stringResource(R.string.settings_rotation_condition),
                                                    icon = Icons.Rounded.Usb,
                                                    value = stringResource(conditionChoices[selectedCondition].second),
                                                    options = conditionChoices.map { (_, label) -> stringResource(label) },
                                                    selectedIndex = selectedCondition,
                                                    onSelected = { selected -> viewModel.setRotationCondition(conditionChoices[selected].first) },
                                                    segmented = false,
                                                    titleStyle = MaterialTheme.typography.bodyMedium
                                                )
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 16.dp),
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                                )
                                                val scopeChoices = SettingsScopeChoices
                                                val selectedScope = scopeChoices.indexOfFirst { it.first == rotationScope }.coerceAtLeast(0)
                                                SettingsChoiceAction(
                                                    title = stringResource(R.string.settings_rotation_scope),
                                                    icon = Icons.Rounded.Devices,
                                                    value = stringResource(scopeChoices[selectedScope].second),
                                                    options = scopeChoices.map { (_, label) -> stringResource(label) },
                                                    selectedIndex = selectedScope,
                                                    onSelected = { selected -> viewModel.setRotationScope(scopeChoices[selected].first) },
                                                    segmented = false,
                                                    titleStyle = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            ExpandSection(visible = !autoRotateScreen) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                                    )
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = if (ExpressiveSurface.isDark) {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainerLow
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 12.dp)
                                    ) {
                                        val promptEnabled = !suppressRotationPrompt
                                        ListItem(
                                            modifier = Modifier.toggleable(
                                                value = promptEnabled,
                                                enabled = screenActive,
                                                role = Role.Switch,
                                                onValueChange = { enabled ->
                                                    viewModel.setSuppressRotationPrompt(!enabled)
                                                }
                                            ).heightIn(min = 64.dp),
                                            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                            headlineContent = {
                                                Text(
                                                    text = stringResource(R.string.settings_rotation_external_prompt),
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            },
                                            leadingContent = {
                                                Icon(
                                                    Icons.Rounded.Usb,
                                                    null,
                                                    Modifier.size(24.dp),
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            },
                                            trailingContent = {
                                                Switch(checked = promptEnabled, onCheckedChange = null)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item { index, count ->
                        ExpressiveSegmentedListItem(
                            index = index,
                            count = count,
                            onClick = { viewModel.setVolumeKeyMapping(!volumeKeyMapping) },
                            role = Role.Switch,
                            minHeight = 64.dp,
                            modifier = Modifier.semantics {
                                toggleableState = ToggleableState(volumeKeyMapping)
                            },
                            headlineContent = { Text(stringResource(R.string.settings_volume_key_mapping)) },
                            leadingContent = {
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(24.dp))
                            },
                            trailingContent = { Switch(checked = volumeKeyMapping, onCheckedChange = null) }
                        )
                    }
                    item { index, count ->
                        val activeRemoteIds = remember(allRemotes) { allRemotes.mapTo(mutableSetOf()) { it.id } }
                        val selectedShortcutCount = remember(manualShortcutIds, activeRemoteIds) {
                            manualShortcutIds.count { it in activeRemoteIds }
                        }
                        val shortcutSummary = when (shortcutMode) {
                            ShortcutSelectionMode.AUTO -> stringResource(R.string.settings_launcher_shortcuts_mode_auto)
                            ShortcutSelectionMode.MANUAL -> if (selectedShortcutCount == 0) {
                                stringResource(R.string.settings_launcher_shortcuts_none)
                            } else {
                                pluralStringResource(
                                    R.plurals.settings_launcher_shortcuts_selected_count,
                                    selectedShortcutCount,
                                    selectedShortcutCount
                                )
                            }
                        }
                        SettingsValueRow(
                            title = stringResource(R.string.settings_launcher_shortcuts),
                            icon = Icons.Rounded.AppShortcut,
                            value = shortcutSummary,
                            trailingIcon = Icons.Rounded.ChevronRight,
                            trailingIconSize = 24.dp,
                            enabled = screenActive,
                            onClick = onLauncherShortcutsClick,
                            index = index,
                            count = count
                        )
                    }
                    item { index, count ->
                        ExpressiveSegmentedListItem(
                            index = index,
                            count = count,
                            onClick = { viewModel.setOpenLastUsedRemoteOnLaunch(!openLastUsedRemoteOnLaunch) },
                            role = Role.Switch,
                            minHeight = 64.dp,
                            modifier = Modifier.semantics {
                                toggleableState = ToggleableState(openLastUsedRemoteOnLaunch)
                            },
                            headlineContent = { Text(stringResource(R.string.settings_open_last_remote_on_launch)) },
                            leadingContent = {
                                Icon(Icons.Rounded.History, null, Modifier.size(24.dp))
                            },
                            trailingContent = { Switch(checked = openLastUsedRemoteOnLaunch, onCheckedChange = null) }
                        )
                    }
                } }
                item("management") { SettingsSection(stringResource(R.string.settings_group_management)) {
                    item { index, count ->
                        SettingsAction(stringResource(R.string.settings_rooms), Icons.Rounded.MeetingRoom, index = index, count = count, onClick = onRoomsClick)
                    }
                    item { index, count ->
                        SettingsAction(stringResource(R.string.settings_trash), Icons.Rounded.Delete, index = index, count = count, onClick = onTrashClick)
                    }
                    item { index, count ->
                        val canUndoImport = undoImportStatus is BackupImportUndoStatus.Available
                        SettingsExpandableCard(
                            title = stringResource(R.string.settings_group_data),
                            icon = Icons.Rounded.SwapVert,
                            expanded = backupExpanded,
                            onToggle = { backupExpanded = !backupExpanded },
                            enabled = screenActive,
                            index = index,
                            count = count
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
                                )
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = if (ExpressiveSurface.isDark) {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 12.dp)
                                ) {
                                    Column(Modifier.fillMaxWidth()) {
                                        SettingsAction(
                                            title = stringResource(R.string.settings_backup_all),
                                            icon = Icons.Rounded.FileUpload,
                                            enabled = !transferBusy,
                                            segmented = false,
                                            titleStyle = MaterialTheme.typography.bodyMedium,
                                            onClick = { exportLauncher.launch("Rimoat-backup.json") }
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                        )
                                        SettingsAction(
                                            title = stringResource(R.string.settings_import_backup),
                                            icon = Icons.Rounded.FileDownload,
                                            enabled = !transferBusy,
                                            segmented = false,
                                            titleStyle = MaterialTheme.typography.bodyMedium,
                                            onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                        )
                                        SettingsAction(
                                            title = stringResource(R.string.migration_ir_import),
                                            icon = Icons.Rounded.SettingsRemote,
                                            enabled = !transferBusy,
                                            segmented = false,
                                            titleStyle = MaterialTheme.typography.bodyMedium,
                                            onClick = { showIrFormats = true }
                                        )
                                        if (canUndoImport) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                                            )
                                            SettingsAction(
                                                title = stringResource(R.string.backup_undo_action_title),
                                                icon = Icons.AutoMirrored.Rounded.Undo,
                                                enabled = !transferBusy,
                                                segmented = false,
                                                titleStyle = MaterialTheme.typography.bodyMedium,
                                                onClick = backupViewModel::requestUndoLastImport
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } }
                item("application") { SettingsSection(stringResource(R.string.settings_group_application)) {
                    item { index, count ->
                        UpdateSettingsRow(
                            updateState = updateState,
                            index = index,
                            count = count,
                            onClick = {
                                if (updateState.minimized && updateState.phase != UpdatePhase.CLOSED) {
                                    updateViewModel.resume()
                                } else {
                                    updateViewModel.check()
                                }
                            },
                        )
                    }
                    item { index, count ->
                        SettingsAction(stringResource(R.string.settings_about), Icons.Rounded.Info, index = index, count = count, onClick = onAboutClick)
                    }
                } }
                }
                if (twoColumn) {
                    val sections = recordItems(settingsItems)
                    val left = listOf("appearance", "management").flatMap { key -> sections.filter { it.key == key } }
                    val right = listOf("controls", "application").flatMap { key -> sections.filter { it.key == key } }
                    TwoPaneLayout(primary = {
                        val primaryHost = rememberExpandScrollHost(appearanceScroll, topMargin = 8.dp, bottomMargin = 16.dp)
                        ProvideExpandScrollHost(primaryHost) {
                            LazyColumn(Modifier.fillMaxSize().expandScrollViewport(primaryHost), state = appearanceScroll,
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp)) { replay(left) }
                        }
                    }, secondary = {
                        val secondaryHost = rememberExpandScrollHost(managementScroll, topMargin = 8.dp, bottomMargin = 16.dp)
                        ProvideExpandScrollHost(secondaryHost) {
                            LazyColumn(Modifier.fillMaxSize().expandScrollViewport(secondaryHost), state = managementScroll,
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp)) { replay(right) }
                        }
                    })
                } else {
                    val portraitHost = rememberExpandScrollHost(portraitScroll, topMargin = 8.dp, bottomMargin = 24.dp)
                    CompositionLocalProvider(LocalSettingsRowMaxWidth provides portraitRowWidth) {
                        ProvideExpandScrollHost(portraitHost) {
                            LazyColumn(
                                Modifier.contentWidth().expandScrollViewport(portraitHost),
                                state = portraitScroll,
                                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                                content = settingsItems
                            )
                        }
                    }
                }
            }
            }
        }
    }

    AppUpdateHost(updateViewModel, showDialog = screenActive)

    if (screenActive) {
        pendingImport?.let { document ->
            MigrationImportDialog(document, allRemotes.map { it.id }.toSet(), transferBusy,
                onDismiss = backupViewModel::cancelImport, onImport = backupViewModel::commitImport,
                dynamicColorSupported = viewModel.isDynamicColorSupported,
                errorMessage = errorMessage?.asString())
        }
        if (showIrFormats) MotionAlertDialog(onDismissRequest = { showIrFormats = false },
            title = { Text(stringResource(R.string.migration_ir_import)) },
            text = {
                Text(
                    stringResource(R.string.migration_ir_formats),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { showIrFormats = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) { Text(stringResource(R.string.cancel)) }
            },
            confirmButton = {
                Button(
                    onClick = { showIrFormats = false; irImportLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.migration_choose_file))
                }
            })
        exportedUri?.let { saved ->
            BackupSavedDialog(saved, onDismiss = { exportedUri = null }, onError = backupViewModel::reportTransferError)
        }
        pendingExportResolution?.let { resolution ->
            BackupExportResolutionDialog(
                resolution = resolution,
                busy = transferBusy,
                onDismiss = backupViewModel::dismissExportResolution,
                onExportOption = { option ->
                    pendingOptionIdForPicker = option.id
                    exportOptionLauncher.launch(option.suggestedFileName)
                },
                onReload = if (resolution.blocked.unreadableRecords.isNotEmpty() || resolution.blocked.options.isEmpty()) {
                    {
                        backupViewModel.reloadAndRecheckExport {
                            exportLauncher.launch("Rimoat-backup.json")
                        }
                    }
                } else null
            )
        }
        pendingUndoImport?.let { pending ->
            BackupUndoImportDialog(
                pending = pending,
                busy = transferBusy,
                onDismiss = backupViewModel::dismissUndoImport,
                onConfirm = backupViewModel::confirmUndoLastImport
            )
        }
        if (showTransmitterSheet) {
            TransmitterSelectionBottomSheet(
                transmitterManager = viewModel.transmitterManager,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = { showTransmitterSheet = false },
                extraSettings = {
                    val choices = ExternalUsbPermissionMode.entries
                    val labels = choices.map { mode ->
                        stringResource(
                            when (mode) {
                                ExternalUsbPermissionMode.ASK_EVERY_TIME -> R.string.settings_usb_permission_ask_every_time
                                ExternalUsbPermissionMode.AUTO_REQUEST -> R.string.settings_usb_permission_auto_request
                                ExternalUsbPermissionMode.NEVER_ASK -> R.string.settings_usb_permission_never_ask
                            }
                        )
                    }
                    SectionHeader(
                        text = stringResource(R.string.settings_usb_permission_section),
                        modifier = Modifier.padding(start = 4.dp, top = 8.dp)
                    )
                    SettingsChoiceAction(
                        title = stringResource(R.string.settings_usb_permission_mode),
                        icon = Icons.Rounded.Usb,
                        value = labels[externalUsbPermissionMode.ordinal],
                        options = labels,
                        selectedIndex = externalUsbPermissionMode.ordinal,
                        onSelected = { viewModel.setExternalUsbPermissionMode(choices[it]) },
                        containerColor = ExpressiveSurface.sheetCard,
                        index = 0,
                        count = 1
                    )
                }
            )
        }
    }
    }
}

private val SettingsColorModeChoices = listOf(
    AppColorMode.SYSTEM to R.string.color_mode_system,
    AppColorMode.LIGHT to R.string.color_mode_light,
    AppColorMode.DARK to R.string.color_mode_dark
)

private val SettingsLanguageChoices = listOf(
    "" to R.string.language_system,
    "zh-CN" to R.string.language_chinese,
    "zh-Hant" to R.string.settings_language_traditional_chinese,
    "en" to R.string.language_english,
    "ja" to R.string.language_japanese
)

private val SettingsDirectionChoices = listOf(
    ScreenRotationDirection.REVERSE_PORTRAIT to R.string.rotation_direction_reverse_portrait,
    ScreenRotationDirection.SENSOR_PORTRAIT to R.string.rotation_direction_sensor_portrait,
    ScreenRotationDirection.LANDSCAPE to R.string.rotation_direction_landscape,
    ScreenRotationDirection.REVERSE_LANDSCAPE to R.string.rotation_direction_reverse_landscape
)

private val SettingsConditionChoices = listOf(
    ScreenRotationCondition.EXTERNAL_ONLY to R.string.rotation_condition_external_only,
    ScreenRotationCondition.ALWAYS to R.string.rotation_condition_always
)

private val SettingsScopeChoices = listOf(
    ScreenRotationScope.REMOTE_AND_MATCHING to R.string.rotation_scope_remote_and_matching,
    ScreenRotationScope.ALL_SCREENS to R.string.rotation_scope_all_screens
)

private val SettingsHomeCardSubtitleChoices = listOf(
    HomeCardSubtitleMode.ROOM_AND_BRAND to R.string.home_card_subtitle_room_and_brand,
    HomeCardSubtitleMode.ROOM_ONLY to R.string.home_card_subtitle_room_only,
    HomeCardSubtitleMode.BRAND_ONLY to R.string.home_card_subtitle_brand_only,
    HomeCardSubtitleMode.NONE to R.string.home_card_subtitle_none
)

@Composable
private fun currentTransmitterLabel(choice: ChannelChoice): String = stringResource(when (choice) {
    ChannelChoice.Auto -> R.string.control_auto_select
    ChannelChoice.Demo -> R.string.control_demo_mode
    is ChannelChoice.Hardware -> choice.type.shortLabelRes()
})

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
