package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedMatchState
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.matchConclusionSummary
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.MatchReverifyPhase
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SavedMatchConclusionsTest {
    @get:Rule val strings = AppStringsResourceRule()

    private fun createIsolatedContext(dir: File): Context =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
            override fun getFilesDir(): File = dir
            override fun getDatabasePath(name: String): File =
                File(dir, "db/$name").apply { parentFile?.mkdirs() }
        }

    private fun localizedContext(tag: String): Context {
        val base = RuntimeEnvironment.getApplication()
        val config = Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        return base.createConfigurationContext(config)
    }

    private suspend fun TestScope.awaitUiState(
        vm: AddRemoteViewModel,
        timeoutMs: Long = 10_000L,
        predicate: (AddRemoteUiState) -> Boolean
    ) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (true) {
            runCurrent()
            if (predicate(vm.uiState.value)) return
            check(System.nanoTime() < deadline) {
                "Timed out waiting for AddRemoteUiState (step=${vm.uiState.value.step}, isLoading=${vm.uiState.value.isLoading})"
            }
            withContext(Dispatchers.Default) { delay(5) }
        }
    }

    private suspend fun TestScope.pressAndWait(vm: AddRemoteViewModel, button: RemoteButton) {
        vm.testSignal(button)
        awaitUiState(vm) { !it.isSendingTest }
    }

    private fun tvButton(id: String, label: String, key: ButtonKey, pulse: Int): RemoteButton =
        RemoteButton(
            id = id,
            label = label,
            builtinLabel = key.name,
            key = key,
            rawPattern = listOf(9000, 4500, 560, pulse)
        )

    private fun buildTvFixtureButtons(prefix: String, sourcePulse: Int = 620, mutePulse: Int = 630): List<RemoteButton> = listOf(
        tvButton("${prefix}_power", "电源", ButtonKey.POWER, 560),
        tvButton("${prefix}_source", "信源", ButtonKey.SOURCE, sourcePulse),
        tvButton("${prefix}_mute", "静音", ButtonKey.MUTE, mutePulse),
        tvButton("${prefix}_up", "上", ButtonKey.UP, 640),
        tvButton("${prefix}_down", "下", ButtonKey.DOWN, 650),
        tvButton("${prefix}_left", "左", ButtonKey.LEFT, 660),
        tvButton("${prefix}_right", "右", ButtonKey.RIGHT, 670),
        tvButton("${prefix}_ok", "OK", ButtonKey.OK, 680)
    )

    @Test
    fun tvPairingToRestartLanguageBackupTrashRenameMoveAndRelearnEndToEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("match_conclusions_e2e_").toFile()
        val importDir = Files.createTempDirectory("match_conclusions_import_").toFile()
        val context = createIsolatedContext(dir)
        val importContext = createIsolatedContext(importDir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var coldRepoRef: RemoteRepository? = null
        var importRepoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val importScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val category = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(10, "星河", "Starlight", "xinghe", 1)
            val model = IrRemoteModel("R_tv_10_1", 1, "电视", 10, "星河", "Starlight", 1, "TV-1", 8)
            val fixtureButtons = buildTvFixtureButtons("tv")
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(category)
                override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(model)
                override suspend fun getTestKeysForRemote(remoteId: String) = fixtureButtons[0] to fixtureButtons[1]
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                    id = "tv_partial_match",
                    name = customName ?: "星河 电视",
                    brand = model.brandCn,
                    brandIdx = model.brandIdx,
                    category = DeviceCategory.TV,
                    sourceRemoteId = model.remoteId,
                    buttons = fixtureButtons
                )
            }

            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
                Result.success(TransmissionReceipt(simulated = false))
            }.also { store.put("add", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }

            // 1. Pair: POWER = valid, SOURCE = invalid, D-pad (UP/DOWN/LEFT/RIGHT/OK) = untested.
            val power = fixtureButtons.single { it.key == ButtonKey.POWER }
            val source = fixtureButtons.single { it.key == ButtonKey.SOURCE }
            pressAndWait(vm, power)
            vm.confirmTest(true)
            runCurrent()
            pressAndWait(vm, source)
            vm.confirmTest(false)
            runCurrent()

            // 2. Pre-save confirm summary accurately distinguishes verified, invalid, and untested keys.
            vm.proceedToConfirm()
            awaitUiState(vm) { it.step == AddRemoteStep.CONFIRM }
            val preSaveSummary = vm.uiState.value.pairingSaveSummary()
            assertEquals(listOf(power.id), preSaveSummary.userVerified.map { it.id })
            assertEquals(listOf(source.id), preSaveSummary.userInvalid.map { it.id })
            assertEquals(0, preSaveSummary.inferredCount)
            assertTrue(
                preSaveSummary.untested.map { it.key }.containsAll(
                    listOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT, ButtonKey.OK)
                )
            )

            // 3. Save partial match and verify persisted conclusions & legacy verifiedFunctions.
            var saved: RemoteProfile? = null
            vm.saveRemote("客厅电视") { saved = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (saved == null) delay(10) }
            }
            val savedProfile = checkNotNull(saved)
            assertEquals(listOf("POWER"), savedProfile.verifiedFunctions)
            assertTvThreeOutcomes(savedProfile)

            // 4. Cold restart: close DB/repository completely and re-open fresh RemoteRepository.
            repoScope.coroutineContext[Job]!!.cancelAndJoin()
            repo.close()
            repoRef = null

            val coldRepo = RemoteRepository(context, coldScope).also { coldRepoRef = it }
            coldRepo.awaitLoaded()
            val afterRestart = checkNotNull(coldRepo.getRemote(savedProfile.id))
            assertEquals(listOf("POWER"), afterRestart.verifiedFunctions)
            assertTvThreeOutcomes(afterRestart)

            // 5. Language switch: conclusions stay identical while localized display names follow locale.
            val zhCtx = localizedContext("zh-CN")
            val zhHantCtx = localizedContext("zh-Hant")
            val enCtx = localizedContext("en")
            val jaCtx = localizedContext("ja")
            val restartedPower = afterRestart.buttons.single { it.key == ButtonKey.POWER }
            val restartedSource = afterRestart.buttons.single { it.key == ButtonKey.SOURCE }
            assertEquals("电源", localizedButtonLabel(restartedPower, zhCtx))
            assertEquals("電源", localizedButtonLabel(restartedPower, zhHantCtx))
            assertEquals("Power", localizedButtonLabel(restartedPower, enCtx))
            assertEquals("電源", localizedButtonLabel(restartedPower, jaCtx))
            assertEquals("信源", localizedButtonLabel(restartedSource, zhCtx))
            assertEquals("訊號來源", localizedButtonLabel(restartedSource, zhHantCtx))
            assertEquals("Input", localizedButtonLabel(restartedSource, enCtx))
            assertEquals("入力切替", localizedButtonLabel(restartedSource, jaCtx))
            assertTvThreeOutcomes(afterRestart)

            // 6. Backup export -> decode -> import round-trip & legacy reader compatibility.
            val exported = coldRepo.exportRemotes(id = afterRestart.id)
            val decodedBackup = RemoteBackupCodec.decodeBackup(exported)
            val decodedProfile = decodedBackup.remotes.single()
            assertTvThreeOutcomes(decodedProfile)

            @Serializable
            data class LegacyReaderProfile(val id: String, val verifiedFunctions: List<String> = emptyList())
            @Serializable
            data class LegacyReaderBackup(val version: Int, val remotes: List<LegacyReaderProfile>)
            val legacyJson = Json { ignoreUnknownKeys = true }
            val readByOlderApp = legacyJson.decodeFromString(LegacyReaderBackup.serializer(), exported)
            assertEquals(2, readByOlderApp.version)
            assertEquals(listOf("POWER"), readByOlderApp.remotes.single().verifiedFunctions)

            val importRepo = RemoteRepository(importContext, importScope).also { importRepoRef = it }
            importRepo.awaitLoaded()
            importRepo.importBackup(decodedBackup, mapOf(decodedProfile.id to ConflictChoice.OVERWRITE))
            val imported = checkNotNull(importRepo.getRemote(decodedProfile.id))
            assertTvThreeOutcomes(imported)

            // 7. Trash delete & restore preserves all conclusions.
            assertTrue(coldRepo.deleteRemote(afterRestart.id))
            assertNull(coldRepo.getRemote(afterRestart.id))
            coldRepo.restoreDeleted(afterRestart.id)
            val restoredFromTrash = checkNotNull(coldRepo.getRemote(afterRestart.id))
            assertTvThreeOutcomes(restoredFromTrash)

            // 8. Renaming and moving buttons (grid position + RemotePanelLayout) preserve conclusions.
            val renamedPower = restoredFromTrash.buttons.single { it.key == ButtonKey.POWER }
                .copy(label = "总电源开关", row = 2, col = 1)
            val renamedSource = restoredFromTrash.buttons.single { it.key == ButtonKey.SOURCE }
                .copy(label = "HDMI 输入", row = 3, col = 0)
            coldRepo.updateButton(restoredFromTrash.id, renamedPower)
            coldRepo.updateButton(restoredFromTrash.id, renamedSource)
            coldRepo.updatePanelLayout(
                restoredFromTrash.id,
                RemotePanelLayout(
                    order = listOf("key:${renamedSource.id}", "key:${renamedPower.id}"),
                    hidden = setOf("key:tv_mute")
                )
            )
            val afterRenameAndMove = checkNotNull(coldRepo.getRemote(restoredFromTrash.id))
            assertEquals("总电源开关", afterRenameAndMove.buttons.single { it.key == ButtonKey.POWER }.label)
            assertEquals("HDMI 输入", afterRenameAndMove.buttons.single { it.key == ButtonKey.SOURCE }.label)
            assertTvThreeOutcomes(afterRenameAndMove)

            // 9. Re-learning SOURCE invalidates ONLY SOURCE; POWER stays USER_VERIFIED.
            val controlVm = RemoteControlViewModel(
                remoteId = afterRenameAndMove.id,
                repository = coldRepo
            ).also { store.put("control", it) }
            val currentSource = afterRenameAndMove.buttons.single { it.key == ButtonKey.SOURCE }
            var learnedSaved = false
            controlVm.saveLearnedButton(
                currentSource,
                IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 1690, 560))
            ) { learnedSaved = true }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (!learnedSaved) delay(10) }
            }
            val afterRelearnSource = checkNotNull(coldRepo.getRemote(afterRenameAndMove.id))
            assertEquals(
                ResolvedMatchState.UNTESTED,
                afterRelearnSource.resolveMatchConclusion(
                    afterRelearnSource.buttons.single { it.key == ButtonKey.SOURCE }
                ).state
            )
            assertEquals(
                ResolvedMatchState.USER_VERIFIED,
                afterRelearnSource.resolveMatchConclusion(
                    afterRelearnSource.buttons.single { it.key == ButtonKey.POWER }
                ).state
            )
            assertEquals(listOf("POWER"), afterRelearnSource.verifiedFunctions)

            // 10. Replacing POWER signal invalidates ONLY POWER and removes it from verifiedFunctions.
            val replacedPower = afterRelearnSource.buttons.single { it.key == ButtonKey.POWER }
                .copy(rawPattern = listOf(4500, 4500, 560, 1120))
            coldRepo.updateButton(afterRelearnSource.id, replacedPower)
            val afterReplacePower = checkNotNull(coldRepo.getRemote(afterRelearnSource.id))
            assertEquals(
                ResolvedMatchState.UNTESTED,
                afterReplacePower.resolveMatchConclusion(
                    afterReplacePower.buttons.single { it.key == ButtonKey.POWER }
                ).state
            )
            assertTrue(afterReplacePower.verifiedFunctions.isEmpty())
        } finally {
            withContext(NonCancellable) {
                val vmJobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
                store.clear()
                runCurrent()
                managerRef?.release()
                backgroundScope.coroutineContext.cancelChildren()
                vmJobs.forEach { it.join() }
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                importScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                coldRepoRef?.close()
                importRepoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
                importDir.deleteRecursively()
            }
        }
    }

    private fun assertTvThreeOutcomes(profile: RemoteProfile) {
        val power = profile.buttons.single { it.key == ButtonKey.POWER }
        val source = profile.buttons.single { it.key == ButtonKey.SOURCE }
        val dpad = profile.buttons.filter {
            it.key in setOf(ButtonKey.UP, ButtonKey.DOWN, ButtonKey.LEFT, ButtonKey.RIGHT, ButtonKey.OK)
        }
        val powerConclusion = profile.resolveMatchConclusion(power)
        assertEquals(ResolvedMatchState.USER_VERIFIED, powerConclusion.state)
        assertEquals(MatchConclusionProvenance.USER_CONFIRMED, powerConclusion.provenance)
        assertEquals("POWER", powerConclusion.functionId)
        assertEquals(profile.signalVersionFor(power), powerConclusion.signalVersion)

        val sourceConclusion = profile.resolveMatchConclusion(source)
        assertEquals(ResolvedMatchState.USER_INVALID, sourceConclusion.state)
        assertEquals(MatchConclusionProvenance.USER_CONFIRMED, sourceConclusion.provenance)
        assertEquals("SOURCE", sourceConclusion.functionId)
        assertEquals(profile.signalVersionFor(source), sourceConclusion.signalVersion)

        assertEquals(5, dpad.size)
        for (dirButton in dpad) {
            val dirConclusion = profile.resolveMatchConclusion(dirButton)
            assertEquals(ResolvedMatchState.UNTESTED, dirConclusion.state)
            assertEquals(MatchConclusionProvenance.UNVERIFIED, dirConclusion.provenance)
        }
        val summary = profile.matchConclusionSummary()
        assertEquals(1, summary.userVerified.size)
        assertEquals(1, summary.userInvalid.size)
        assertEquals(0, summary.inferredCount)
        assertEquals(6, summary.untestedCount)
    }

    @Test
    fun demoFailedUnconfirmedNeverSavedAsUserVerifiedAndInferredIsDistinguished() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("match_provenance_").toFile()
        val context = createIsolatedContext(dir)
        val store = ViewModelStore()
        var repoRef: RemoteRepository? = null
        var coldRepoRef: RemoteRepository? = null
        var managerRef: IrTransmitterManager? = null
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val category = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(20, "海蓝", "Ocean", "hailan", 2)
            val r1 = IrRemoteModel("r1", 1, "电视", 20, "海蓝", "Ocean", 1, "M1", 5)
            val r2 = IrRemoteModel("r2", 1, "电视", 20, "海蓝", "Ocean", 2, "M2", 5)
            // r1 and r2 share identical static signals for MUTE (700) and VOLUME_UP (710),
            // while POWER and SOURCE differ so cross-model derivation applies only to shared signals.
            fun buttonsFor(remoteId: String): List<RemoteButton> {
                val powerPulse = if (remoteId == "r1") 560 else 580
                val sourcePulse = if (remoteId == "r1") 610 else 620
                return listOf(
                    tvButton("${remoteId}_power", "电源", ButtonKey.POWER, powerPulse),
                    tvButton("${remoteId}_source", "信源", ButtonKey.SOURCE, sourcePulse),
                    tvButton("${remoteId}_mute", "静音", ButtonKey.MUTE, 700),
                    tvButton("${remoteId}_vol_up", "音量+", ButtonKey.VOLUME_UP, 710),
                    tvButton("${remoteId}_ok", "OK", ButtonKey.OK, 720)
                )
            }
            val catalog = object : IrCatalog {
                override suspend fun getCategories() = listOf(category)
                override suspend fun getCategoriesForBrand(brandIdx: Int) = listOf(category)
                override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
                override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(r1, r2)
                override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                    val keys = buttonsFor(remoteId)
                    return keys[0] to keys[1]
                }
                override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                    id = model.remoteId,
                    name = customName ?: model.modelName,
                    brand = model.brandCn,
                    brandIdx = model.brandIdx,
                    category = DeviceCategory.TV,
                    sourceRemoteId = model.remoteId,
                    buttons = buttonsFor(model.remoteId)
                )
            }

            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            val manager = IrTransmitterManager(context, backgroundScope).also { managerRef = it }
            var transmitMode = "real"
            val vm = AddRemoteViewModel(catalog, repo, manager, initialBrand = brand) { _, _ ->
                when (transmitMode) {
                    "demo" -> Result.success(TransmissionReceipt(simulated = true))
                    "fail" -> Result.failure(IOException("transmitter disconnected"))
                    else -> Result.success(TransmissionReceipt(simulated = false))
                }
            }.also { store.put("add", it) }

            awaitUiState(vm) { it.step == AddRemoteStep.WIZARD && !it.isLoading }
            val r1Buttons = buttonsFor("r1")

            // 1. Demo send on r1_power -> cannot confirm.
            transmitMode = "demo"
            pressAndWait(vm, r1Buttons.single { it.key == ButtonKey.POWER })
            assertFalse(vm.uiState.value.canConfirmTest)
            vm.confirmTest(true)
            runCurrent()

            // 2. Failed send on r1_source -> cannot confirm.
            transmitMode = "fail"
            pressAndWait(vm, r1Buttons.single { it.key == ButtonKey.SOURCE })
            assertFalse(vm.uiState.value.canConfirmTest)

            // 3. Real send without confirmation on r1_ok -> remains untested.
            transmitMode = "real"
            pressAndWait(vm, r1Buttons.single { it.key == ButtonKey.OK })
            assertTrue(vm.uiState.value.canConfirmTest)
            // Intentionally skip confirmTest and test MUTE directly.

            // 4. Directly confirm r1_mute = VALID and r1_vol_up = INVALID on r1.
            pressAndWait(vm, r1Buttons.single { it.key == ButtonKey.MUTE })
            vm.confirmTest(true)
            runCurrent()
            pressAndWait(vm, r1Buttons.single { it.key == ButtonKey.VOLUME_UP })
            vm.confirmTest(false)
            runCurrent()

            // 5. Switch to r2: MUTE and VOLUME_UP are algorithm-inferred from r1's identical static signals.
            vm.selectModel(1)
            awaitUiState(vm) { it.currentRemote?.remoteId == "r2" && !it.isLoading }
            val r2Buttons = buttonsFor("r2")
            // Directly confirm r2_power = VALID.
            pressAndWait(vm, r2Buttons.single { it.key == ButtonKey.POWER })
            vm.confirmTest(true)
            runCurrent()
            // Send r2_source in demo mode and r2_ok unconfirmed -> both must remain UNTESTED.
            transmitMode = "demo"
            pressAndWait(vm, r2Buttons.single { it.key == ButtonKey.SOURCE })
            transmitMode = "real"
            pressAndWait(vm, r2Buttons.single { it.key == ButtonKey.OK })

            vm.proceedToConfirm()
            awaitUiState(vm) { it.step == AddRemoteStep.CONFIRM }
            val confirmSummary = vm.uiState.value.pairingSaveSummary()
            assertEquals(listOf("r2_power"), confirmSummary.userVerified.map { it.id })
            assertEquals(listOf("r2_mute"), confirmSummary.inferredValid.map { it.id })
            assertEquals(listOf("r2_vol_up"), confirmSummary.inferredInvalid.map { it.id })
            assertEquals(setOf("r2_source", "r2_ok"), confirmSummary.untested.map { it.id }.toSet())

            var saved: RemoteProfile? = null
            vm.saveRemote("海蓝 电视") { saved = it }
            withContext(Dispatchers.Default) {
                withTimeout(10_000) { while (saved == null) delay(10) }
            }
            val savedR2 = checkNotNull(saved)
            // Only directly user-confirmed positive function goes into verifiedFunctions!
            assertEquals(listOf("POWER"), savedR2.verifiedFunctions)
            assertEquals(ResolvedMatchState.USER_VERIFIED, savedR2.resolveMatchConclusion(savedR2.buttons.single { it.key == ButtonKey.POWER }).state)
            assertEquals(ResolvedMatchState.INFERRED_VALID, savedR2.resolveMatchConclusion(savedR2.buttons.single { it.key == ButtonKey.MUTE }).state)
            assertEquals(ResolvedMatchState.INFERRED_INVALID, savedR2.resolveMatchConclusion(savedR2.buttons.single { it.key == ButtonKey.VOLUME_UP }).state)
            assertEquals(ResolvedMatchState.UNTESTED, savedR2.resolveMatchConclusion(savedR2.buttons.single { it.key == ButtonKey.SOURCE }).state)
            assertEquals(ResolvedMatchState.UNTESTED, savedR2.resolveMatchConclusion(savedR2.buttons.single { it.key == ButtonKey.OK }).state)

            // Cold restart preserves exact distinction between USER_CONFIRMED, ALGORITHM_INFERRED, and UNVERIFIED.
            repoScope.coroutineContext[Job]!!.cancelAndJoin()
            repo.close()
            repoRef = null

            val coldRepo = RemoteRepository(context, coldScope).also { coldRepoRef = it }
            coldRepo.awaitLoaded()
            val reloaded = checkNotNull(coldRepo.getRemote("r2"))
            assertEquals(listOf("POWER"), reloaded.verifiedFunctions)
            assertEquals(MatchConclusionProvenance.USER_CONFIRMED, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.POWER }).provenance)
            assertEquals(MatchConclusionProvenance.ALGORITHM_INFERRED, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.MUTE }).provenance)
            assertEquals(MatchConclusionOutcome.VALID, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.MUTE }).outcome)
            assertEquals(MatchConclusionProvenance.ALGORITHM_INFERRED, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.VOLUME_UP }).provenance)
            assertEquals(MatchConclusionOutcome.INVALID, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.VOLUME_UP }).outcome)
            assertEquals(MatchConclusionProvenance.UNVERIFIED, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.SOURCE }).provenance)
            assertEquals(MatchConclusionProvenance.UNVERIFIED, reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.OK }).provenance)
        } finally {
            withContext(NonCancellable) {
                val vmJobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
                store.clear()
                runCurrent()
                managerRef?.release()
                backgroundScope.coroutineContext.cancelChildren()
                vmJobs.forEach { it.join() }
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                coldRepoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun legacyPositiveOnlyBackupsAndFileMigrationLoadCleanlyAndDetectStaleSignalVersion() = runBlocking {
        val dir = Files.createTempDirectory("match_legacy_migration_").toFile()
        val context = createIsolatedContext(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repo: RemoteRepository? = null
        try {
            // 1. Legacy v1/v2 backup JSON containing ONLY positive verifiedFunctions and no matchConclusion field.
            val legacyBackupJson = """
                {
                  "format": "rimoat.backup",
                  "version": 2,
                  "remotes": [
                    {
                      "id": "legacy_backup_tv",
                      "name": "旧版电视",
                      "category": "TV",
                      "sourceRemoteId": "R_tv_1_1",
                      "verifiedFunctions": ["电源"],
                      "buttons": [
                        {"id": "p", "label": "电源", "rawPattern": [9000, 4500, 560]},
                        {"id": "s", "label": "信源", "rawPattern": [9000, 4500, 620]},
                        {"id": "u", "label": "上", "rawPattern": [9000, 4500, 640]}
                      ]
                    }
                  ]
                }
            """.trimIndent()
            val decoded = RemoteBackupCodec.decodeBackup(legacyBackupJson).remotes.single()
            assertEquals(listOf("POWER"), decoded.verifiedFunctions)
            val legacyPower = decoded.resolveMatchConclusion(decoded.buttons.single { it.id == "p" })
            assertEquals(ResolvedMatchState.USER_VERIFIED, legacyPower.state)
            assertTrue(legacyPower.isLegacyPositiveOnly)
            assertEquals(ResolvedMatchState.UNTESTED, decoded.resolveMatchConclusion(decoded.buttons.single { it.id == "s" }).state)
            assertEquals(ResolvedMatchState.UNTESTED, decoded.resolveMatchConclusion(decoded.buttons.single { it.id == "u" }).state)

            // 2. Legacy file-based storage (filesDir/remotes/*.json) migrated to Room on startup.
            val legacyFileProfile = """
                {
                  "id": "legacy_file_tv",
                  "name": "旧文件电视",
                  "category": "TV",
                  "sourceRemoteId": "R_tv_2_1",
                  "verifiedFunctions": ["电源", "VOLUME_UP"],
                  "buttons": [
                    {"id": "p", "label": "电源", "rawPattern": [9000, 4500, 560]},
                    {"id": "v", "label": "音量+", "rawPattern": [9000, 4500, 590]},
                    {"id": "s", "label": "信源", "rawPattern": [9000, 4500, 620]}
                  ]
                }
            """.trimIndent()
            File(dir, "remotes").apply { mkdirs() }
                .let { File(it, "legacy_file_tv.json") }
                .writeText(legacyFileProfile)

            repo = RemoteRepository(context, scope)
            repo.awaitLoaded()
            val migrated = checkNotNull(repo.getRemote("legacy_file_tv"))
            assertEquals(listOf("POWER", "VOLUME_UP"), migrated.verifiedFunctions)
            assertEquals(ResolvedMatchState.USER_VERIFIED, migrated.resolveMatchConclusion(migrated.buttons.single { it.id == "p" }).state)
            assertEquals(ResolvedMatchState.USER_VERIFIED, migrated.resolveMatchConclusion(migrated.buttons.single { it.id == "v" }).state)
            assertEquals(ResolvedMatchState.UNTESTED, migrated.resolveMatchConclusion(migrated.buttons.single { it.id == "s" }).state)

            // 3. Stale signalVersion mismatch invalidates only the tampered button during resolution & normalization.
            val power = tvButton("p", "电源", ButtonKey.POWER, 560)
            val source = tvButton("s", "信源", ButtonKey.SOURCE, 620)
            val base = RemoteProfile(
                id = "stale_check",
                name = "TV",
                category = DeviceCategory.TV,
                sourceRemoteId = "R_tv_3_1",
                buttons = listOf(power, source),
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
            )
            val withConclusions = base.copy(
                buttons = listOf(
                    power.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "POWER",
                            signalVersion = base.signalVersionFor(power),
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    ),
                    source.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "SOURCE",
                            signalVersion = base.signalVersionFor(source),
                            outcome = MatchConclusionOutcome.INVALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    )
                ),
                verifiedFunctions = listOf("POWER")
            )
            // Mutate ONLY power's raw pattern without touching its stored matchConclusion.
            val mutatedPowerSignal = withConclusions.copy(
                buttons = withConclusions.buttons.map { btn ->
                    if (btn.id == "p") btn.copy(rawPattern = listOf(4500, 4500, 560)) else btn
                }
            )
            assertNotEquals(
                mutatedPowerSignal.signalVersionFor(mutatedPowerSignal.buttons.first()),
                mutatedPowerSignal.buttons.first().matchConclusion?.signalVersion
            )
            assertEquals(
                ResolvedMatchState.UNTESTED,
                mutatedPowerSignal.resolveMatchConclusion(mutatedPowerSignal.buttons.first()).state
            )
            assertEquals(
                ResolvedMatchState.USER_INVALID,
                mutatedPowerSignal.resolveMatchConclusion(mutatedPowerSignal.buttons[1]).state
            )
            val normalized = LegacyRemoteMigration.normalizeKeys(mutatedPowerSignal)
            assertNull(normalized.buttons.first().matchConclusion)
            assertNotNull(normalized.buttons[1].matchConclusion)
            assertTrue(normalized.verifiedFunctions.isEmpty())
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun controlViewModelReverifyGuardsDemoAndFailureAndPersistsRealConfirmation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val dir = Files.createTempDirectory("match_reverify_").toFile()
        val context = createIsolatedContext(dir)
        val store = ViewModelStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var repoRef: RemoteRepository? = null
        var coldRepoRef: RemoteRepository? = null
        try {
            val repo = RemoteRepository(context, repoScope).also { repoRef = it }
            repo.awaitLoaded()
            val buttons = buildTvFixtureButtons("tv")
            val power = buttons.single { it.key == ButtonKey.POWER }
            val source = buttons.single { it.key == ButtonKey.SOURCE }
            val base = RemoteProfile(
                id = "reverify_tv",
                name = "客厅电视",
                category = DeviceCategory.TV,
                sourceRemoteId = "R_tv_10_1",
                buttons = buttons,
                keySchemaVersion = LegacyRemoteMigration.KEY_SCHEMA_VERSION
            )
            val seeded = base.copy(
                buttons = buttons.map { btn ->
                    when (btn.key) {
                        ButtonKey.POWER -> btn.copy(
                            matchConclusion = ButtonMatchConclusion(
                                functionId = "POWER",
                                signalVersion = base.signalVersionFor(btn),
                                outcome = MatchConclusionOutcome.VALID,
                                provenance = MatchConclusionProvenance.USER_CONFIRMED
                            )
                        )
                        ButtonKey.SOURCE -> btn.copy(
                            matchConclusion = ButtonMatchConclusion(
                                functionId = "SOURCE",
                                signalVersion = base.signalVersionFor(btn),
                                outcome = MatchConclusionOutcome.INVALID,
                                provenance = MatchConclusionProvenance.USER_CONFIRMED
                            )
                        )
                        else -> btn
                    }
                },
                verifiedFunctions = listOf("POWER")
            )
            repo.saveRemote(seeded)

            var sendMode = "demo"
            val executor = RemoteCommandExecutor(
                readProfile = { id -> repo.getRemote(id) },
                commitSettings = { _, _ -> },
                encoder = null,
                route = { if (sendMode == "demo") TransmitterType.MOCK else TransmitterType.BUILT_IN },
                transmit = { _, _, _, before ->
                    before()
                    when (sendMode) {
                        "demo" -> TransmissionReceipt(simulated = true)
                        "fail" -> throw IOException("IR busy")
                        else -> TransmissionReceipt(simulated = false)
                    }
                }
            )
            val vm = RemoteControlViewModel(
                remoteId = seeded.id,
                repository = repo,
                commandExecutor = executor
            ).also { store.put("control", it) }

            val targetSource = repo.getRemote(seeded.id)!!.buttons.single { it.key == ButtonKey.SOURCE }

            // 1. Demo send must block confirmation and leave SOURCE as USER_INVALID.
            vm.testReverifyButton(targetSource)
            withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    while (vm.reverifyState.value.phase != MatchReverifyPhase.DEMO_BLOCKED) delay(10)
                }
            }
            vm.confirmReverifyButton(targetSource.id, responded = true)
            runCurrent()
            assertEquals(
                ResolvedMatchState.USER_INVALID,
                repo.getRemote(seeded.id)!!.resolveMatchConclusion(targetSource).state
            )

            // 2. Failed send must block confirmation and leave SOURCE as USER_INVALID.
            sendMode = "fail"
            vm.testReverifyButton(targetSource)
            withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    while (vm.reverifyState.value.phase != MatchReverifyPhase.SEND_FAILED) delay(10)
                }
            }
            vm.confirmReverifyButton(targetSource.id, responded = true)
            runCurrent()
            assertEquals(
                ResolvedMatchState.USER_INVALID,
                repo.getRemote(seeded.id)!!.resolveMatchConclusion(targetSource).state
            )

            // 3. Real send succeeds -> user confirms Responded -> persists USER_VERIFIED across cold restart.
            sendMode = "real"
            vm.testReverifyButton(targetSource)
            withContext(Dispatchers.Default) {
                withTimeout(5_000) {
                    while (vm.reverifyState.value.phase != MatchReverifyPhase.AWAITING_CONFIRMATION) delay(10)
                }
            }
            var confirmed = false
            vm.confirmReverifyButton(targetSource.id, responded = true) { confirmed = true }
            withContext(Dispatchers.Default) {
                withTimeout(5_000) { while (!confirmed) delay(10) }
            }

            repoScope.coroutineContext[Job]!!.cancelAndJoin()
            repo.close()
            repoRef = null

            val coldRepo = RemoteRepository(context, coldScope).also { coldRepoRef = it }
            coldRepo.awaitLoaded()
            val reloaded = checkNotNull(coldRepo.getRemote(seeded.id))
            assertEquals(listOf("POWER", "SOURCE"), reloaded.verifiedFunctions)
            assertEquals(
                ResolvedMatchState.USER_VERIFIED,
                reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.SOURCE }).state
            )
            assertEquals(
                ResolvedMatchState.USER_VERIFIED,
                reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.POWER }).state
            )
            assertEquals(
                ResolvedMatchState.UNTESTED,
                reloaded.resolveMatchConclusion(reloaded.buttons.single { it.key == ButtonKey.UP }).state
            )
        } finally {
            withContext(NonCancellable) {
                val vmJobs = store.keys().mapNotNull { store[it]?.viewModelScope?.coroutineContext?.get(Job) }
                store.clear()
                runCurrent()
                vmJobs.forEach { it.join() }
                repoScope.coroutineContext[Job]?.cancelAndJoin()
                coldScope.coroutineContext[Job]?.cancelAndJoin()
                repoRef?.close()
                coldRepoRef?.close()
                Dispatchers.resetMain()
                dir.deleteRecursively()
            }
        }
    }
}
