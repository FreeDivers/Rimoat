package org.qinyan.rimoat.data.update

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.provider.Settings
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = Application::class, shadows = [ShadowFileProvider::class])
class AppUpdateRepositoryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val directory get() = File(app.cacheDir, "updates")
    private val release = AppRelease("v1.2.0", "", ReleaseAsset("app.apk",
        "https://github.com/FreeDivers/Rimoat/releases/download/v1.2.0/app.apk", 4))
    @After fun cleanup() {
        directory.listFiles()?.forEach { it.delete() }
        app.getSharedPreferences(AppUpdateRepository.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private class Connection(val status: Int = 200, val stream: () -> InputStream) : HttpURLConnection(URL("https://example.com")) {
        val disconnected = CountDownLatch(1)
        override fun connect() = Unit
        override fun disconnect() { disconnected.countDown() }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = stream()
    }

    @Test fun apiRateLimitIsReportedWithoutReadingBody() = runBlocking {
        val repo = AppUpdateRepository(app) { Connection(403) { error("Must not read error response as release") } }
        try { repo.latestRelease(); fail("Expected error") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.RATE_LIMIT, error.failure) }
    }

    @Test fun interruptedAndCorruptDownloadsRemoveTheirPartialFiles() = runBlocking {
        for ((bytes, digest, failure) in listOf(
            Triple(byteArrayOf(1, 2), null, UpdateFailure.DOWNLOAD),
            Triple(byteArrayOf(1, 2, 3, 4), "sha256:invalid", UpdateFailure.INVALID_APK),
            Triple(byteArrayOf(1, 2, 3, 4, 5), null, UpdateFailure.INVALID_APK),
        )) {
            val repo = AppUpdateRepository(app) { Connection { ByteArrayInputStream(bytes) } }
            try { repo.download(release.copy(asset = release.asset!!.copy(digest = digest))) { _, _ -> }; fail("Expected error") }
            catch (error: UpdateException) { assertEquals(failure, error.failure) }
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun digestMismatchStopsAfterOneDownloadWithoutResettingProgress() = runBlocking {
        val requested = mutableListOf<String>()
        val progress = mutableListOf<Long>()
        val repo = AppUpdateRepository(app) { url ->
            requested += url
            Connection { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }
        }
        try {
            repo.download(release.copy(asset = release.asset!!.copy(digest = "sha256:invalid"))) { bytes, _ -> progress += bytes }
            fail("Expected digest rejection")
        } catch (error: UpdateException) { assertEquals(UpdateFailure.INVALID_APK, error.failure) }
        assertEquals(listOf(release.asset!!.browser_download_url), requested)
        assertEquals(listOf(4L), progress)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun unreadableArchiveDoesNotTryAnotherMirror() = runBlocking { assertArchiveRejectedWithoutRetry("unreadable") }
    @Test fun packageMismatchDoesNotTryAnotherMirror() = runBlocking { assertArchiveRejectedWithoutRetry("package") }
    @Test fun versionMismatchDoesNotTryAnotherMirror() = runBlocking { assertArchiveRejectedWithoutRetry("version") }
    @Test fun signatureMismatchDoesNotTryAnotherMirror() = runBlocking { assertArchiveRejectedWithoutRetry("signature") }

    @Suppress("DEPRECATION")
    private suspend fun assertArchiveRejectedWithoutRetry(invalid: String) {
        val pm = Shadows.shadowOf(app.packageManager)
        pm.getInternalMutablePackageInfo(app.packageName).apply {
            versionName = "1.1.0"
            versionCode = 2
            signatures = arrayOf(Signature("0102"))
        }
            val requested = mutableListOf<String>()
            val progress = mutableListOf<Long>()
            val repo = AppUpdateRepository(app) { url ->
                requested += url
                Connection {
                    if (invalid != "unreadable") {
                        pm.setPackageArchiveInfo(directory.listFiles()!!.single().absolutePath, PackageInfo().apply {
                            packageName = if (invalid == "package") "org.example.other" else app.packageName
                            versionName = if (invalid == "version") "1.3.0" else "1.2.0"
                            versionCode = 3
                            signatures = arrayOf(Signature(if (invalid == "signature") "0304" else "0102"))
                        })
                    }
                    ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                }
            }
            try { repo.download(release) { bytes, _ -> progress += bytes }; fail("Expected $invalid rejection") }
            catch (error: UpdateException) {
                assertEquals(if (invalid == "signature") UpdateFailure.SIGNATURE else UpdateFailure.INVALID_APK, error.failure)
            }
            assertEquals(invalid, listOf(release.asset!!.browser_download_url), requested)
            assertEquals(invalid, listOf(4L), progress)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun invalidApkFromFirstMirrorStopsFallbackAndReportsValidationError() = runBlocking {
        val official = release.asset!!.browser_download_url
        val requested = mutableListOf<String>()
        val repo = AppUpdateRepository(app) { url ->
            requested += url
            Connection { ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)) }
        }
        try {
            repo.download(
                release.copy(asset = release.asset.copy(digest = "sha256:" + "0".repeat(64))),
                route = UpdateRoute.PROXY_ONLY,
            ) { _, _ -> }
            fail("Expected digest rejection")
        } catch (error: UpdateException) { assertEquals(UpdateFailure.INVALID_APK, error.failure) }
        assertEquals(listOf("https://gh-proxy.com/$official"), requested)
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test fun invalidReleaseDoesNotRetryOtherSources() = runBlocking {
        var requests = 0
        val repo = AppUpdateRepository(app) {
            requests++
            Connection { ByteArrayInputStream("""{"tag_name":"v1.2.0-beta","prerelease":true}""".toByteArray()) }
        }
        try { repo.latestRelease(UpdateRoute.DIRECT_THEN_PROXY); fail("Expected invalid release") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.INVALID_RELEASE, error.failure) }
        assertEquals(1, requests)
    }

    @Test fun unexpectedFailureIsNotRetriedAsNetworkError() = runBlocking {
        var requests = 0
        val failure = IllegalStateException("Invalid local configuration")
        val repo = AppUpdateRepository(app) { requests++; throw failure }
        try { repo.download(release, route = UpdateRoute.DIRECT_THEN_PROXY) { _, _ -> }; fail("Expected local failure") }
        catch (error: Exception) {
            assertTrue(error is IllegalStateException)
            assertEquals(failure.message, error.message)
        }
        assertEquals(1, requests)
    }

    @Test fun defaultDirectRouteNeverContactsProxiesOnTimeoutNetworkOrHttpErrors() = runBlocking {
        val officialApi = "https://api.github.com/repos/FreeDivers/Rimoat/releases/latest"
        val apiScenarios: List<Pair<() -> HttpURLConnection, (Throwable) -> Unit>> = listOf(
            ({ throw SocketTimeoutException("blocked") }) to { err -> assertTrue(err is SocketTimeoutException) },
            ({ throw IOException("unreachable") }) to { err -> assertEquals(UpdateFailure.NETWORK, (err as UpdateException).failure) },
            ({ Connection(403) { error("Must not read error body") } }) to { err -> assertEquals(UpdateFailure.RATE_LIMIT, (err as UpdateException).failure) },
            ({ Connection(429) { error("Must not read error body") } }) to { err -> assertEquals(UpdateFailure.RATE_LIMIT, (err as UpdateException).failure) },
            ({ Connection(500) { error("Must not read error body") } }) to { err -> assertEquals(UpdateFailure.NETWORK, (err as UpdateException).failure) },
            ({ Connection(404) { error("Must not read error body") } }) to { err -> assertEquals(UpdateFailure.NO_RELEASE, (err as UpdateException).failure) },
        )
        for ((connector, verifyError) in apiScenarios) {
            val requested = mutableListOf<String>()
            val repo = AppUpdateRepository(app) { url ->
                requested += url
                connector()
            }
            try { repo.latestRelease(); fail("Expected direct failure") }
            catch (error: Exception) { verifyError(error) }
            assertEquals(listOf(officialApi), requested)
        }

        val officialApk = release.asset!!.browser_download_url
        for (status in listOf(403, 404, 429, 500)) {
            val requested = mutableListOf<String>()
            val repo = AppUpdateRepository(app) { url ->
                requested += url
                Connection(status) { error("Must not read an HTTP error as an APK") }
            }
            try { repo.download(release) { _, _ -> }; fail("Expected HTTP failure") }
            catch (error: UpdateException) {
                assertEquals(when (status) {
                    403, 429 -> UpdateFailure.RATE_LIMIT
                    404 -> UpdateFailure.NO_APK
                    else -> UpdateFailure.DOWNLOAD
                }, error.failure)
            }
            assertEquals(listOf(officialApk), requested)
        }
    }

    @Test fun proxyConsentDefaultsToFalseAndPersistsAcrossInstances() {
        val repo1 = AppUpdateRepository(app) { error("unused") }
        assertFalse(repo1.isProxyConsentRemembered)
        assertEquals(listOf("gh-proxy.com", "gh-proxy.org"), repo1.proxyHosts)

        repo1.setProxyConsentRemembered(true)
        assertTrue(AppUpdateRepository(app) { error("unused") }.isProxyConsentRemembered)

        repo1.setProxyConsentRemembered(false)
        assertFalse(AppUpdateRepository(app) { error("unused") }.isProxyConsentRemembered)
    }

    @Test fun cancellationClosesConnectionAndDeletesPartialDownload() = runBlocking {
        val started = CountDownLatch(1)
        val connection = Connection {
            object : InputStream() {
                override fun read(): Int {
                    started.countDown()
                    CountDownLatch(1).await(10, TimeUnit.SECONDS)
                    return -1
                }
            }
        }
        val repo = AppUpdateRepository(app) { connection }
        val job = launch(Dispatchers.Default) { repo.download(release) { _, _ -> } }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        assertTrue(connection.disconnected.await(5, TimeUnit.SECONDS))
        withTimeout(5_000) { while (directory.listFiles().orEmpty().isNotEmpty()) delay(10) }
    }

    @Test @Suppress("DEPRECATION")
    fun downloadedApkMustMatchPackageVersionAndSignatureBeforeItCanBeShared() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        val installed = pm.getInternalMutablePackageInfo(app.packageName)
        installed.versionName = "1.1.0"
        installed.versionCode = 2
        installed.signatures = arrayOf(Signature("0102"))
        var signature = "0304"
        val repo = AppUpdateRepository(app) { Connection {
            val archive = PackageInfo().apply {
                packageName = app.packageName
                versionName = "1.2"
                versionCode = 3
                signatures = arrayOf(Signature(signature))
            }
            pm.setPackageArchiveInfo(directory.listFiles()!!.single().absolutePath, archive)
            ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        } }
        try { repo.download(release) { _, _ -> }; fail("Expected signature rejection") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.SIGNATURE, error.failure) }
        signature = "0102"
        val progress = mutableListOf<Long>()
        val file = repo.download(release) { bytes, _ -> progress.add(bytes) }
        assertEquals(4L, file.length())
        assertEquals(listOf(4L), progress)
        val intent = UpdateInstaller.installIntent(app, file)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("content", intent.data?.scheme)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun androidEightRequiresPerAppInstallPermission() {
        val pm = Shadows.shadowOf(app.packageManager)
        pm.setCanRequestPackageInstalls(false)
        assertFalse(UpdateInstaller.allowed(app))
        val intent = UpdateInstaller.permissionIntent(app)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${app.packageName}", intent.data.toString())
        pm.setCanRequestPackageInstalls(true)
        assertTrue(UpdateInstaller.allowed(app))
    }

    @Test @Config(sdk = [24])
    fun androidSevenDoesNotRequestUnknownSourcePermission() {
        assertTrue(UpdateInstaller.allowed(app))
    }

    @Test fun expiredCacheIsRemovedButRecentInstallerFilesArePreserved() = runBlocking {
        directory.mkdirs()
        val expired = File(directory, "release-expired.apk").apply {
            writeText("old")
            setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2))
        }
        val recent = File(directory, "release-recent.apk").apply { writeText("recent") }
        val repo = AppUpdateRepository(app) { Connection { ByteArrayInputStream("""{"tag_name":"v1.2.0"}""".toByteArray()) } }
        repo.latestRelease()
        assertFalse(expired.exists())
        assertTrue(recent.exists())
    }

    @Test fun explicitProxyOnlyRouteUsesOnlyDisclosedMirrorsAndHeaders() = runBlocking {
        val official = "https://api.github.com/repos/FreeDivers/Rimoat/releases/latest"
        val requested = mutableListOf<String>()
        val headers = mutableMapOf<String, String?>()
        val repo = AppUpdateRepository(app) { url ->
            requested += url
            when (url) {
                "https://gh-proxy.com/$official" -> Connection(502) { ByteArrayInputStream(ByteArray(0)) }
                "https://gh-proxy.org/$official" -> object : HttpURLConnection(URL(url)) {
                    override fun connect() = Unit
                    override fun disconnect() = Unit
                    override fun usingProxy() = false
                    override fun getResponseCode() = 200
                    override fun setRequestProperty(key: String?, value: String?) {
                        if (key != null) headers[key] = value
                    }
                    override fun getInputStream() = ByteArrayInputStream("""{"tag_name":"v1.2.0"}""".toByteArray())
                }
                else -> error("Unexpected url $url")
            }
        }
        assertEquals("v1.2.0", repo.latestRelease(UpdateRoute.PROXY_ONLY).tag)
        assertEquals(
            listOf("https://gh-proxy.com/$official", "https://gh-proxy.org/$official"),
            requested,
        )
        assertEquals("application/vnd.github+json", headers["Accept"])

        requested.clear()
        val firstMirrorRepo = AppUpdateRepository(app) { url ->
            requested += url
            when (url) {
                "https://gh-proxy.com/$official" -> Connection { ByteArrayInputStream("""{"tag_name":"v1.3.0"}""".toByteArray()) }
                else -> error("Should not fall back further once gh-proxy.com succeeds: $url")
            }
        }
        assertEquals("v1.3.0", firstMirrorRepo.latestRelease(UpdateRoute.PROXY_ONLY).tag)
        assertEquals(listOf("https://gh-proxy.com/$official"), requested)
    }

    @Test fun directThenProxyRouteFallsBackAfterRememberedConsentAndSurfacesPrimaryError() = runBlocking {
        val official = "https://api.github.com/repos/FreeDivers/Rimoat/releases/latest"
        val requested = mutableListOf<String>()
        val fallbackSuccess = AppUpdateRepository(app) { url ->
            requested += url
            when (url) {
                official -> Connection(403) { ByteArrayInputStream(ByteArray(0)) }
                "https://gh-proxy.com/$official" -> Connection { ByteArrayInputStream("""{"tag_name":"v1.3.0"}""".toByteArray()) }
                else -> error("Unexpected url $url")
            }
        }
        assertEquals("v1.3.0", fallbackSuccess.latestRelease(UpdateRoute.DIRECT_THEN_PROXY).tag)
        assertEquals(listOf(official, "https://gh-proxy.com/$official"), requested)

        // Direct 404 means no published release on GitHub and does not trigger proxy fallback.
        requested.clear()
        val directNotFound = AppUpdateRepository(app) { url ->
            requested += url
            Connection(404) { ByteArrayInputStream(ByteArray(0)) }
        }
        try { directNotFound.latestRelease(UpdateRoute.DIRECT_THEN_PROXY); fail("Expected NO_RELEASE") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.NO_RELEASE, error.failure) }
        assertEquals(listOf(official), requested)

        val rateLimited = AppUpdateRepository(app) { url ->
            when (url) {
                official -> Connection(403) { ByteArrayInputStream(ByteArray(0)) }
                "https://gh-proxy.com/$official" -> throw IOException("unreachable")
                else -> Connection(502) { ByteArrayInputStream(ByteArray(0)) }
            }
        }
        try { rateLimited.latestRelease(UpdateRoute.DIRECT_THEN_PROXY); fail("Expected GitHub rate limit error") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.RATE_LIMIT, error.failure) }

        val partialTimeout = AppUpdateRepository(app) { url ->
            if (url == official) throw SocketTimeoutException("official timeout")
            throw IOException("proxy unreachable")
        }
        try { partialTimeout.latestRelease(UpdateRoute.DIRECT_THEN_PROXY); fail("Expected network error") }
        catch (error: UpdateException) { assertEquals(UpdateFailure.NETWORK, error.failure) }

        val allTimeout = AppUpdateRepository(app) { throw SocketTimeoutException("timeout") }
        try { allTimeout.latestRelease(UpdateRoute.DIRECT_THEN_PROXY); fail("Expected timeout") }
        catch (_: SocketTimeoutException) {}
    }

    @Test @Suppress("DEPRECATION")
    fun explicitProxyDownloadVerifiesApkAcrossMirrors() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        val installed = pm.getInternalMutablePackageInfo(app.packageName)
        installed.versionName = "1.1.0"
        installed.versionCode = 2
        installed.signatures = arrayOf(Signature("0102"))
        val payload = byteArrayOf(1, 2, 3, 4)
        val digest = "sha256:" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }
        val proxyRelease = release.copy(asset = release.asset!!.copy(digest = digest))
        val official = proxyRelease.asset!!.browser_download_url
        val requested = mutableListOf<String>()
        val repo = AppUpdateRepository(app) { url ->
            requested += url
            when (url) {
                "https://gh-proxy.com/$official" -> Connection { ByteArrayInputStream(byteArrayOf(1, 2)) }
                "https://gh-proxy.org/$official" -> Connection {
                    val archive = PackageInfo().apply {
                        packageName = app.packageName
                        versionName = "1.2.0"
                        versionCode = 3
                        signatures = arrayOf(Signature("0102"))
                    }
                    pm.setPackageArchiveInfo(directory.listFiles()!!.single().absolutePath, archive)
                    ByteArrayInputStream(payload)
                }
                else -> error("Unexpected url $url")
            }
        }
        val progress = mutableListOf<Long>()
        val file = repo.download(proxyRelease, route = UpdateRoute.PROXY_ONLY) { bytes, _ -> progress.add(bytes) }
        assertTrue(file.isFile)
        assertEquals(4L, file.length())
        assertEquals(
            listOf("https://gh-proxy.com/$official", "https://gh-proxy.org/$official"),
            requested,
        )
        assertEquals(listOf(2L, 0L, 4L), progress)
        assertEquals(1, directory.listFiles().orEmpty().size)
    }

    private fun fakeSigningInfo(
        current: Array<Signature>,
        past: Array<Signature>? = null,
    ): SigningInfo = SigningInfo().also { info ->
        val shadow = Shadow.extract<ShadowSigningInfo>(info)
        shadow.setSignatures(current)
        shadow.setPastSigningCertificates(past)
    }

    @Test @Suppress("DEPRECATION")
    fun sameVersionCodeAndDowngradeAreRejectedWithoutRetry() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        pm.getInternalMutablePackageInfo(app.packageName).apply {
            versionName = "1.1.0"
            versionCode = 5
            signatures = arrayOf(Signature("0102"))
        }
        for (candidateCode in listOf(5, 4)) {
            val requested = mutableListOf<String>()
            val repo = AppUpdateRepository(app) { url ->
                requested += url
                Connection {
                    pm.setPackageArchiveInfo(directory.listFiles()!!.single().absolutePath, PackageInfo().apply {
                        packageName = app.packageName
                        versionName = "1.2.0"
                        versionCode = candidateCode
                        signatures = arrayOf(Signature("0102"))
                    })
                    ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
                }
            }
            try {
                repo.download(release, route = UpdateRoute.DIRECT_THEN_PROXY) { _, _ -> }
                fail("Expected versionCode $candidateCode rejection")
            } catch (error: UpdateException) {
                assertEquals(UpdateFailure.INVALID_APK, error.failure)
            }
            assertEquals(listOf(release.asset!!.browser_download_url), requested)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
        }
    }

    @Test @Suppress("DEPRECATION")
    fun api26RequestsLegacySignatureFlagOnly() {
        val repo = AppUpdateRepository(app) { error("unused") }
        assertEquals(PackageManager.GET_SIGNATURES, repo.signatureFlags())
    }

    @Test @Config(sdk = [29]) @Suppress("DEPRECATION")
    fun api29VerifiesSigningInfoAndFallsBackToLegacySignaturesWhenSigningInfoIsNull() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        val installedCert = Signature("0102")
        val rotatedCert = Signature("0506")
        val attackerCert = Signature("0304")
        pm.getInternalMutablePackageInfo(app.packageName).apply {
            versionName = "1.1.0"
            versionCode = 2
            signingInfo = fakeSigningInfo(arrayOf(installedCert))
            signatures = arrayOf(installedCert)
        }

        val repo = AppUpdateRepository(app) { error("unused") }
        assertEquals(
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES,
            repo.signatureFlags(),
        )

        directory.mkdirs()
        val cached = File.createTempFile("release-api29-", ".apk", directory).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        // Case 1: AOSP API 28-33 quirk where archive.signingInfo == null, legacy signatures match.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = null
            signatures = arrayOf(installedCert)
        })
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 2: archive.signingInfo == null and legacy signatures mismatch -> SIGNATURE error.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = null
            signatures = arrayOf(attackerCert)
        })
        assertEquals(UpdateFailure.SIGNATURE, repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 3: archive.signingInfo == null AND signatures == null -> never skips verification.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = null
            signatures = null
        })
        assertEquals(UpdateFailure.SIGNATURE, repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 4: Valid signingInfo with matching signer (even when legacy signatures is null).
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = fakeSigningInfo(arrayOf(installedCert))
            signatures = null
        })
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 5: Valid signingInfo with key rotation history containing installed signer.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = fakeSigningInfo(
                current = arrayOf(rotatedCert),
                past = arrayOf(installedCert, rotatedCert),
            )
            signatures = null
        })
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 6: Non-null signingInfo with wrong cert is authoritative even if legacy signatures matched.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = fakeSigningInfo(arrayOf(attackerCert))
            signatures = arrayOf(installedCert)
        })
        assertEquals(UpdateFailure.SIGNATURE, repo.verifyCachedApk(cached, "v1.2.0"))

        // Case 7: Download path at API 29 succeeds when archive.signingInfo == null and legacy signatures match.
        val downloadRepo = AppUpdateRepository(app) {
            Connection {
                val staged = directory.listFiles()!!.first { it.absolutePath != cached.absolutePath }
                pm.setPackageArchiveInfo(staged.absolutePath, PackageInfo().apply {
                    packageName = app.packageName
                    versionName = "1.2.0"
                    versionCode = 3
                    signingInfo = null
                    signatures = arrayOf(installedCert)
                })
                ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
            }
        }
        val downloaded = downloadRepo.download(release) { _, _ -> }
        assertTrue(downloaded.isFile)
    }

    @Test @Config(sdk = [33]) @Suppress("DEPRECATION")
    fun api33UsesPackageInfoFlagsWithBothSignatureFlagsAndHandlesNullOrValidSigningInfo() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        val installedCert = Signature("0102")
        val attackerCert = Signature("0304")
        pm.getInternalMutablePackageInfo(app.packageName).apply {
            versionName = "1.1.0"
            versionCode = 2
            signingInfo = fakeSigningInfo(arrayOf(installedCert))
            signatures = arrayOf(installedCert)
        }

        val repo = AppUpdateRepository(app) { error("unused") }
        assertEquals(
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES,
            repo.signatureFlags(),
        )

        directory.mkdirs()
        val cached = File.createTempFile("release-api33-", ".apk", directory).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        // Valid signingInfo via API 33 PackageInfoFlags branch.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = fakeSigningInfo(arrayOf(installedCert))
            signatures = null
        })
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))

        // Null signingInfo fallback to legacy signatures via API 33 PackageInfoFlags branch.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = null
            signatures = arrayOf(installedCert)
        })
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))

        // Missing both signingInfo and legacy signatures is still rejected.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = null
            signatures = null
        })
        assertEquals(UpdateFailure.SIGNATURE, repo.verifyCachedApk(cached, "v1.2.0"))

        // Wrong signer via API 33 branch is rejected.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signingInfo = fakeSigningInfo(arrayOf(attackerCert))
            signatures = null
        })
        assertEquals(UpdateFailure.SIGNATURE, repo.verifyCachedApk(cached, "v1.2.0"))

        // Same versionCode is rejected via verifyCachedApk.
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 2
            signingInfo = fakeSigningInfo(arrayOf(installedCert))
        })
        assertEquals(UpdateFailure.INVALID_APK, repo.verifyCachedApk(cached, "v1.2.0"))

        // Missing file is rejected via verifyCachedApk.
        assertTrue(cached.delete())
        assertEquals(UpdateFailure.INVALID_APK, repo.verifyCachedApk(cached, "v1.2.0"))
    }

    @Test fun boundedExecutorsLimitThreadsQueueAndTimeoutIdleWorkers() {
        val requests = AppUpdateRepository.sharedRequests
        assertEquals(AppUpdateRepository.MAX_REQUEST_THREADS, requests.maximumPoolSize)
        assertEquals(AppUpdateRepository.MAX_REQUEST_THREADS, requests.corePoolSize)
        assertTrue(requests.allowsCoreThreadTimeOut())
        assertEquals(AppUpdateRepository.MAX_REQUEST_QUEUE, requests.queue.size + requests.queue.remainingCapacity())

        val disconnects = AppUpdateRepository.sharedDisconnects
        assertEquals(AppUpdateRepository.MAX_DISCONNECT_THREADS, disconnects.maximumPoolSize)
        assertEquals(AppUpdateRepository.MAX_DISCONNECT_THREADS, disconnects.corePoolSize)
        assertTrue(disconnects.allowsCoreThreadTimeOut())
        assertEquals(AppUpdateRepository.MAX_DISCONNECT_QUEUE, disconnects.queue.size + disconnects.queue.remainingCapacity())
    }

    @Test fun saturatedRequestExecutorFailsGracefullyWithoutSpawningExtraThreads() = runBlocking {
        val executor = AppUpdateRepository.newBoundedExecutor("AppUpdate-Test", maxThreads = 1, queueCapacity = 1)
        val started = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val workerName = AtomicReference<String>()
        val workerDaemon = AtomicReference<Boolean>()
        val repo = AppUpdateRepository(app, requestExecutor = executor) {
            workerName.set(Thread.currentThread().name)
            workerDaemon.set(Thread.currentThread().isDaemon)
            started.countDown()
            unblock.await(5, TimeUnit.SECONDS)
            Connection { ByteArrayInputStream("""{"tag_name":"v1.2.0"}""".toByteArray()) }
        }
        try {
            val first = async(Dispatchers.Default) { repo.latestRelease() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val queued = async(Dispatchers.Default) { repo.latestRelease() }
            withTimeout(5_000) { while (executor.queue.isEmpty()) delay(5) }
            assertTrue(workerName.get().startsWith("AppUpdate-Test-"))
            assertEquals(true, workerDaemon.get())
            assertEquals(1, executor.poolSize)
            try {
                repo.latestRelease()
                fail("Expected graceful network failure when executor is saturated")
            } catch (error: UpdateException) {
                assertEquals(UpdateFailure.NETWORK, error.failure)
            }
            assertEquals(1, executor.poolSize)
            unblock.countDown()
            assertEquals("v1.2.0", first.await().tag)
            assertEquals("v1.2.0", queued.await().tag)
        } finally {
            unblock.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun cancellationDisconnectsEvenWhenRequestExecutorIsSaturated() = runBlocking {
        val requestExecutor = AppUpdateRepository.newBoundedExecutor("AppUpdate-Req-Test", maxThreads = 1, queueCapacity = 1)
        val disconnectExecutor = AppUpdateRepository.newBoundedExecutor("AppUpdate-Disc-Test", maxThreads = 1, queueCapacity = 4)
        val started = CountDownLatch(1)
        val connection = Connection {
            object : InputStream() {
                override fun read(): Int {
                    started.countDown()
                    CountDownLatch(1).await(10, TimeUnit.SECONDS)
                    return -1
                }
            }
        }
        val repo = AppUpdateRepository(
            context = app,
            requestExecutor = requestExecutor,
            disconnectExecutor = disconnectExecutor,
        ) { connection }
        try {
            val job = launch(Dispatchers.Default) { repo.download(release) { _, _ -> } }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(connection.disconnected.await(5, TimeUnit.SECONDS))
        } finally {
            requestExecutor.shutdownNow()
            disconnectExecutor.shutdownNow()
        }
    }

    @Test @Suppress("DEPRECATION")
    fun verifyCachedApkDispatchesOffCallerThread() = runBlocking {
        val pm = Shadows.shadowOf(app.packageManager)
        pm.getInternalMutablePackageInfo(app.packageName).apply {
            versionName = "1.1.0"
            versionCode = 2
            signatures = arrayOf(Signature("0102"))
        }
        directory.mkdirs()
        val cached = File.createTempFile("release-offmain-", ".apk", directory).apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        pm.setPackageArchiveInfo(cached.absolutePath, PackageInfo().apply {
            packageName = app.packageName
            versionName = "1.2.0"
            versionCode = 3
            signatures = arrayOf(Signature("0102"))
        })
        val callerThread = Thread.currentThread()
        val verificationThread = AtomicReference<Thread>()
        var dispatchCount = 0
        val trackingIo = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount++
                Dispatchers.IO.dispatch(context) {
                    verificationThread.set(Thread.currentThread())
                    block.run()
                }
            }
        }
        val repo = AppUpdateRepository(app, ioDispatcher = trackingIo) { error("unused") }
        assertNull(repo.verifyCachedApk(cached, "v1.2.0"))
        assertEquals(1, dispatchCount)
        assertNotNull(verificationThread.get())
        assertNotSame(callerThread, verificationThread.get())
    }
}
