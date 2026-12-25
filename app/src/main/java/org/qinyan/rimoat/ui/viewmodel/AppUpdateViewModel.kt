package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.qinyan.rimoat.data.update.AppRelease
import org.qinyan.rimoat.data.update.ReleaseVersion
import org.qinyan.rimoat.data.update.UpdateException
import org.qinyan.rimoat.data.update.UpdateFailure
import org.qinyan.rimoat.data.update.UpdateRepository
import org.qinyan.rimoat.data.update.UpdateRoute

internal enum class UpdatePhase {
    CLOSED, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, READY, PERMISSION, WAITING_PERMISSION,
    INSTALLING, DOWNLOADED, ERROR,
}

internal enum class UpdateErrorStage {
    CHECK, DOWNLOAD, VERIFY, INSTALL,
}

internal fun UpdateFailure.defaultErrorStage(): UpdateErrorStage = when (this) {
    UpdateFailure.CHECK_TIMEOUT, UpdateFailure.NO_RELEASE, UpdateFailure.INVALID_RELEASE,
    UpdateFailure.NETWORK, UpdateFailure.RATE_LIMIT -> UpdateErrorStage.CHECK
    UpdateFailure.NO_APK, UpdateFailure.DOWNLOAD, UpdateFailure.STORAGE -> UpdateErrorStage.DOWNLOAD
    UpdateFailure.INVALID_APK, UpdateFailure.SIGNATURE -> UpdateErrorStage.VERIFY
    UpdateFailure.PERMISSION, UpdateFailure.INSTALLER -> UpdateErrorStage.INSTALL
}

internal data class AppUpdateState(
    val phase: UpdatePhase = UpdatePhase.CLOSED,
    val release: AppRelease? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val apk: File? = null,
    val failure: UpdateFailure? = null,
    val errorStage: UpdateErrorStage? = failure?.defaultErrorStage(),
    val minimized: Boolean = false,
    val proxyConsentRequired: Boolean = false,
    val proxyHosts: List<String> = emptyList(),
)

