@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.text.NumberFormat
import org.qinyan.rimoat.data.update.AppRelease
import org.qinyan.rimoat.data.update.AppUpdateRepository
import org.qinyan.rimoat.data.update.ReleaseAsset
import org.qinyan.rimoat.data.update.UpdateFailure
import org.qinyan.rimoat.data.update.UpdateInstaller
import org.qinyan.rimoat.ui.components.ExpressiveCheckboxRow
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AppUpdateState
import org.qinyan.rimoat.ui.viewmodel.AppUpdateViewModel
import org.qinyan.rimoat.ui.viewmodel.UpdateErrorStage
import org.qinyan.rimoat.ui.viewmodel.UpdatePhase
import org.qinyan.rimoat.ui.viewmodel.defaultErrorStage

@Composable
internal fun appUpdateViewModel(): AppUpdateViewModel {
    val app = LocalContext.current.applicationContext
    return viewModel(factory = remember(app) {
        viewModelFactory { initializer { AppUpdateViewModel(AppUpdateRepository(app), createSavedStateHandle()) } }
    })
}

@Composable
internal fun AppUpdateHost(viewModel: AppUpdateViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.permissionResult(UpdateInstaller.allowed(context))
    }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        viewModel.installerReturned()
    }
    LifecycleResumeEffect(Unit) {
        viewModel.permissionResult(UpdateInstaller.allowed(context))
        onPauseOrDispose { }
    }
    LaunchedEffect(state.phase, state.minimized) {
        if (state.phase == UpdatePhase.READY && !state.minimized) {
            if (!UpdateInstaller.allowed(context)) viewModel.requirePermission()
            else try {
                val intent = UpdateInstaller.installIntent(context, checkNotNull(state.apk))
                viewModel.installing()
                installer.launch(intent)
            } catch (_: Exception) { viewModel.installationFailed() }
        }
    }
    AppUpdateDialog(state, viewModel.installedVersion,
        onCancel = viewModel::cancel,
        onCheck = viewModel::check,
        onDownload = viewModel::download,
        onInstall = viewModel::installAgain,
        onPermission = {
            try {
                viewModel.awaitingPermission()
                permission.launch(UpdateInstaller.permissionIntent(context))
            } catch (_: Exception) { viewModel.permissionUnavailable() }
        },
        onMinimize = viewModel::minimize,
        onRetryWithProxy = viewModel::retryWithProxy,
        modifier = modifier)
}

