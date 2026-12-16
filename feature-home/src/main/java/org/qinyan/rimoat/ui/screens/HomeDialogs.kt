@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.learning.LearningReceiverDialog
import org.qinyan.rimoat.ui.learning.receiverTypes
import org.qinyan.rimoat.ui.screens.settings.BackupSavedDialog
import org.qinyan.rimoat.ui.screens.settings.ExportShareHelper
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormat
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormatDialog
import org.qinyan.rimoat.ui.screens.settings.hasExportableFlipperIrSignals
import org.qinyan.rimoat.ui.screens.settings.isDynamicCatalogAcWithoutStaticSignals
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

internal class HomeDialogs {
    var editingNameId by mutableStateOf<String?>(null)
        private set
    var editingRoomId by mutableStateOf<String?>(null)
        private set
    var editingApplianceTypeId by mutableStateOf<String?>(null)
        private set
    var pendingExportRemoteId by mutableStateOf<String?>(null)
    var showTransmitterSheet by mutableStateOf(false)
    var showReceiverDialog by mutableStateOf(false)

    fun editName(id: String?) {
        editingRoomId = null
        editingApplianceTypeId = null
        editingNameId = id
    }

    fun editRoom(id: String?) {
        editingNameId = null
        editingApplianceTypeId = null
        editingRoomId = id
    }

    fun editApplianceType(id: String?) {
        editingNameId = null
        editingRoomId = null
        editingApplianceTypeId = id
    }

