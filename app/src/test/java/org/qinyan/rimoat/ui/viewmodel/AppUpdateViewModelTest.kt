package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.qinyan.rimoat.data.update.*

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val stores = ViewModelStore()
    private val release = AppRelease("v1.10.0", "Notes", ReleaseAsset("app.apk", "", 100))
    private val files = mutableListOf<File>()
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun cleanup() {
        stores.clear()
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
        files.forEach { it.delete() }
    }

    private class FakeRepository(override val installedVersion: String = "1.9.0") : UpdateRepository {
        val checkRoutes = mutableListOf<UpdateRoute>()
        val downloadRoutes = mutableListOf<UpdateRoute>()
        private var remembered = false
        override val isProxyConsentRemembered: Boolean get() = remembered
        override fun setProxyConsentRemembered(remembered: Boolean) { this.remembered = remembered }
        var latest: suspend (UpdateRoute) -> AppRelease = { error("Missing fixture") }
        var fetch: suspend (UpdateRoute, (Long, Long) -> Unit) -> File = { _, _ -> error("Missing fixture") }
        var verifyCached: suspend (File, String) -> UpdateFailure? = { file, _ ->
            if (file.isFile) null else UpdateFailure.INVALID_APK
        }
        val verifiedCachedCalls = mutableListOf<Pair<File, String>>()
        override suspend fun verifyCachedApk(file: File, expectedTag: String): UpdateFailure? {
            verifiedCachedCalls += file to expectedTag
            return verifyCached(file, expectedTag)
        }
        override suspend fun latestRelease(route: UpdateRoute): AppRelease {
            checkRoutes += route
            return latest(route)
        }
        override suspend fun download(release: AppRelease, route: UpdateRoute, progress: (Long, Long) -> Unit): File {
            downloadRoutes += route
            return fetch(route, progress)
        }
    }
    private fun model(repository: UpdateRepository, handle: SavedStateHandle = SavedStateHandle()) =
        AppUpdateViewModel(repository, handle).also { stores.put("update${stores.keys().size}", it) }

    @Test fun checkTimesOutAtThirtySecondsAndCanRetry() {
        val repository = FakeRepository().apply { latest = { awaitCancellation() } }
        val vm = model(repository)
        vm.check()
        dispatcher.scheduler.advanceTimeBy(29_999)
        assertEquals(UpdatePhase.CHECKING, vm.state.value.phase)
        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdateFailure.CHECK_TIMEOUT, vm.state.value.failure)
        assertEquals(UpdateErrorStage.CHECK, vm.state.value.errorStage)
        repository.latest = { release }
        vm.check(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.AVAILABLE, vm.state.value.phase)
        assertNull(vm.state.value.errorStage)
    }

    @Test fun equalAndOlderReleasesDoNotOfferDowngrades() {
        for (tag in listOf("v1.9.0", "v1.8.9")) {
            val vm = model(FakeRepository().apply { latest = { release.copy(tag = tag) } })
            vm.check(); dispatcher.scheduler.runCurrent()
            assertEquals(UpdatePhase.CURRENT, vm.state.value.phase)
        }
    }

    @Test fun cancelStopsCheckAndDownloadWithoutShowingLateResults() {
        var cancelled = false
        val repository = FakeRepository().apply { latest = { try { awaitCancellation() } finally { cancelled = true } } }
        val vm = model(repository)
        vm.check(); dispatcher.scheduler.runCurrent(); vm.cancel(); dispatcher.scheduler.runCurrent()
        assertTrue(cancelled)
        assertEquals(UpdatePhase.CLOSED, vm.state.value.phase)
        repository.latest = { release }
        var downloadCancelled = false
        repository.fetch = { _, progress ->
            progress(40, 100)
            try { awaitCancellation() } finally { downloadCancelled = true }
        }
        vm.check(); dispatcher.scheduler.runCurrent(); vm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(40L, vm.state.value.downloadedBytes)
        vm.cancel(); dispatcher.scheduler.advanceUntilIdle()
        assertTrue(downloadCancelled)
        assertEquals(UpdatePhase.CLOSED, vm.state.value.phase)
    }

    @Test fun downloadFailureCanRetryAndPermissionReturnPreservesCompletedApk() = runTest(dispatcher) {
        val file = File.createTempFile("update-test", ".apk").also { files += it }
        val repository = FakeRepository().apply { latest = { release }; fetch = { _, _ -> throw UpdateException(UpdateFailure.DOWNLOAD) } }
        val handle = SavedStateHandle()
        val vm = model(repository, handle)
        vm.check(); dispatcher.scheduler.runCurrent(); vm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdateFailure.DOWNLOAD, vm.state.value.failure)
        assertEquals(UpdateErrorStage.DOWNLOAD, vm.state.value.errorStage)
        assertTrue(vm.state.value.proxyConsentRequired)
        repository.fetch = { _, progress -> progress(100, 100); file }
        vm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, vm.state.value.phase)
        assertNull(vm.state.value.errorStage)
        vm.requirePermission(); vm.awaitingPermission(); vm.permissionResult(false)
        assertEquals(UpdateFailure.PERMISSION, vm.state.value.failure)
        assertEquals(UpdateErrorStage.INSTALL, vm.state.value.errorStage)
        assertTrue(file.exists())
        vm.awaitingPermission()
        val restored = model(repository, handle)
        assertEquals(UpdatePhase.CLOSED, restored.state.value.phase)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.WAITING_PERMISSION, restored.state.value.phase)
        restored.permissionResult(true)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, restored.state.value.phase)
        assertTrue(restored.installing())
        assertEquals(UpdatePhase.INSTALLING, restored.state.value.phase)
        restored.installerReturned()
        assertEquals(UpdatePhase.DOWNLOADED, restored.state.value.phase)
        restored.installationFailed()
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.DOWNLOADED, restored.state.value.phase)
        assertEquals(UpdateFailure.INSTALLER, restored.state.value.failure)
        assertEquals(UpdateErrorStage.INSTALL, restored.state.value.errorStage)
        restored.installAgain()
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, restored.state.value.phase)
        assertNull(restored.state.value.errorStage)
        restored.cancel()
        assertFalse(file.exists())
    }

    @Test fun missingAssetAndApiErrorsRemainActionable() {
        val repository = FakeRepository().apply { latest = { throw UpdateException(UpdateFailure.RATE_LIMIT) } }
        val vm = model(repository)
        vm.check(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdateFailure.RATE_LIMIT, vm.state.value.failure)
        assertEquals(UpdateErrorStage.CHECK, vm.state.value.errorStage)
        assertTrue(vm.state.value.proxyConsentRequired)
        assertEquals(listOf("gh-proxy.com", "gh-proxy.org"), vm.state.value.proxyHosts)
        repository.latest = { release.copy(asset = null) }
        vm.check(); dispatcher.scheduler.runCurrent(); vm.download()
        assertEquals(UpdatePhase.AVAILABLE, vm.state.value.phase)
        assertEquals(UpdateFailure.NO_APK, vm.state.value.failure)
        assertFalse(vm.state.value.proxyConsentRequired)
    }

    @Test fun minimizeKeepsDownloadAndVerifyStageMapsErrors() {
        val file = File.createTempFile("update-bg", ".apk").also { files += it }
        val gate = CompletableDeferred<Unit>()
        val repository = FakeRepository().apply {
            latest = { release }
            fetch = { _, progress ->
                progress(25, 100)
                gate.await()
                file
            }
        }
        val vm = model(repository)
        vm.check(); dispatcher.scheduler.runCurrent()
        vm.download(); dispatcher.scheduler.runCurrent()
        vm.minimize()
        assertTrue(vm.state.value.minimized)
        assertEquals(UpdatePhase.DOWNLOADING, vm.state.value.phase)
        gate.complete(Unit); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, vm.state.value.phase)
        assertTrue(vm.state.value.minimized)
        vm.resume()
        dispatcher.scheduler.runCurrent()
        assertFalse(vm.state.value.minimized)
        vm.cancel()
        assertFalse(file.exists())

        val badRepo = FakeRepository().apply {
            latest = { release }
            fetch = { _, _ -> throw UpdateException(UpdateFailure.INVALID_APK) }
        }
        val verifyVm = model(badRepo)
        verifyVm.check(); dispatcher.scheduler.runCurrent()
        verifyVm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, verifyVm.state.value.phase)
        assertEquals(UpdateErrorStage.VERIFY, verifyVm.state.value.errorStage)
        assertFalse(verifyVm.state.value.proxyConsentRequired)
    }

    @Test fun explicitProxyConsentRequiredForCheckAndDownloadAndSupportsRemembering() {
        val file = File.createTempFile("update-proxy", ".apk").also { files += it }
        val repository = FakeRepository().apply {
            latest = { route ->
                if (route == UpdateRoute.DIRECT_ONLY) throw UpdateException(UpdateFailure.NETWORK)
                release
            }
            fetch = { route, progress ->
                if (route == UpdateRoute.DIRECT_ONLY) throw UpdateException(UpdateFailure.RATE_LIMIT)
                progress(100, 100)
                file
            }
        }
        val vm = model(repository)

        // Direct check fails -> prompts for explicit consent without silently calling proxy.
        vm.check(); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(UpdateRoute.DIRECT_ONLY), repository.checkRoutes)
        assertEquals(UpdatePhase.ERROR, vm.state.value.phase)
        assertEquals(UpdateFailure.NETWORK, vm.state.value.failure)
        assertTrue(vm.state.value.proxyConsentRequired)
        assertEquals(listOf("gh-proxy.com", "gh-proxy.org"), vm.state.value.proxyHosts)
        assertFalse(repository.isProxyConsentRemembered)

        // One-time proxy retry (remember = false) succeeds without persisting consent.
        vm.retryWithProxy(rememberConsent = false); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(UpdateRoute.DIRECT_ONLY, UpdateRoute.PROXY_ONLY), repository.checkRoutes)
        assertEquals(UpdatePhase.AVAILABLE, vm.state.value.phase)
        assertFalse(vm.state.value.proxyConsentRequired)
        assertFalse(repository.isProxyConsentRemembered)

        // Download still starts direct-only because consent was not remembered.
        vm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(UpdateRoute.DIRECT_ONLY), repository.downloadRoutes)
        assertEquals(UpdatePhase.ERROR, vm.state.value.phase)
        assertEquals(UpdateErrorStage.DOWNLOAD, vm.state.value.errorStage)
        assertEquals(UpdateFailure.RATE_LIMIT, vm.state.value.failure)
        assertTrue(vm.state.value.proxyConsentRequired)

        // Retry download via proxy with remember = true persists consent and succeeds.
        vm.retryWithProxy(rememberConsent = true); dispatcher.scheduler.runCurrent()
        assertEquals(listOf(UpdateRoute.DIRECT_ONLY, UpdateRoute.PROXY_ONLY), repository.downloadRoutes)
        assertEquals(UpdatePhase.READY, vm.state.value.phase)
        assertTrue(repository.isProxyConsentRemembered)

        // Subsequent fresh check uses DIRECT_THEN_PROXY automatically because user explicitly remembered consent.
        vm.check(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdateRoute.DIRECT_THEN_PROXY, repository.checkRoutes.last())
        assertEquals(UpdatePhase.AVAILABLE, vm.state.value.phase)
    }

    @Test fun proxyRetryFailureAndNonConnectivityErrorsDoNotOfferProxyPrompt() {
        val repository = FakeRepository().apply {
            latest = { throw UpdateException(UpdateFailure.NETWORK) }
        }
        val vm = model(repository)
        vm.check(); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.proxyConsentRequired)

        vm.retryWithProxy(rememberConsent = false); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, vm.state.value.phase)
        assertFalse(vm.state.value.proxyConsentRequired)

        for (nonProxyFailure in listOf(
            UpdateFailure.NO_RELEASE,
            UpdateFailure.INVALID_RELEASE,
            UpdateFailure.STORAGE,
            UpdateFailure.SIGNATURE,
        )) {
            val repo = FakeRepository().apply { latest = { throw UpdateException(nonProxyFailure) } }
            val testVm = model(repo)
            testVm.check(); dispatcher.scheduler.runCurrent()
            assertEquals(UpdatePhase.ERROR, testVm.state.value.phase)
            assertFalse("Must not offer proxy for $nonProxyFailure", testVm.state.value.proxyConsentRequired)
        }
    }

    @Test fun restoreReVerifiesCachedApkAndClearsStaleOrTamperedState() {
        val tamperedFile = File.createTempFile("update-tampered", ".apk").also { files += it }
        val handle = SavedStateHandle(
            mapOf(
                "update_apk" to tamperedFile.absolutePath,
                "update_tag" to "v1.10.0",
                "update_waiting" to true,
            )
        )
        val repository = FakeRepository().apply {
            verifyCached = { _, _ -> UpdateFailure.SIGNATURE }
        }
        val vm = model(repository, handle)
        assertTrue("restore must not verify APK synchronously in constructor", repository.verifiedCachedCalls.isEmpty())
        assertEquals(UpdatePhase.CLOSED, vm.state.value.phase)
        dispatcher.scheduler.runCurrent()
        assertEquals(listOf(tamperedFile to "v1.10.0"), repository.verifiedCachedCalls)
        assertEquals(UpdatePhase.CLOSED, vm.state.value.phase)
        assertNull(vm.state.value.apk)
        assertFalse(tamperedFile.exists())
        assertNull(handle.get<String>("update_apk"))
        assertNull(handle.get<String>("update_tag"))
        assertNull(handle.get<Boolean>("update_waiting"))

        val invalidVersionFile = File.createTempFile("update-same-code", ".apk").also { files += it }
        val handle2 = SavedStateHandle(
            mapOf(
                "update_apk" to invalidVersionFile.absolutePath,
                "update_tag" to "v1.10.0",
            )
        )
        val repository2 = FakeRepository().apply {
            verifyCached = { _, _ -> UpdateFailure.INVALID_APK }
        }
        val vm2 = model(repository2, handle2)
        assertTrue(repository2.verifiedCachedCalls.isEmpty())
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.CLOSED, vm2.state.value.phase)
        assertFalse(invalidVersionFile.exists())
        assertNull(handle2.get<String>("update_apk"))
        assertNull(handle2.get<String>("update_tag"))

        // Permission result arriving while async restore verification is in flight is applied after verification succeeds.
        val waitingFile = File.createTempFile("update-restore-grant", ".apk").also { files += it }
        val waitingHandle = SavedStateHandle(
            mapOf(
                "update_apk" to waitingFile.absolutePath,
                "update_tag" to "v1.10.0",
                "update_waiting" to true,
            )
        )
        val restoreRepo = FakeRepository()
        val waitingVm = model(restoreRepo, waitingHandle)
        waitingVm.permissionResult(true)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, waitingVm.state.value.phase)
        assertEquals(false, waitingHandle.get<Boolean>("update_waiting"))
        waitingVm.cancel()
        assertFalse(waitingFile.exists())
    }

    @Test fun cachedApkIsReVerifiedBeforeInstallAfterPermissionGrantInstallAgainResumeAndInstalling() = runTest(dispatcher) {
        // 1. Tampered while user was in system unknown-sources permission settings.
        val permissionFile = File.createTempFile("update-perm-tamper", ".apk").also { files += it }
        val permissionHandle = SavedStateHandle(
            mapOf(
                "update_apk" to permissionFile.absolutePath,
                "update_tag" to "v1.10.0",
                "update_waiting" to true,
            )
        )
        var permissionVerification: UpdateFailure? = null
        val permissionRepo = FakeRepository().apply {
            verifyCached = { file, _ -> if (!file.isFile) UpdateFailure.INVALID_APK else permissionVerification }
        }
        val permissionVm = model(permissionRepo, permissionHandle)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.WAITING_PERMISSION, permissionVm.state.value.phase)

        permissionVerification = UpdateFailure.SIGNATURE
        permissionVm.permissionResult(true)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, permissionVm.state.value.phase)
        assertEquals(UpdateFailure.SIGNATURE, permissionVm.state.value.failure)
        assertEquals(UpdateErrorStage.VERIFY, permissionVm.state.value.errorStage)
        assertNull(permissionVm.state.value.apk)
        assertFalse(permissionFile.exists())
        assertNull(permissionHandle.get<String>("update_apk"))
        assertNull(permissionHandle.get<String>("update_tag"))
        assertNull(permissionHandle.get<Boolean>("update_waiting"))

        // 2. Deleted or invalid before user taps Install again from DOWNLOADED state.
        val againFile = File.createTempFile("update-again-missing", ".apk").also { files += it }
        val againHandle = SavedStateHandle(
            mapOf(
                "update_apk" to againFile.absolutePath,
                "update_tag" to "v1.10.0",
            )
        )
        val againRepo = FakeRepository()
        val againVm = model(againRepo, againHandle)
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.DOWNLOADED, againVm.state.value.phase)

        assertTrue(againFile.delete())
        againVm.installAgain()
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, againVm.state.value.phase)
        assertEquals(UpdateFailure.INVALID_APK, againVm.state.value.failure)
        assertEquals(UpdateErrorStage.VERIFY, againVm.state.value.errorStage)
        assertNull(againVm.state.value.apk)
        assertNull(againHandle.get<String>("update_apk"))

        // 3. Tampered while download completed minimized before user resumes.
        val minimizedFile = File.createTempFile("update-min-tamper", ".apk").also { files += it }
        val minimizedHandle = SavedStateHandle()
        val gate = CompletableDeferred<Unit>()
        var minimizedVerification: UpdateFailure? = null
        val minimizedRepo = FakeRepository().apply {
            latest = { release }
            fetch = { _, progress ->
                progress(100, 100)
                gate.await()
                minimizedFile
            }
            verifyCached = { file, _ -> if (!file.isFile) UpdateFailure.INVALID_APK else minimizedVerification }
        }
        val minimizedVm = model(minimizedRepo, minimizedHandle)
        minimizedVm.check(); dispatcher.scheduler.runCurrent()
        minimizedVm.download(); dispatcher.scheduler.runCurrent()
        minimizedVm.minimize()
        gate.complete(Unit); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, minimizedVm.state.value.phase)
        assertTrue(minimizedVm.state.value.minimized)

        minimizedVerification = UpdateFailure.SIGNATURE
        minimizedVm.resume()
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, minimizedVm.state.value.phase)
        assertEquals(UpdateFailure.SIGNATURE, minimizedVm.state.value.failure)
        assertEquals(UpdateErrorStage.VERIFY, minimizedVm.state.value.errorStage)
        assertFalse(minimizedVm.state.value.minimized)
        assertNull(minimizedVm.state.value.apk)
        assertFalse(minimizedFile.exists())
        assertNull(minimizedHandle.get<String>("update_apk"))

        // 4. Tampered right before installing() returns false without throwing and clears state to ERROR/VERIFY.
        val directFile = File.createTempFile("update-direct-tamper", ".apk").also { files += it }
        val directHandle = SavedStateHandle()
        var directVerification: UpdateFailure? = null
        val directRepo = FakeRepository().apply {
            latest = { release }
            fetch = { _, progress -> progress(100, 100); directFile }
            verifyCached = { file, _ -> if (!file.isFile) UpdateFailure.INVALID_APK else directVerification }
        }
        val directVm = model(directRepo, directHandle)
        directVm.check(); dispatcher.scheduler.runCurrent()
        directVm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, directVm.state.value.phase)

        directVerification = UpdateFailure.SIGNATURE
        assertFalse(directVm.installing())
        assertEquals(UpdatePhase.ERROR, directVm.state.value.phase)
        assertEquals(UpdateFailure.SIGNATURE, directVm.state.value.failure)
        assertEquals(UpdateErrorStage.VERIFY, directVm.state.value.errorStage)
        assertNull(directVm.state.value.apk)
        assertFalse(directFile.exists())
        assertNull(directHandle.get<String>("update_apk"))
        // Calling installationFailed() afterward must still preserve the cleared verify error state.
        directVm.installationFailed()
        dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.ERROR, directVm.state.value.phase)
        assertEquals(UpdateFailure.SIGNATURE, directVm.state.value.failure)
        assertEquals(UpdateErrorStage.VERIFY, directVm.state.value.errorStage)
        // Calling installing() outside READY returns false without touching state.
        assertFalse(directVm.installing())
        assertEquals(UpdatePhase.ERROR, directVm.state.value.phase)

        // 5. Cancelling while installing() awaits async verification keeps state CLOSED.
        val raceFile = File.createTempFile("update-cancel-race", ".apk").also { files += it }
        val verifyGate = CompletableDeferred<UpdateFailure?>()
        val raceRepo = FakeRepository().apply {
            latest = { release }
            fetch = { _, progress -> progress(100, 100); raceFile }
            verifyCached = { _, _ -> verifyGate.await() }
        }
        val raceVm = model(raceRepo)
        raceVm.check(); dispatcher.scheduler.runCurrent()
        raceVm.download(); dispatcher.scheduler.runCurrent()
        assertEquals(UpdatePhase.READY, raceVm.state.value.phase)
        val installingResult = async { raceVm.installing() }
        dispatcher.scheduler.runCurrent()
        raceVm.cancel()
        verifyGate.complete(null)
        assertFalse(installingResult.await())
        assertEquals(UpdatePhase.CLOSED, raceVm.state.value.phase)
        assertFalse(raceFile.exists())
    }
}