@Composable
internal fun AppUpdateDialog(
    state: AppUpdateState,
    installedVersion: String,
    onCancel: () -> Unit,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onPermission: () -> Unit,
    modifier: Modifier = Modifier,
    onMinimize: () -> Unit = {},
    onRetryWithProxy: (rememberConsent: Boolean) -> Unit = {},
) {
    if (state.phase == UpdatePhase.CLOSED || state.minimized) return
    val guardedPhase = state.phase in setOf(
        UpdatePhase.DOWNLOADING,
        UpdatePhase.READY,
        UpdatePhase.INSTALLING,
        UpdatePhase.DOWNLOADED,
    )
    var confirmCancel by remember { mutableStateOf(false) }
    var rememberProxyConsent by remember(state.phase, state.proxyConsentRequired, state.errorStage) {
        mutableStateOf(false)
    }
    LaunchedEffect(guardedPhase, state.minimized) {
        if (!guardedPhase || state.minimized) confirmCancel = false
    }
    val showProxyConsent = state.phase == UpdatePhase.ERROR &&
        state.proxyConsentRequired &&
        state.proxyHosts.isNotEmpty()
    val title = when (state.phase) {
        UpdatePhase.AVAILABLE -> R.string.update_title_available
        UpdatePhase.DOWNLOADING -> R.string.update_title_downloading
        UpdatePhase.PERMISSION, UpdatePhase.WAITING_PERMISSION -> R.string.update_title_permission
        UpdatePhase.READY, UpdatePhase.INSTALLING -> R.string.update_title_ready
        UpdatePhase.DOWNLOADED -> if (state.failure == UpdateFailure.INSTALLER) {
            R.string.update_title_error_install
        } else {
            R.string.update_title_ready
        }
        UpdatePhase.ERROR -> when (state.errorStage ?: state.failure?.defaultErrorStage() ?: UpdateErrorStage.CHECK) {
            UpdateErrorStage.CHECK -> R.string.update_title_error_check
            UpdateErrorStage.DOWNLOAD -> R.string.update_title_error_download
            UpdateErrorStage.VERIFY -> R.string.update_title_error_verify
            UpdateErrorStage.INSTALL -> R.string.update_title_error_install
        }
        else -> R.string.update_check
    }
    val action: Pair<Int, () -> Unit>? = when (state.phase) {
        UpdatePhase.AVAILABLE -> if (state.release?.asset != null) R.string.update_now to onDownload
            else R.string.update_retry to onCheck
        UpdatePhase.DOWNLOADING -> R.string.update_background_download to onMinimize
        UpdatePhase.ERROR -> if (showProxyConsent) {
            R.string.update_proxy_retry_action to { onRetryWithProxy(rememberProxyConsent) }
        } else {
            R.string.update_retry to if (state.release?.asset != null) onDownload else onCheck
        }
        UpdatePhase.PERMISSION -> R.string.update_open_settings to onPermission
        UpdatePhase.DOWNLOADED -> R.string.update_install to onInstall
        else -> null
    }
    val latestAction by rememberUpdatedState(action)
    val configuration = LocalConfiguration.current
    // Keep dialog window bounds fixed across phase transitions so expanding release notes
    // animates inside Compose instead of triggering per-frame WindowManager relayouts.
    val stableWindowHeight = (configuration.screenHeightDp.dp * 0.9f).coerceAtMost(660.dp)
    val fastFadeSpec = AppMotion.current.fastEffectsSpec<Float>()
    MotionAlertDialog(
        onDismissRequest = { if (guardedPhase) confirmCancel = true else onCancel() },
        modifier = modifier.testTag("app_update_dialog"),
        animateSize = false,
        stableWindowHeight = stableWindowHeight,
        properties = DialogProperties(dismissOnClickOutside = !guardedPhase),
        title = { Text(stringResource(title)) },
        text = {
            StateSwap(
                target = state,
                modifier = Modifier.fillMaxWidth(),
                contentKey = { it.phase to (it.phase == UpdatePhase.ERROR && it.proxyConsentRequired) },
                enterSpec = fastFadeSpec,
                crossfade = false,
                compact = true,
            ) { displayed ->
                UpdateDialogBody(
                    state = displayed,
                    installedVersion = installedVersion,
                    rememberProxyConsent = rememberProxyConsent,
                    onRememberProxyConsentChange = { rememberProxyConsent = it },
                )
            }
        },
        confirmButton = {
            StateFade(action?.first, enterSpec = fastFadeSpec, exitSpec = fastFadeSpec) { label ->
                label?.let {
                    Button(
                        onClick = {
                            val current = latestAction
                            if (current?.first == it) current.second()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(it))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
    if (confirmCancel && guardedPhase) {
        val downloading = state.phase == UpdatePhase.DOWNLOADING
        MotionAlertDialog(
            onDismissRequest = { confirmCancel = false },
            modifier = Modifier.testTag("app_update_cancel_confirm_dialog"),
            title = {
                Text(stringResource(
                    if (downloading) R.string.update_cancel_confirm_title_downloading
                    else R.string.update_cancel_confirm_title_ready
                ))
            },
            text = {
                Text(stringResource(
                    if (downloading) R.string.update_cancel_confirm_message_downloading
                    else R.string.update_cancel_confirm_message_ready
                ))
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmCancel = false
                        onCancel()
                    },
                    colors = expressiveDestructiveButtonColors(),
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.update_cancel_confirm_action)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmCancel = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(R.string.update_continue)) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun UpdateDialogBody(
    state: AppUpdateState,
    installedVersion: String,
    rememberProxyConsent: Boolean,
    onRememberProxyConsentChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val locale = configuration.locales[0]
    val languageTag = locale.toLanguageTag()
    val notes = remember(state.release, languageTag) {
        state.release?.notes(languageTag).orEmpty()
    }
    Column(
        modifier.fillMaxWidth().heightIn(max = (configuration.screenHeightDp * 0.55f).dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Spacing.large),
    ) {
        when (state.phase) {
            UpdatePhase.CHECKING -> {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.large)) {
                    LoadingIndicator(Modifier.size(48.dp).testTag("update_loading"))
                    StatusText(stringResource(R.string.update_checking))
                }
            }
            UpdatePhase.CURRENT -> StatusText(stringResource(R.string.update_current, installedVersion))
            UpdatePhase.AVAILABLE -> {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.compact)) {
                    Text(
                        state.release?.tag.orEmpty(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        stringResource(R.string.update_installed, installedVersion),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SelectionContainer {
                    Text(
                        notes.ifBlank { stringResource(R.string.update_no_notes) },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (state.release?.asset == null) StatusText(stringResource(R.string.update_error_no_apk), error = true)
            }
            UpdatePhase.DOWNLOADING -> {
                val fraction = if (state.totalBytes > 0) (state.downloadedBytes.toDouble() / state.totalBytes).coerceIn(0.0, 1.0).toFloat() else 0f
                val animated by animateFloatAsState(fraction, AppMotion.current.defaultEffectsSpec(), label = "DownloadProgress")
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.large)) {
                    LinearWavyProgressIndicator(progress = { animated }, modifier = Modifier.fillMaxWidth().testTag("update_progress"))
                    Text(
                        NumberFormat.getPercentInstance(locale).format(fraction.toDouble()),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        stringResource(
                            R.string.update_download_size,
                            Formatter.formatShortFileSize(context, state.downloadedBytes),
                            Formatter.formatShortFileSize(context, state.totalBytes),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    ExpandSection(visible = fraction >= 1f) {
                        StatusText(stringResource(R.string.update_verifying))
                    }
                }
            }
            UpdatePhase.PERMISSION, UpdatePhase.WAITING_PERMISSION -> StatusText(stringResource(R.string.update_permission_message))
            UpdatePhase.READY, UpdatePhase.INSTALLING -> StatusText(stringResource(R.string.update_opening_installer))
            UpdatePhase.DOWNLOADED -> StatusText(stringResource(R.string.update_downloaded))
            else -> Unit
        }
        InlineNotice(state.failure) { failure ->
            StatusText(stringResource(failure.messageResource()), error = true)
        }
        if (state.phase == UpdatePhase.ERROR && state.proxyConsentRequired && state.proxyHosts.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ExpressiveSurface.dialogCard,
                modifier = Modifier.fillMaxWidth().testTag("update_proxy_notice"),
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.large),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium),
                ) {
                    Text(
                        text = stringResource(R.string.update_proxy_prompt_message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.compact)) {
                        Text(
                            text = stringResource(R.string.update_proxy_hosts_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                        SelectionContainer {
                            Text(
                                text = state.proxyHosts.joinToString("\n"),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("update_proxy_hosts"),
                            )
                        }
                    }
                }
            }
            ExpressiveCheckboxRow(
                title = stringResource(R.string.update_proxy_remember),
                checked = rememberProxyConsent,
                onCheckedChange = onRememberProxyConsentChange,
                modifier = Modifier.testTag("update_proxy_remember"),
            )
        }
    }
}

@Composable
private fun StatusText(text: String, error: Boolean = false, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun UpdateFailure.messageResource(): Int = when (this) {
    UpdateFailure.CHECK_TIMEOUT -> R.string.update_error_timeout
    UpdateFailure.NETWORK -> R.string.update_error_network
    UpdateFailure.RATE_LIMIT -> R.string.update_error_rate_limit
    UpdateFailure.NO_RELEASE -> R.string.update_error_no_release
    UpdateFailure.INVALID_RELEASE -> R.string.update_error_release
    UpdateFailure.NO_APK -> R.string.update_error_no_apk
    UpdateFailure.DOWNLOAD -> R.string.update_error_download
    UpdateFailure.STORAGE -> R.string.update_error_storage
    UpdateFailure.INVALID_APK -> R.string.update_error_apk
    UpdateFailure.SIGNATURE -> R.string.update_error_signature
    UpdateFailure.PERMISSION -> R.string.update_error_permission
    UpdateFailure.INSTALLER -> R.string.update_error_installer
}

@Preview(locale = "zh", showBackground = true)
@Preview(locale = "en", uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun AppUpdatePreview() {
    IrRemoteTheme(dynamicColor = false) {
        AppUpdateDialog(AppUpdateState(UpdatePhase.AVAILABLE,
            AppRelease("v1.2.0", stringResource(R.string.update_check),
                ReleaseAsset("Rimoat-v1.2.0.apk", "", 32_000_000))), "1.1.0", {}, {}, {}, {}, {})
    }
}