    companion object {
        val Saver = listSaver<HomeDialogs, Any?>(
            save = {
                listOf(
                    it.editingNameId,
                    it.editingRoomId,
                    it.pendingExportRemoteId,
                    it.showTransmitterSheet,
                    it.showReceiverDialog,
                    it.editingApplianceTypeId
                )
            },
            restore = { values ->
                HomeDialogs().apply {
                    editingNameId = values[0] as String?
                    editingRoomId = values[1] as String?
                    pendingExportRemoteId = values[2] as String?
                    showTransmitterSheet = values[3] as Boolean
                    showReceiverDialog = values.getOrNull(4) as? Boolean ?: false
                    editingApplianceTypeId = values.getOrNull(5) as? String
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeDialogs.Render(
    viewModel: RemoteListViewModel,
    backupViewModel: BackupViewModel,
    screenActive: Boolean,
    allRemotes: List<RemoteProfile>,
    snackbar: SnackbarHostState
) {
    val context = LocalContext.current
    val errorAppMessage by viewModel.errorAppMessage.collectAsStateWithLifecycle()
    val editingKey = editingNameId?.let { "name:$it" }
        ?: editingRoomId?.let { "room:$it" }
        ?: editingApplianceTypeId?.let { "type:$it" }
    var editingError by remember(editingKey) { mutableStateOf<UiText?>(null) }
    var editingBusy by remember(editingKey) { mutableStateOf(false) }
    var exportFileName by rememberSaveable { mutableStateOf(remoteExportFileName("")) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportFormat by rememberSaveable { mutableStateOf(RemoteExportFormat.RIMOAT_JSON) }
    var exportedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var exportedMimeType by rememberSaveable { mutableStateOf("application/json") }
    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) backupViewModel.export(uri, exportId) {
            exportedMimeType = "application/json"
            exportedUri = uri.toString()
        }
    }
    val exportFlipperIrLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val targetId = exportId
        if (uri != null && targetId != null) backupViewModel.exportFlipperIr(uri, targetId) {
            exportedMimeType = "text/plain"
            exportedUri = uri.toString()
        }
    }
    val backupError by backupViewModel.errorAppMessage.collectAsStateWithLifecycle()
    val backupInlineError by backupViewModel.errorMessage.collectAsStateWithLifecycle()
    val pendingImport by backupViewModel.pendingImport.collectAsStateWithLifecycle()
    val transferBusy by backupViewModel.transferBusy.collectAsStateWithLifecycle()
    val storageError by viewModel.storageError.collectAsStateWithLifecycle()
    val activeError = errorAppMessage ?: backupError.takeIf { pendingImport == null } ?: storageError
    LaunchedEffect(screenActive, activeError, editingKey) {
        if (screenActive && editingKey == null) activeError?.let { appError ->
            val result = snackbar.showAppError(context, appError)
            if (result == SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> if (!backupViewModel.retryLastExport()) {
                        when (exportFormat) {
                            RemoteExportFormat.RIMOAT_JSON -> exportJsonLauncher.launch(exportFileName)
                            RemoteExportFormat.FLIPPER_IR -> exportFlipperIrLauncher.launch(exportFileName)
                        }
                    }
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
            when (appError) {
                errorAppMessage -> viewModel.clearError()
                backupError -> backupViewModel.clearError()
                storageError -> viewModel.clearStorageError()
                else -> Unit
            }
        }
    }

    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val deletedIds by viewModel.deletedIds.collectAsStateWithLifecycle()
    val trashedMessage = if (deletedIds.isNotEmpty()) {
        pluralStringResource(R.plurals.screen_trashed_remotes, deletedIds.size, deletedIds.size)
    } else {
        null
    }
    val undoLabel = stringResource(R.string.screen_undo)
    val transferMessage by backupViewModel.transferMessage.collectAsStateWithLifecycle()
    val displayedTransfer = transferMessage?.asString()

    LaunchedEffect(screenActive, deletedIds) {
        if (screenActive && deletedIds.isNotEmpty()) {
            val ids = deletedIds
            val message = trashedMessage ?: return@LaunchedEffect
            try {
                val result = snackbar.showSnackbar(
                    message, actionLabel = undoLabel, duration = SnackbarDuration.Long
                )
                if (result == SnackbarResult.ActionPerformed) viewModel.restoreDeleted(ids)
            } finally {
                // Do not replay a cancelled notice on return or consume a newer deletion.
                viewModel.consumeDeleted(ids)
            }
        }
    }
    LaunchedEffect(screenActive, transferMessage, displayedTransfer) {
        if (screenActive) transferMessage?.let {
            snackbar.showSnackbar(checkNotNull(displayedTransfer), duration = SnackbarDuration.Short)
            backupViewModel.clearTransferMessage()
        }
    }

    if (screenActive) {
        allRemotes.firstOrNull { it.id == editingNameId }?.let { profile ->
            RemoteEditNameDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editName(null) },
                onSave = { name ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateName(profile.id, name, onError = {
                        if (editingNameId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editName(null) }
                }
            )
        }
        allRemotes.firstOrNull { it.id == editingRoomId }?.let { profile ->
            RemoteEditRoomDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                rooms = rooms,
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editRoom(null) },
                onSave = { room ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateRoom(profile.id, room, onError = {
                        if (editingRoomId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editRoom(null) }
                }
            )
        }
        allRemotes.firstOrNull { it.id == editingApplianceTypeId }?.let { profile ->
            RemoteEditApplianceTypeDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editApplianceType(null) },
                onSave = { applianceType ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateApplianceType(profile.id, applianceType, onError = {
                        if (editingApplianceTypeId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editApplianceType(null) }
                }
            )
        }
        allRemotes.firstOrNull { it.id == pendingExportRemoteId }?.let { profile ->
            val shareChooserTitle = stringResource(R.string.screen_share_backup)
            val flipperIrEnabled = profile.hasExportableFlipperIrSignals()
            val flipperIrDisabledReason = if (profile.isDynamicCatalogAcWithoutStaticSignals()) {
                stringResource(R.string.home_share_flipper_ir_unavailable_dynamic_ac)
            } else {
                stringResource(R.string.migration_ir_export_no_signals)
            }
            RemoteExportFormatDialog(
                onDismiss = { pendingExportRemoteId = null },
                flipperIrEnabled = flipperIrEnabled,
                flipperIrDisabledReason = flipperIrDisabledReason,
                busy = transferBusy,
                onDirectShare = { chosenFormat ->
                    pendingExportRemoteId = null
                    exportId = profile.id
                    exportFormat = chosenFormat
                    exportFileName = remoteExportFileName(profile.name, chosenFormat)
                    val launchShare: (java.io.File, String) -> Unit = { file, mime ->
                        ExportShareHelper.launchDirectShare(
                            context = context,
                            file = file,
                            mimeType = mime,
                            chooserTitle = shareChooserTitle,
                            onError = backupViewModel::reportTransferError
                        )
                    }
                    when (chosenFormat) {
                        RemoteExportFormat.RIMOAT_JSON -> backupViewModel.prepareShareExport(
                            cacheDir = context.cacheDir,
                            id = profile.id,
                            fileName = exportFileName,
                            onReadyToShare = launchShare
                        )
                        RemoteExportFormat.FLIPPER_IR -> backupViewModel.prepareShareFlipperIr(
                            cacheDir = context.cacheDir,
                            id = profile.id,
                            fileName = exportFileName,
                            onReadyToShare = launchShare
                        )
                    }
                },
                onConfirm = { chosenFormat ->
                    pendingExportRemoteId = null
                    exportId = profile.id
                    exportFormat = chosenFormat
                    exportFileName = remoteExportFileName(profile.name, chosenFormat)
                    when (chosenFormat) {
                        RemoteExportFormat.RIMOAT_JSON -> exportJsonLauncher.launch(exportFileName)
                        RemoteExportFormat.FLIPPER_IR -> exportFlipperIrLauncher.launch(exportFileName)
                    }
                }
            )
        }
        exportedUri?.let { saved ->
            BackupSavedDialog(
                savedUri = saved,
                onDismiss = { exportedUri = null },
                onError = backupViewModel::reportTransferError,
                mimeType = exportedMimeType
            )
        }
        if (showTransmitterSheet) {
            TransmitterSelectionBottomSheet(
                transmitterManager = viewModel.transmitterManager,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = { showTransmitterSheet = false }
            )
        }
        if (showReceiverDialog) {
            val usbDevices by viewModel.transmitterManager.usbDevices.collectAsStateWithLifecycle()
            val receiverDevices = remember(usbDevices) {
                usbDevices.filter { it.transmitterType in receiverTypes }
            }
            LearningReceiverDialog(
                devices = receiverDevices,
                onPermission = viewModel.transmitterManager::requestUsbPermission,
                onUse = {
                    viewModel.setLearnerForceMockMode(false)
                    showReceiverDialog = false
                },
                onDismiss = { showReceiverDialog = false }
            )
        }
        pendingImport?.let { document ->
            MigrationImportDialog(
                document = document,
                existingIds = allRemotes.map { it.id }.toSet(),
                busy = transferBusy,
                onDismiss = backupViewModel::cancelImport,
                onImport = backupViewModel::commitImport,
                dynamicColorSupported = backupViewModel.isDynamicColorSupported,
                errorMessage = backupInlineError?.asString()
            )
        }
    }
}