internal class AppUpdateViewModel(
    private val repository: UpdateRepository,
    private val savedState: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    val installedVersion = repository.installedVersion
    private val mutableState = MutableStateFlow(AppUpdateState())
    val state = mutableState.asStateFlow()
    private var operation: Job? = null
    private var restoreJob: Job? = null
    private var verifyJob: Job? = null
    private var pendingPermissionResult: Boolean? = null
    private var generation = 0

    init {
        startRestore()
    }

    private fun clearSavedUpdate(file: File? = null) {
        file?.delete()
        savedState.remove<String>("update_apk")
        savedState.remove<String>("update_tag")
        savedState.remove<Boolean>("update_waiting")
    }

    private fun clearStaleCachedUpdate(file: File?, failure: UpdateFailure) {
        clearSavedUpdate(file)
        mutableState.value = AppUpdateState(
            phase = UpdatePhase.ERROR,
            failure = failure,
            errorStage = UpdateErrorStage.VERIFY,
        )
    }

    private suspend fun verifyCurrentCachedApk(current: AppUpdateState = state.value): UpdateFailure? {
        val file = current.apk ?: return UpdateFailure.INVALID_APK
        val tag = current.release?.tag ?: return UpdateFailure.INVALID_APK
        val latest = ReleaseVersion.parse(tag) ?: return UpdateFailure.INVALID_APK
        val installed = ReleaseVersion.parse(installedVersion) ?: return UpdateFailure.INVALID_APK
        if (latest <= installed) return UpdateFailure.INVALID_APK
        return repository.verifyCachedApk(file, tag)
    }

    private fun allowedUpdateFile(path: String?): File? {
        if (path.isNullOrBlank()) return null
        val candidate = File(path)
        val allowedDir = repository.updatesDirectory ?: return candidate
        return try {
            val canonicalDir = allowedDir.canonicalFile
            val canonicalFile = candidate.canonicalFile
            val dirPrefix = canonicalDir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
            canonicalFile.takeIf { it.path.startsWith(dirPrefix) }
        } catch (_: Exception) {
            null
        }
    }

    private fun startRestore() {
        val path = savedState.get<String>("update_apk")
        val tag = savedState.get<String>("update_tag")
        val waiting = savedState.get<Boolean>("update_waiting") == true
        if (path == null || tag == null) {
            if (path != null || tag != null || savedState.get<Boolean>("update_waiting") != null) {
                clearSavedUpdate(allowedUpdateFile(path))
            }
            return
        }
        val file = allowedUpdateFile(path)
        if (file == null) {
            clearSavedUpdate(null)
            return
        }
        val latest = ReleaseVersion.parse(tag)
        val installed = ReleaseVersion.parse(installedVersion)
        if (latest == null || installed == null || latest <= installed) {
            clearSavedUpdate(file)
            return
        }
        val request = generation
        restoreJob = viewModelScope.launch {
            try {
                val verificationFailure = repository.verifyCachedApk(file, tag)
                if (request != generation) return@launch
                if (verificationFailure != null) {
                    clearSavedUpdate(file)
                    pendingPermissionResult = null
                    return@launch
                }
                val pendingPermission = pendingPermissionResult
                pendingPermissionResult = null
                if (waiting && pendingPermission != null) {
                    savedState["update_waiting"] = false
                    mutableState.value = AppUpdateState(
                        phase = if (pendingPermission) UpdatePhase.READY else UpdatePhase.PERMISSION,
                        release = AppRelease(tag, "", null),
                        apk = file,
                        failure = if (pendingPermission) null else UpdateFailure.PERMISSION,
                        errorStage = if (pendingPermission) null else UpdateErrorStage.INSTALL,
                    )
                } else {
                    mutableState.value = AppUpdateState(
                        phase = if (waiting) UpdatePhase.WAITING_PERMISSION else UpdatePhase.DOWNLOADED,
                        release = AppRelease(tag, "", null),
                        apk = file,
                    )
                }
            } finally {
                if (request == generation) restoreJob = null
            }
        }
    }

    fun check() {
        val route = if (repository.isProxyConsentRemembered) UpdateRoute.DIRECT_THEN_PROXY else UpdateRoute.DIRECT_ONLY
        startCheck(route)
    }

    private fun startCheck(route: UpdateRoute) {
        cancel()
        val request = generation
        mutableState.value = AppUpdateState(UpdatePhase.CHECKING)
        operation = viewModelScope.launch {
            try {
                val release = withTimeout(30_000) { repository.latestRelease(route) }
                val installed = ReleaseVersion.parse(installedVersion) ?: throw UpdateException(UpdateFailure.INVALID_RELEASE)
                val latest = ReleaseVersion.parse(release.tag) ?: throw UpdateException(UpdateFailure.INVALID_RELEASE)
                if (request == generation) mutableState.value = AppUpdateState(
                    phase = if (latest > installed) UpdatePhase.AVAILABLE else UpdatePhase.CURRENT,
                    release = release,
                )
            } catch (_: TimeoutCancellationException) {
                fail(UpdateFailure.CHECK_TIMEOUT, request, UpdateErrorStage.CHECK, route)
            } catch (_: SocketTimeoutException) {
                fail(UpdateFailure.CHECK_TIMEOUT, request, UpdateErrorStage.CHECK, route)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                fail((error as? UpdateException)?.failure ?: UpdateFailure.NETWORK, request, UpdateErrorStage.CHECK, route)
            }
        }
    }

    fun download() {
        val current = state.value
        if (current.phase !in setOf(UpdatePhase.AVAILABLE, UpdatePhase.ERROR)) return
        val release = current.release ?: return
        if (release.asset == null) {
            mutableState.value = current.copy(
                failure = UpdateFailure.NO_APK,
                errorStage = UpdateErrorStage.DOWNLOAD,
                proxyConsentRequired = false,
                proxyHosts = emptyList(),
            )
            return
        }
        val route = if (repository.isProxyConsentRemembered) UpdateRoute.DIRECT_THEN_PROXY else UpdateRoute.DIRECT_ONLY
        startDownload(release, route)
    }

    private fun startDownload(release: AppRelease, route: UpdateRoute) {
        val asset = release.asset ?: return
        val current = state.value
        val request = ++generation
        operation?.cancel()
        restoreJob?.cancel()
        restoreJob = null
        verifyJob?.cancel()
        verifyJob = null
        pendingPermissionResult = null
        mutableState.value = current.copy(
            phase = UpdatePhase.DOWNLOADING,
            release = release,
            failure = null,
            errorStage = null,
            downloadedBytes = 0,
            totalBytes = asset.size,
            minimized = false,
            proxyConsentRequired = false,
            proxyHosts = emptyList(),
        )
        operation = viewModelScope.launch {
            try {
                var lastPercent = -1
                val file = repository.download(release, route) { bytes, total ->
                    val percent = if (total > 0) (bytes.toDouble() * 100 / total).toInt() else 0
                    if (percent != lastPercent) {
                        lastPercent = percent
                        viewModelScope.launch {
                            if (request == generation) mutableState.value = mutableState.value.copy(downloadedBytes = bytes, totalBytes = total)
                        }
                    }
                }
                if (request != generation) { file.delete(); return@launch }
                savedState["update_apk"] = file.absolutePath
                savedState["update_tag"] = release.tag
                mutableState.value = state.value.copy(phase = UpdatePhase.READY, apk = file)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                val failure = (error as? UpdateException)?.failure ?: UpdateFailure.DOWNLOAD
                val stage = if (failure == UpdateFailure.INVALID_APK || failure == UpdateFailure.SIGNATURE) {
                    UpdateErrorStage.VERIFY
                } else {
                    UpdateErrorStage.DOWNLOAD
                }
                fail(failure, request, stage, route)
            }
        }
    }

    fun retryWithProxy(rememberConsent: Boolean = false) {
        val current = state.value
        if (current.phase != UpdatePhase.ERROR || !current.proxyConsentRequired) return
        if (rememberConsent) {
            repository.setProxyConsentRemembered(true)
        }
        if (current.errorStage == UpdateErrorStage.DOWNLOAD && current.release?.asset != null) {
            startDownload(current.release, UpdateRoute.PROXY_ONLY)
        } else {
            startCheck(UpdateRoute.PROXY_ONLY)
        }
    }

    fun requirePermission() {
        verifyJob?.cancel()
        verifyJob = null
        mutableState.value = state.value.copy(phase = UpdatePhase.PERMISSION)
    }
    fun awaitingPermission() {
        verifyJob?.cancel()
        verifyJob = null
        savedState["update_waiting"] = true
        mutableState.value = state.value.copy(phase = UpdatePhase.WAITING_PERMISSION, failure = null, errorStage = null)
    }
    fun permissionResult(granted: Boolean) {
        if (restoreJob?.isActive == true) {
            pendingPermissionResult = granted
            return
        }
        val current = state.value
        if (current.phase != UpdatePhase.WAITING_PERMISSION) return
        savedState["update_waiting"] = false
        verifyJob?.cancel()
        verifyJob = null
        if (!granted) {
            mutableState.value = current.copy(
                phase = UpdatePhase.PERMISSION,
                failure = UpdateFailure.PERMISSION,
                errorStage = UpdateErrorStage.INSTALL,
            )
            return
        }
        val request = generation
        verifyJob = viewModelScope.launch {
            val verificationFailure = verifyCurrentCachedApk(current)
            val latest = state.value
            if (request != generation || latest.phase != UpdatePhase.WAITING_PERMISSION || latest.apk != current.apk) {
                return@launch
            }
            if (verificationFailure != null) {
                clearStaleCachedUpdate(current.apk, verificationFailure)
            } else {
                mutableState.value = latest.copy(
                    phase = UpdatePhase.READY,
                    failure = null,
                    errorStage = null,
                )
            }
        }
    }
    suspend fun installing(): Boolean {
        val current = state.value
        if (current.phase != UpdatePhase.READY || current.minimized) return false
        val request = generation
        verifyJob?.cancel()
        verifyJob = null
        val verificationFailure = verifyCurrentCachedApk(current)
        val latest = state.value
        if (request != generation || latest.phase != UpdatePhase.READY || latest.minimized || latest.apk != current.apk) {
            return false
        }
        if (verificationFailure != null) {
            clearStaleCachedUpdate(current.apk, verificationFailure)
            return false
        }
        mutableState.value = latest.copy(phase = UpdatePhase.INSTALLING, failure = null, errorStage = null)
        return true
    }
    fun installerReturned() {
        verifyJob?.cancel()
        verifyJob = null
        if (state.value.phase == UpdatePhase.INSTALLING) mutableState.value = state.value.copy(phase = UpdatePhase.DOWNLOADED)
    }
    fun installAgain() {
        val current = state.value
        if (current.phase != UpdatePhase.DOWNLOADED) return
        val request = generation
        verifyJob?.cancel()
        verifyJob = viewModelScope.launch {
            val verificationFailure = verifyCurrentCachedApk(current)
            val latest = state.value
            if (request != generation || latest.phase != UpdatePhase.DOWNLOADED || latest.apk != current.apk) {
                return@launch
            }
            if (verificationFailure != null) {
                clearStaleCachedUpdate(current.apk, verificationFailure)
            } else {
                mutableState.value = latest.copy(phase = UpdatePhase.READY, failure = null, errorStage = null)
            }
        }
    }
    fun installationFailed() {
        val current = state.value
        if (current.phase == UpdatePhase.CLOSED || current.phase == UpdatePhase.ERROR) return
        val request = generation
        verifyJob?.cancel()
        verifyJob = viewModelScope.launch {
            val verificationFailure = verifyCurrentCachedApk(current)
            val latest = state.value
            if (request != generation || latest.phase == UpdatePhase.CLOSED || latest.phase == UpdatePhase.ERROR || latest.apk != current.apk) {
                return@launch
            }
            if (verificationFailure != null) {
                clearStaleCachedUpdate(current.apk, verificationFailure)
            } else {
                mutableState.value = latest.copy(
                    phase = UpdatePhase.DOWNLOADED,
                    failure = UpdateFailure.INSTALLER,
                    errorStage = UpdateErrorStage.INSTALL,
                )
            }
        }
    }
    fun permissionUnavailable() {
        verifyJob?.cancel()
        verifyJob = null
        savedState["update_waiting"] = false
        mutableState.value = state.value.copy(
            phase = UpdatePhase.PERMISSION,
            failure = UpdateFailure.PERMISSION,
            errorStage = UpdateErrorStage.INSTALL,
        )
    }

    fun minimize() {
        if (state.value.phase == UpdatePhase.DOWNLOADING) {
            mutableState.value = state.value.copy(minimized = true)
        }
    }

    fun resume() {
        val current = state.value
        if (current.phase == UpdatePhase.CLOSED) return
        if (current.phase == UpdatePhase.READY) {
            val request = generation
            verifyJob?.cancel()
            verifyJob = viewModelScope.launch {
                val verificationFailure = verifyCurrentCachedApk(current)
                val latest = state.value
                if (request != generation || latest.phase != UpdatePhase.READY || latest.apk != current.apk) {
                    return@launch
                }
                if (verificationFailure != null) {
                    clearStaleCachedUpdate(current.apk, verificationFailure)
                } else {
                    mutableState.value = latest.copy(minimized = false)
                }
            }
            return
        }
        mutableState.value = current.copy(minimized = false)
    }

    fun cancel() {
        generation++
        operation?.cancel()
        operation = null
        restoreJob?.cancel()
        restoreJob = null
        verifyJob?.cancel()
        verifyJob = null
        pendingPermissionResult = null
        val current = state.value
        // The installer may still be reading its content URI while our Activity is stopped.
        if (current.phase != UpdatePhase.INSTALLING) {
            (current.apk ?: allowedUpdateFile(savedState.get<String>("update_apk")))?.delete()
        }
        savedState.remove<String>("update_apk")
        savedState.remove<String>("update_tag")
        savedState.remove<Boolean>("update_waiting")
        mutableState.value = AppUpdateState()
    }

    private fun fail(failure: UpdateFailure, request: Int, stage: UpdateErrorStage, route: UpdateRoute) {
        if (generation == request) {
            val offerProxy = route == UpdateRoute.DIRECT_ONLY &&
                failure in PROXY_CONSENT_FAILURES &&
                repository.proxyHosts.isNotEmpty()
            mutableState.value = state.value.copy(
                phase = UpdatePhase.ERROR,
                failure = failure,
                errorStage = stage,
                proxyConsentRequired = offerProxy,
                proxyHosts = if (offerProxy) repository.proxyHosts else emptyList(),
            )
        }
    }

    companion object {
        private val PROXY_CONSENT_FAILURES = setOf(
            UpdateFailure.CHECK_TIMEOUT,
            UpdateFailure.NETWORK,
            UpdateFailure.RATE_LIMIT,
            UpdateFailure.DOWNLOAD,
        )
    }
}
