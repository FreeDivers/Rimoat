package org.qinyan.rimoat

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingCandidateStatus
import org.qinyan.rimoat.ui.viewmodel.PairingModelCache
import org.qinyan.rimoat.ui.viewmodel.PairingObservation
import org.qinyan.rimoat.ui.viewmodel.PairingProgressStore
import org.qinyan.rimoat.ui.viewmodel.PairingResult
import org.qinyan.rimoat.ui.viewmodel.PairingSignalGroup
import org.qinyan.rimoat.ui.viewmodel.isAvailableForPairing
import org.qinyan.rimoat.ui.viewmodel.isStaticPairingKey
import org.qinyan.rimoat.ui.viewmodel.mergeModelPairingButtons
import org.qinyan.rimoat.ui.viewmodel.pairingFingerprint
import org.qinyan.rimoat.ui.viewmodel.selectRecommendedNextKey
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ceil
import kotlin.time.Duration.Companion.minutes

/**
 * Repeatable offline evaluation of Rimoat's static-key pairing recommendation against
 * sequential candidate trial, reading the bundled catalog_v1.db read-only through
 * IrDatabaseRepository, PairingModelCache, PairingSignalGroups, and PairingProgressStore.
 *
 * Stateful AC protocols (category 2 / ac_index.json) are audited separately because AC
 * frames encode full appliance state rather than independent static per-key pulses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PairingMatchQualityEvaluationTest {
    @get:Rule val strings = AppStringsResourceRule()

    private val appContext get() = RuntimeEnvironment.getApplication()

    @Test
    fun replayStaticTvCaptureAndAutomaticTrials() = runTest(timeout = 5.minutes) {
        PairingQualityReplay(appContext, this).evaluate(TV_CATEGORY_ID)
    }

    @Test
    fun replayStatefulAcCaptureAndAutomaticTrials() = runTest(timeout = 5.minutes) {
        PairingQualityReplay(appContext, this).evaluate(AC_CATEGORY_ID)
    }

    private data class StaticFunctionKey(
        val key: ButtonKey? = null,
        val sourceKeyType: Int? = null,
        val sourceLabel: String? = null
    )

    private data class PressCycleKey(
        val first: IrSignal,
        val alternate: IrSignal?
    )

    private data class TransmittedSignalKey(
        val function: StaticFunctionKey,
        val signal: IrSignal
    )

    private data class CohortBrand(
        val category: IrCategory,
        val brand: IrBrand,
        val remotes: List<IrRemoteModel>
    )

    private data class CrossBrandCluster(
        val label: String,
        val category: IrCategory,
        val sharedKeyCount: Int,
        val brands: List<CohortBrand>
    )

    private data class PreparedCohortPool(
        val label: String,
        val category: IrCategory,
        val brand: IrBrand,
        val remotes: List<IrRemoteModel>,
        val cache: PairingModelCache,
        val mergedButtonsByRemote: Map<String, List<RemoteButton>>,
        val buttonsByIdByRemote: Map<String, Map<String, RemoteButton>>,
        val commonGroupsByRemote: Map<String, List<PairingSignalGroup>>
    ) {
        val loadedButtons: Map<String, List<RemoteButton>?> get() = cache.loadedButtons
        val signalGroups: Map<String, Map<String, PairingSignalGroup>> get() = cache.allSignalGroups
    }

    private enum class SignalOracleMode {
        /** Matches PairingSignalGroups's ordered press-cycle equivalence model. */
        PRESS_CYCLE_EXACT,
        /** Simulates a physical receiver accepting either primary or alternate frame on one press. */
        PHYSICAL_SINGLE_FRAME
    }

    private enum class MultiSolutionClass {
        UNIQUE,
        COMPLETELY_EQUIVALENT,
        COMMON_KEYS_ONLY,
        STILL_DISTINGUISHABLE
    }

    private data class TargetRunMetrics(
        val targetRemoteId: String,
        val chosenRemoteId: String,
        val presses: Int,
        val duplicateSignalPresses: Int,
        val falseExcluded: Boolean,
        val activeCandidateCount: Int,
        val multiSolutionClass: MultiSolutionClass,
        val hasSharedSignalConflict: Boolean,
        val matchedCommonKeys: Int,
        val totalCommonKeys: Int,
        val commonStagePresses: Int = presses,
        val commonStageDuplicatePresses: Int = duplicateSignalPresses,
        val commonStageMultiClass: MultiSolutionClass = multiSolutionClass,
        val commonStageMatchedCommonKeys: Int = matchedCommonKeys,
        val falseExclusionTriggerKey: String? = null,
        val falseExclusionCausedByAlternateOverlap: Boolean = false
    )

    private data class AggregateMetrics(
        val label: String,
        val brandCount: Int,
        val targetCount: Int,
        val medianPresses: Double,
        val p90Presses: Int,
        val maxPresses: Int,
        val totalDuplicatePresses: Int,
        val falseExclusions: Int,
        val multiSolutionCount: Int,
        val completelyEquivalentCount: Int,
        val commonKeysOnlyCount: Int,
        val stillDistinguishableCount: Int,
        val sharedSignalConflictCount: Int,
        val matchedCommonKeys: Int,
        val totalCommonKeys: Int,
        val fullCommonKeyMatchTargets: Int,
        val commonStageMedianPresses: Double,
        val commonStageP90Presses: Int,
        val commonStageMultiCount: Int,
        val commonStageCompletelyEquivalentCount: Int,
        val commonStageCommonKeysOnlyCount: Int,
        val commonStageStillDistinguishableCount: Int,
        val commonStageMatchedCommonKeys: Int
    ) {
        val multiSolutionRatio: Double
            get() = if (targetCount == 0) 0.0 else multiSolutionCount.toDouble() / targetCount
        val commonKeyAgreementRatio: Double
            get() = if (totalCommonKeys == 0) 1.0 else matchedCommonKeys.toDouble() / totalCommonKeys
        val commonStageCommonKeyAgreementRatio: Double
            get() = if (totalCommonKeys == 0) 1.0 else commonStageMatchedCommonKeys.toDouble() / totalCommonKeys
        val meanDuplicatePresses: Double
            get() = if (targetCount == 0) 0.0 else totalDuplicatePresses.toDouble() / targetCount
    }

    /**
     * In-memory read-through cache over IrDatabaseRepository so deterministic cohort discovery
     * and repeated evaluations do not re-inflate the same read-only SQLite rows.
     */
    private class ReadOnlyCachingCatalog(private val delegate: IrCatalog) : IrCatalog by delegate {
        private val profileCache = HashMap<String, RemoteProfile>()
        private val testKeysCache = HashMap<String, Pair<RemoteButton?, RemoteButton?>>()
        private val remotesCache = HashMap<Pair<Int, Int>, List<IrRemoteModel>>()
        private val brandsCache = HashMap<Int, List<IrBrand>>()
        private var categoriesCache: List<IrCategory>? = null

        override suspend fun getCategories(): List<IrCategory> =
            categoriesCache ?: delegate.getCategories().also { categoriesCache = it }

        override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String): List<IrBrand> {
            if (searchQuery.isNotEmpty()) return delegate.getBrandsForCategory(categoryId, searchQuery)
            return brandsCache.getOrPut(categoryId) { delegate.getBrandsForCategory(categoryId, "") }
        }

        override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int): List<IrRemoteModel> =
            remotesCache.getOrPut(categoryId to brandIdx) { delegate.getRemotesForBrand(categoryId, brandIdx) }

        override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> =
            testKeysCache.getOrPut(remoteId) { delegate.getTestKeysForRemote(remoteId) }

        override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
            if (customName != null) return delegate.buildRemoteProfile(model, customName)
            return profileCache.getOrPut(model.remoteId) { delegate.buildRemoteProfile(model, null) }
        }
    }

    @Test
    fun evaluateSequentialVsRecommendedAcrossRepresentativeCohorts() = runBlocking {
        val assetBefore = hashBundledAsset(CATALOG_ASSET_NAME)
        val catalog = ReadOnlyCachingCatalog(IrDatabaseRepository(appContext))

        val highBrands = selectHighCandidateCohort(catalog)
        val lowBrands = selectLowCandidateCohort(catalog)
        val crossClusters = discoverCrossBrandCohorts(catalog)
        val crossPerBrands = crossClusters.flatMap { it.brands }

        assertEquals("High-candidate cohort should select 4 representative brands", 4, highBrands.size)
        assertTrue(
            "Every high-candidate brand should have at least 40 candidates",
            highBrands.all { it.remotes.size >= 40 }
        )
        assertEquals("Low-candidate cohort should cover 6 static categories", 6, lowBrands.size)
        assertTrue(
            "Every low-candidate brand should have 2..5 candidates",
            lowBrands.all { it.remotes.size in 2..5 }
        )
        assertEquals("Cross-brand cohort should discover 3 clusters (STB, FAN, TV)", 3, crossClusters.size)
        assertTrue(
            "Every cross-brand cluster should contain at least 3 sharing brands",
            crossClusters.all { it.brands.size >= 3 }
        )

        val highSeqRuns = mutableListOf<TargetRunMetrics>()
        val highRecRuns = mutableListOf<TargetRunMetrics>()
        val highBrandReports = mutableListOf<Pair<AggregateMetrics, AggregateMetrics>>()
        for (item in highBrands) {
            val pool = preparePool(
                label = "${item.category.code}/${item.brand.nameEn.ifBlank { item.brand.nameCn }}#${item.brand.brandIdx}",
                category = item.category,
                brand = item.brand,
                remotes = item.remotes,
                catalog = catalog
            )
            val seqRuns = item.remotes.map { runSequentialForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val recRuns = item.remotes.map { runRecommendedForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val seqAgg = aggregate(pool.label, 1, seqRuns)
            val recAgg = aggregate(pool.label, 1, recRuns)
            highBrandReports += seqAgg to recAgg
            highSeqRuns += seqRuns
            highRecRuns += recRuns

            assertEquals("Zero false exclusions for ${pool.label}", 0, recAgg.falseExclusions)
            assertEquals("Zero shared-key conflicts at full disambiguation for ${pool.label}", 0, recAgg.sharedSignalConflictCount)
            assertTrue(
                "Recommended P90 (${recAgg.p90Presses}) should beat sequential P90 (${seqAgg.p90Presses}) on ${pool.label}",
                recAgg.p90Presses < seqAgg.p90Presses
            )
            assertTrue(
                "Recommended median (${recAgg.medianPresses}) should not exceed sequential median (${seqAgg.medianPresses}) on ${pool.label}",
                recAgg.medianPresses <= seqAgg.medianPresses
            )
            assertTrue(
                "Recommended duplicate presses (${recAgg.totalDuplicatePresses}) should beat sequential (${seqAgg.totalDuplicatePresses}) on ${pool.label}",
                recAgg.totalDuplicatePresses < seqAgg.totalDuplicatePresses
            )
            assertTrue(
                "Recommended common-key agreement (${recAgg.commonKeyAgreementRatio}) should be >= sequential (${seqAgg.commonKeyAgreementRatio}) on ${pool.label}",
                recAgg.commonKeyAgreementRatio >= seqAgg.commonKeyAgreementRatio
            )
        }

        val lowSeqRuns = mutableListOf<TargetRunMetrics>()
        val lowRecRuns = mutableListOf<TargetRunMetrics>()
        val lowBrandReports = mutableListOf<Pair<AggregateMetrics, AggregateMetrics>>()
        for (item in lowBrands) {
            val pool = preparePool(
                label = "${item.category.code}/${item.brand.nameEn.ifBlank { item.brand.nameCn }}#${item.brand.brandIdx}",
                category = item.category,
                brand = item.brand,
                remotes = item.remotes,
                catalog = catalog
            )
            val seqRuns = item.remotes.map { runSequentialForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val recRuns = item.remotes.map { runRecommendedForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val seqAgg = aggregate(pool.label, 1, seqRuns)
            val recAgg = aggregate(pool.label, 1, recRuns)
            lowBrandReports += seqAgg to recAgg
            lowSeqRuns += seqRuns
            lowRecRuns += recRuns

            assertEquals("Zero false exclusions for low-candidate ${pool.label}", 0, recAgg.falseExclusions)
            assertEquals("Zero shared-key conflicts for ${pool.label}", 0, recAgg.sharedSignalConflictCount)
            assertTrue(
                "Recommended duplicates (${recAgg.totalDuplicatePresses}) <= sequential (${seqAgg.totalDuplicatePresses}) on ${pool.label}",
                recAgg.totalDuplicatePresses <= seqAgg.totalDuplicatePresses
            )
            assertTrue(
                "Recommended common-key agreement >= sequential on ${pool.label}",
                recAgg.commonKeyAgreementRatio >= seqAgg.commonKeyAgreementRatio
            )
        }

        val crossPerBrandSeqRuns = mutableListOf<TargetRunMetrics>()
        val crossPerBrandRecRuns = mutableListOf<TargetRunMetrics>()
        for (item in crossPerBrands) {
            val pool = preparePool(
                label = "${item.category.code}/${item.brand.nameEn.ifBlank { item.brand.nameCn }}#${item.brand.brandIdx}",
                category = item.category,
                brand = item.brand,
                remotes = item.remotes,
                catalog = catalog
            )
            val seqRuns = item.remotes.map { runSequentialForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val recRuns = item.remotes.map { runRecommendedForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            crossPerBrandSeqRuns += seqRuns
            crossPerBrandRecRuns += recRuns
        }

        val crossPooledSeqRuns = mutableListOf<TargetRunMetrics>()
        val crossPooledRecRuns = mutableListOf<TargetRunMetrics>()
        val crossPoolReports = mutableListOf<Pair<AggregateMetrics, AggregateMetrics>>()
        crossClusters.forEachIndexed { idx, cluster ->
            val combinedRemotes = cluster.brands.flatMap { it.remotes }
            val syntheticBrand = IrBrand(
                brandIdx = 900_000 + idx,
                nameCn = cluster.label,
                nameEn = cluster.label,
                pinyin = cluster.label,
                remoteCount = combinedRemotes.size
            )
            val pool = preparePool(
                label = cluster.label,
                category = cluster.category,
                brand = syntheticBrand,
                remotes = combinedRemotes,
                catalog = catalog
            )
            val seqRuns = combinedRemotes.map { runSequentialForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val recRuns = combinedRemotes.map { runRecommendedForTarget(pool, it.remoteId, SignalOracleMode.PRESS_CYCLE_EXACT) }
            val seqAgg = aggregate(pool.label, cluster.brands.size, seqRuns)
            val recAgg = aggregate(pool.label, cluster.brands.size, recRuns)
            crossPoolReports += seqAgg to recAgg
            crossPooledSeqRuns += seqRuns
            crossPooledRecRuns += recRuns

            assertEquals("Zero false exclusions on pooled cross-brand ${pool.label}", 0, recAgg.falseExclusions)
            assertTrue(
                "Pooled cross-brand ${pool.label} should preserve completely equivalent cross-brand schemes or achieve 0 duplicates",
                recAgg.totalDuplicatePresses <= seqAgg.totalDuplicatePresses
            )
        }

        val highSeq = aggregate("HIGH_CANDIDATE", highBrands.size, highSeqRuns)
        val highRec = aggregate("HIGH_CANDIDATE", highBrands.size, highRecRuns)
        val lowSeq = aggregate("LOW_CANDIDATE", lowBrands.size, lowSeqRuns)
        val lowRec = aggregate("LOW_CANDIDATE", lowBrands.size, lowRecRuns)
        val crossBrandSeq = aggregate("CROSS_BRAND_PER_BRAND", crossPerBrands.size, crossPerBrandSeqRuns)
        val crossBrandRec = aggregate("CROSS_BRAND_PER_BRAND", crossPerBrands.size, crossPerBrandRecRuns)
        val crossPooledSeq = aggregate("CROSS_BRAND_POOLED", crossPerBrands.size, crossPooledSeqRuns)
        val crossPooledRec = aggregate("CROSS_BRAND_POOLED", crossPerBrands.size, crossPooledRecRuns)

        val overallSingleBrandSeq = aggregate(
            "OVERALL_SINGLE_BRAND",
            highBrands.size + lowBrands.size + crossPerBrands.size,
            highSeqRuns + lowSeqRuns + crossPerBrandSeqRuns
        )
        val overallSingleBrandRec = aggregate(
            "OVERALL_SINGLE_BRAND",
            highBrands.size + lowBrands.size + crossPerBrands.size,
            highRecRuns + lowRecRuns + crossPerBrandRecRuns
        )

        // Core deterministic regression assertions across the entire evaluation suite.
        assertEquals(0, overallSingleBrandSeq.falseExclusions)
        assertEquals(0, overallSingleBrandRec.falseExclusions)
        assertEquals(0, overallSingleBrandRec.sharedSignalConflictCount)
        assertTrue(
            "Overall recommended P90 (${overallSingleBrandRec.p90Presses}) must be strictly below sequential P90 (${overallSingleBrandSeq.p90Presses})",
            overallSingleBrandRec.p90Presses < overallSingleBrandSeq.p90Presses
        )
        assertTrue(
            "High-candidate duplicate presses must drop by >= 95% (seq=${highSeq.totalDuplicatePresses}, rec=${highRec.totalDuplicatePresses})",
            highRec.totalDuplicatePresses * 20 <= highSeq.totalDuplicatePresses
        )
        assertTrue(
            "Overall recommended common-key real-signal agreement must be >= 99% (actual=${overallSingleBrandRec.commonKeyAgreementRatio})",
            overallSingleBrandRec.commonKeyAgreementRatio >= 0.99
        )
        assertTrue(
            "Overall recommended multi-solution ratio must not exceed sequential",
            overallSingleBrandRec.multiSolutionRatio <= overallSingleBrandSeq.multiSolutionRatio
        )
        assertTrue(
            "Cross-brand pooled cohort must classify shared sibling schemes as completely equivalent",
            crossPooledRec.completelyEquivalentCount > 0
        )
        assertTrue(
            "Cross-brand pooled common-key agreement must be >= 99%",
            crossPooledRec.commonKeyAgreementRatio >= 0.99
        )

        val assetAfter = hashBundledAsset(CATALOG_ASSET_NAME)
        assertEquals("catalog_v1.db asset must remain byte-for-byte unchanged", assetBefore, assetAfter)

        println("=== OFFLINE MATCH QUALITY EVALUATION: COHORT COMPARISON ===")
        println("CATALOG_SHA256=$assetAfter")
        println("HIGH_COHORT_BRANDS=${highBrands.joinToString("; ") { "${it.category.code}:${it.brand.brandIdx}:${it.brand.nameCn}/${it.brand.nameEn}(N=${it.remotes.size})" }}")
        println("LOW_COHORT_BRANDS=${lowBrands.joinToString("; ") { "${it.category.code}:${it.brand.brandIdx}:${it.brand.nameCn}/${it.brand.nameEn}(N=${it.remotes.size})" }}")
        println("CROSS_BRAND_CLUSTERS=${crossClusters.joinToString(" | ") { c -> "${c.label}[sharedKeys=${c.sharedKeyCount}]: " + c.brands.joinToString(",") { "${it.brand.brandIdx}:${it.brand.nameCn}(N=${it.remotes.size})" } }}")
        for ((seq, rec) in listOf(
            highSeq to highRec,
            lowSeq to lowRec,
            crossBrandSeq to crossBrandRec,
            crossPooledSeq to crossPooledRec,
            overallSingleBrandSeq to overallSingleBrandRec
        )) {
            printComparisonLine("COHORT", seq, rec)
        }
        println("--- PER-BRAND HIGH CANDIDATE ---")
        highBrandReports.forEach { (seq, rec) -> printComparisonLine("BRAND_HIGH", seq, rec) }
        println("--- PER-BRAND LOW CANDIDATE ---")
        lowBrandReports.forEach { (seq, rec) -> printComparisonLine("BRAND_LOW", seq, rec) }
        println("--- CROSS-BRAND POOLED ---")
        crossPoolReports.forEach { (seq, rec) -> printComparisonLine("POOL_CROSS", seq, rec) }
    }

    @Test
    fun evaluatePerturbationsSingleNoResponseUndoMissingKeysAndAlternateSignals() = runBlocking {
        val assetBefore = hashBundledAsset(CATALOG_ASSET_NAME)
        val catalog = ReadOnlyCachingCatalog(IrDatabaseRepository(appContext))
        val highBrands = selectHighCandidateCohort(catalog)
        val lowBrands = selectLowCandidateCohort(catalog)
        val evalBrands = highBrands + lowBrands

        val pools = evalBrands.map { item ->
            preparePool(
                label = "${item.category.code}/${item.brand.nameEn.ifBlank { item.brand.nameCn }}#${item.brand.brandIdx}",
                category = item.category,
                brand = item.brand,
                remotes = item.remotes,
                catalog = catalog
            )
        }

        // 1. Single No-Response: compare Retry recovery vs Skip-without-retry + Restore recovery.
        var noRespEvaluated = 0
        var noRespRetryFalseExclusions = 0
        var noRespRetryExtraPressesTotal = 0
        val noRespRetryPresses = mutableListOf<Int>()
        var noRespSkipExcludedCount = 0
        var noRespSkipEnteredGuardCount = 0
        var noRespSkipRestoredCount = 0

        // 2. Undo Misjudgment: mistaken negative rejection AND mistaken positive confirmation.
        var undoNegTested = 0
        var undoNegExcludedBeforeUndo = 0
        var undoNegRestoredImmediate = 0
        var undoNegFinalFalseExclusions = 0

        var undoPosTested = 0
        var undoPosExcludedBeforeUndo = 0
        var undoPosRestoredImmediate = 0
        var undoPosFinalFalseExclusions = 0

        // 3. Missing Keys: real targets missing >= 1 static function present on peers.
        var missingKeyTargets = 0
        var missingKeyFalseExclusions = 0
        var missingKeyInvalidTriggers = 0
        var missingKeyPeerPreservedEvents = 0
        val missingKeyPresses = mutableListOf<Int>()
        var missingKeySubsetMultiCount = 0

        // 4. Alternate / Toggle Signals: real targets with alternateRawPattern.
        var alternateTargets = 0
        var alternateDistinctFramesCount = 0
        var alternateToggleTriggeredCount = 0
        var alternateToggleRetryFalseExclusions = 0
        val alternateToggleRetryPresses = mutableListOf<Int>()
        var singleFrameTotalTargets = 0
        var singleFrameFalseExclusions = 0
        var singleFrameAlternateOverlapExclusions = 0
        var singleFrameRecoverableExclusions = 0
        val singleFrameExclusionExamples = mutableListOf<String>()

        for (pool in pools) {
            val functionsInPool = pool.signalGroups.values
                .flatMap { it.values }
                .distinctBy { it.knownMembers.keys to it.same }

            for (model in pool.remotes) {
                val targetId = model.remoteId
                val baseline = runRecommendedForTarget(pool, targetId, SignalOracleMode.PRESS_CYCLE_EXACT)

                // --- Scenario 1: Single No-Response ---
                val retryRes = runSingleNoResponseRetry(pool, targetId)
                if (retryRes.triggered) {
                    noRespEvaluated++
                    if (retryRes.falseExcluded) noRespRetryFalseExclusions++
                    noRespRetryExtraPressesTotal += (retryRes.presses - baseline.presses)
                    noRespRetryPresses += retryRes.presses
                }
                val skipRes = runSingleNoResponseSkipAndRestore(pool, targetId)
                if (skipRes.triggered) {
                    if (skipRes.excludedBeforeRestore) noRespSkipExcludedCount++
                    if (skipRes.enteredFallbackGuard) noRespSkipEnteredGuardCount++
                    if (skipRes.restoredByRestoreAll) noRespSkipRestoredCount++
                }

                // --- Scenario 2: Undo Misjudgment ---
                val undoNeg = runUndoMisjudgment(pool, targetId, mistakenPositive = false)
                if (undoNeg.triggered) {
                    undoNegTested++
                    if (undoNeg.excludedBeforeUndo) undoNegExcludedBeforeUndo++
                    if (undoNeg.restoredImmediately) undoNegRestoredImmediate++
                    if (undoNeg.finalFalseExcluded) undoNegFinalFalseExclusions++
                }
                val undoPos = runUndoMisjudgment(pool, targetId, mistakenPositive = true)
                if (undoPos.triggered) {
                    undoPosTested++
                    if (undoPos.excludedBeforeUndo) undoPosExcludedBeforeUndo++
                    if (undoPos.restoredImmediately) undoPosRestoredImmediate++
                    if (undoPos.finalFalseExcluded) undoPosFinalFalseExclusions++
                }

                // --- Scenario 3: Missing Keys ---
                val targetMissingAny = functionsInPool.any { targetId in it.unknown }
                if (targetMissingAny) {
                    missingKeyTargets++
                    if (baseline.falseExcluded) missingKeyFalseExclusions++
                    missingKeyPresses += baseline.presses
                    if (baseline.activeCandidateCount > 1 && !baseline.hasSharedSignalConflict &&
                        baseline.multiSolutionClass != MultiSolutionClass.COMPLETELY_EQUIVALENT
                    ) {
                        missingKeySubsetMultiCount++
                    }
                    val missingStats = traceMissingKeyEvents(pool, targetId)
                    missingKeyInvalidTriggers += missingStats.first
                    missingKeyPeerPreservedEvents += missingStats.second
                }

                // --- Scenario 4: Alternate / Toggle Signals ---
                val targetButtons = pool.mergedButtonsByRemote.getValue(targetId)
                val altButtons = targetButtons.filter { it.isStaticPairingKey() && it.alternateRawPattern.isNotEmpty() }
                if (altButtons.isNotEmpty()) {
                    alternateTargets++
                    val allDistinct = altButtons.all { it.toIrSignal(0) != it.toIrSignal(1) }
                    if (allDistinct) alternateDistinctFramesCount++
                    val toggleRun = runToggleFirstPressMissRetry(pool, targetId)
                    if (toggleRun.triggered) alternateToggleTriggeredCount++
                    if (toggleRun.falseExcluded) alternateToggleRetryFalseExclusions++
                    alternateToggleRetryPresses += toggleRun.presses
                }

                // Single-press physical frame audit across all targets in evalBrands.
                singleFrameTotalTargets++
                val singleFrameRun = runRecommendedForTarget(pool, targetId, SignalOracleMode.PHYSICAL_SINGLE_FRAME)
                if (singleFrameRun.falseExcluded) {
                    singleFrameFalseExclusions++
                    if (singleFrameRun.falseExclusionCausedByAlternateOverlap) {
                        singleFrameAlternateOverlapExclusions++
                    }
                    val recovered = verifySingleFrameExclusionRecoverable(pool, targetId)
                    if (recovered) singleFrameRecoverableExclusions++
                    if (singleFrameExclusionExamples.size < 12) {
                        singleFrameExclusionExamples += "${pool.label}:$targetId(${singleFrameRun.falseExclusionTriggerKey})"
                    }
                }
            }
        }

        // Assertions for all 4 scenarios.
        assertTrue("Single no-response scenario must cover >= 100 targets", noRespEvaluated >= 100)
        assertEquals("Retrying after one transient no-response must cause 0 false exclusions", 0, noRespRetryFalseExclusions)
        assertEquals(
            "Retrying once should add exactly 1 press per affected target",
            noRespEvaluated,
            noRespRetryExtraPressesTotal
        )
        assertTrue("Unretried single no-response should demonstrate exclusion risk", noRespSkipExcludedCount > 0)
        assertEquals(
            "restoreAllCandidates() must recover 100% of targets excluded by an unretried no-response",
            noRespSkipExcludedCount,
            noRespSkipRestoredCount
        )

        assertTrue("Mistaken negative undo scenario must cover >= 100 targets", undoNegTested >= 100)
        assertEquals("Undo must immediately restore 100% of mistakenly rejected targets", undoNegTested, undoNegRestoredImmediate)
        assertEquals("Zero final false exclusions after undoing mistaken rejection", 0, undoNegFinalFalseExclusions)

        assertTrue("Mistaken positive undo scenario must cover >= 100 targets", undoPosTested >= 100)
        assertEquals("Undo must immediately restore 100% of targets after mistaken positive", undoPosTested, undoPosRestoredImmediate)
        assertEquals("Zero final false exclusions after undoing mistaken positive", 0, undoPosFinalFalseExclusions)

        assertTrue("Catalog cohorts must contain >= 100 targets with missing keys", missingKeyTargets >= 100)
        assertEquals("Missing keys must never cause false target exclusions", 0, missingKeyFalseExclusions)
        assertTrue("Missing-key targets must exercise group.unknown preservation", missingKeyPeerPreservedEvents > 0)

        assertTrue("Catalog cohorts must contain >= 20 real alternate-signal targets", alternateTargets >= 20)
        assertEquals(
            "Every real alternate-signal button must emit distinct frames on press 0 vs press 1",
            alternateTargets,
            alternateDistinctFramesCount
        )
        assertEquals(
            "Toggle-bit first-press miss followed by retry (pressIndex=1) must cause 0 false exclusions",
            0,
            alternateToggleRetryFalseExclusions
        )
        assertEquals(
            "100% of single-press frame false exclusions must come exclusively from partial alternate-signal overlap",
            singleFrameFalseExclusions,
            singleFrameAlternateOverlapExclusions
        )
        assertEquals(
            "100% of single-press alternate-overlap exclusions must be recoverable via undo/restore",
            singleFrameFalseExclusions,
            singleFrameRecoverableExclusions
        )

        val assetAfter = hashBundledAsset(CATALOG_ASSET_NAME)
        assertEquals("catalog_v1.db asset must remain untouched after perturbation tests", assetBefore, assetAfter)

        println("=== OFFLINE MATCH QUALITY EVALUATION: PERTURBATIONS & EDGE SCENARIOS ===")
        println(
            "SCENARIO_SINGLE_NO_RESPONSE_RETRY " +
                "N=$noRespEvaluated med=${format1(median(noRespRetryPresses))} p90=${percentile90(noRespRetryPresses)} " +
                "extraPresses=$noRespRetryExtraPressesTotal falseExcl=$noRespRetryFalseExclusions"
        )
        println(
            "SCENARIO_SINGLE_NO_RESPONSE_SKIP " +
                "excluded=$noRespSkipExcludedCount guardTriggered=$noRespSkipEnteredGuardCount " +
                "restoredByRestoreAll=$noRespSkipRestoredCount/$noRespSkipExcludedCount"
        )
        println(
            "SCENARIO_UNDO_MISTAKEN_REJECT " +
                "N=$undoNegTested excludedBeforeUndo=$undoNegExcludedBeforeUndo " +
                "restoredImmediate=$undoNegRestoredImmediate/$undoNegTested finalFalseExcl=$undoNegFinalFalseExclusions"
        )
        println(
            "SCENARIO_UNDO_MISTAKEN_POSITIVE " +
                "N=$undoPosTested excludedBeforeUndo=$undoPosExcludedBeforeUndo " +
                "restoredImmediate=$undoPosRestoredImmediate/$undoPosTested finalFalseExcl=$undoPosFinalFalseExclusions"
        )
        println(
            "SCENARIO_MISSING_KEYS " +
                "N=$missingKeyTargets med=${format1(median(missingKeyPresses))} p90=${percentile90(missingKeyPresses)} " +
                "falseExcl=$missingKeyFalseExclusions missingInvalidEvents=$missingKeyInvalidTriggers " +
                "peerUnknownPreservedEvents=$missingKeyPeerPreservedEvents subsetMultiCount=$missingKeySubsetMultiCount"
        )
        println(
            "SCENARIO_ALTERNATE_TOGGLE_RETRY " +
                "N=$alternateTargets triggeredOnDistinguishingKey=$alternateToggleTriggeredCount " +
                "distinctDualFrameTargets=$alternateDistinctFramesCount/$alternateTargets " +
                "med=${format1(median(alternateToggleRetryPresses))} p90=${percentile90(alternateToggleRetryPresses)} " +
                "falseExcl=$alternateToggleRetryFalseExclusions"
        )
        println(
            "SCENARIO_ALTERNATE_SINGLE_FRAME_OVERLAP_AUDIT " +
                "N=$singleFrameTotalTargets singleFrameFalseExcl=$singleFrameFalseExclusions " +
                "causedByAlternateOverlap=$singleFrameAlternateOverlapExclusions " +
                "recoverableViaUndoOrRestore=$singleFrameRecoverableExclusions " +
                "examples=${singleFrameExclusionExamples.joinToString(",")}"
        )
    }

    @Test
    fun auditStatefulAcProtocolsSeparatelyFromStaticMatching() = runBlocking {
        val assetBefore = hashBundledAsset(CATALOG_ASSET_NAME)
        val acStore = AcSignalStore(appContext)
        try {
            val catalog = IrDatabaseRepository(appContext, acSignals = acStore)
            val categories = catalog.getCategories()
            val acCategory = categories.firstOrNull { it.id == AC_CATEGORY_ID || it.code == "air" }
            assertNotNull("Bundled catalog must contain AC category", acCategory)
            val acBrands = catalog.getBrandsForCategory(acCategory!!.id)
            assertTrue("AC category should contain brands", acBrands.isNotEmpty())

            val acIndexRoot = appContext.assets.open("ac_index.json").bufferedReader().use {
                Json.parseToJsonElement(it.readText()).jsonObject
            }
            val acIndexRemotes = acIndexRoot.getValue("remotes").jsonObject
            val acIndexModes = acIndexRoot.getValue("modes").jsonObject

            var totalAcRemotes = 0
            var statefulAcRemotes = 0
            var openSourceStaticAcRemotes = 0
            var mappedAcRemotes = 0
            val observedProtocols = LinkedHashSet<Int>()
            for (brand in acBrands) {
                val remotes = catalog.getRemotesForBrand(acCategory.id, brand.brandIdx)
                totalAcRemotes += remotes.size
                for (remote in remotes) {
                    val isOpenSourceStaticAc = remote.remoteId.contains("_open_")
                    val protocol = acStore.protocolFor(remote.remoteId)
                    if (isOpenSourceStaticAc) {
                        openSourceStaticAcRemotes++
                        assertNull(
                            "Open-source static AC remote ${remote.remoteId} should not map to ac_index.json",
                            protocol
                        )
                        val staticProfile = catalog.buildRemoteProfile(remote)
                        assertNull(
                            "Open-source static AC profile ${remote.remoteId} should have null acProtocolId",
                            staticProfile.acProtocolId
                        )
                        assertTrue(
                            "Open-source static AC profile ${remote.remoteId} must build non-empty static buttons",
                            staticProfile.buttons.isNotEmpty() && staticProfile.buttons.all { it.hasSignal }
                        )
                    } else {
                        statefulAcRemotes++
                        if (protocol != null) {
                            mappedAcRemotes++
                            observedProtocols += protocol
                        }
                    }
                }
            }

            assertTrue("Catalog must contain AC remotes", totalAcRemotes > 0)
            assertEquals(
                "Baseline stateful AC and open-source static AC must partition total AC remotes",
                totalAcRemotes,
                statefulAcRemotes + openSourceStaticAcRemotes
            )
            assertEquals(
                "Every baseline stateful AC remote in catalog_v1.db must map to a stateful protocol",
                statefulAcRemotes,
                mappedAcRemotes
            )
            assertEquals("ac_index.json remote count matches baseline stateful AC remotes", acIndexRemotes.size, mappedAcRemotes)
            assertEquals("ac_index.json distinct protocol count", acIndexModes.size, observedProtocols.size)

            // Inspect top 3 non-generic AC brands through real PairingModelCache and prepareAcTrialStep.
            val sampleAcBrands = acBrands
                .filter { !it.isOther && it.nameCn != "其它" }
                .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
                .take(3)
            assertEquals(3, sampleAcBrands.size)

            var totalSampleAcModels = 0
            var totalSampleAcButtons = 0
            var staticPairingKeysInAc = 0
            var statefulDistinctTempFramesVerified = 0

            for (brand in sampleAcBrands) {
                val remotes = catalog.getRemotesForBrand(acCategory.id, brand.brandIdx)
                val statefulRemotes = remotes.filterNot { it.remoteId.contains("_open_") }
                assertTrue(
                    "Sample AC brand ${brand.nameEn} should contain baseline stateful AC remotes",
                    statefulRemotes.isNotEmpty()
                )
                val cache = PairingModelCache(catalog)
                val prepared = cache.prepare(statefulRemotes.first(), statefulRemotes)
                assertTrue(
                    "Stateful AC brand ${brand.nameEn} should index initial-trial AC signal groups",
                    cache.allSignalGroups.isNotEmpty()
                )
                assertTrue(
                    "Stateful AC brand ${brand.nameEn} should rank distinguishing AC trial keys when protocols differ",
                    statefulRemotes.size <= 1 || prepared.distinguishingKeys.isNotEmpty()
                )

                for (remote in statefulRemotes) {
                    totalSampleAcModels++
                    val profile = catalog.buildRemoteProfile(remote)
                    assertNotNull("AC profile ${remote.remoteId} must carry acProtocolId", profile.acProtocolId)
                    totalSampleAcButtons += profile.buttons.size
                    staticPairingKeysInAc += profile.buttons.count { it.isStaticPairingKey() }
                    assertTrue(
                        "All AC buttons for ${remote.remoteId} must carry acAction",
                        profile.buttons.all { it.acAction != null }
                    )

                    val initial = catalog.initialAcTrialSettings(remote)
                    assertNotNull("AC remote ${remote.remoteId} should provide initialAcTrialSettings", initial)
                    val tempUpButton = profile.buttons.firstOrNull { it.acAction == AcAction.TEMP_UP }
                    if (tempUpButton != null && initial != null) {
                        val step1 = catalog.prepareAcTrialStep(remote, tempUpButton, initial)
                        if (step1 is AcTrialStepResult.Ready) {
                            val step2 = catalog.prepareAcTrialStep(remote, tempUpButton, step1.committedSettings)
                            if (step2 is AcTrialStepResult.Ready && step1.signals != step2.signals) {
                                statefulDistinctTempFramesVerified++
                            }
                        }
                    }
                }
            }

            assertEquals("Zero stateful AC buttons may be treated as static pairing keys", 0, staticPairingKeysInAc)
            assertTrue(
                "Stateful AC trial steps must emit state-dependent frames across consecutive TEMP_UP steps",
                statefulDistinctTempFramesVerified > 0
            )

            val assetAfter = hashBundledAsset(CATALOG_ASSET_NAME)
            assertEquals("catalog_v1.db asset must remain unchanged after AC audit", assetBefore, assetAfter)

            println("=== STATEFUL AC PROTOCOL SEPARATE AUDIT ===")
            println(
                "AC_CATALOG_SUMMARY brands=${acBrands.size} remotes=$totalAcRemotes " +
                    "mappedStateful=$mappedAcRemotes openStatic=$openSourceStaticAcRemotes " +
                    "distinctProtocols=${observedProtocols.size} " +
                    "sampleBrands=${sampleAcBrands.joinToString(",") { "${it.brandIdx}:${it.nameCn}/${it.nameEn}(N=${it.remoteCount})" }} " +
                    "sampleModels=$totalSampleAcModels sampleButtons=$totalSampleAcButtons " +
                    "staticPairingKeys=$staticPairingKeysInAc statefulDistinctTempSteps=$statefulDistinctTempFramesVerified"
            )
        } finally {
            acStore.closeDatabaseForTest()
            appContext.deleteDatabase(AcSignalStore.DB_FILE_NAME)
        }
    }

    @Test
    fun verifyCatalogReadOnlyIntegrityAndOfflineIsolation() = runBlocking {
        val beforeHash = hashBundledAsset(CATALOG_ASSET_NAME)
        val beforeBytes = appContext.assets.open(CATALOG_ASSET_NAME).use { it.readBytes().size.toLong() }
        assertTrue("Bundled catalog_v1.db should be populated (Git LFS asset)", beforeBytes > 1_000_000L)

        val catalog = IrDatabaseRepository(appContext)
        val categories = catalog.getCategories()
        assertTrue("Catalog should expose multiple categories", categories.size >= 10)
        val tvBrands = catalog.getBrandsForCategory(TV_CATEGORY_ID)
        val firstTvBrand = tvBrands.first { !it.isOther && it.nameCn != "其它" }
        val firstRemotes = catalog.getRemotesForBrand(TV_CATEGORY_ID, firstTvBrand.brandIdx)
        val firstProfile = catalog.buildRemoteProfile(firstRemotes.first())
        assertTrue("First TV profile must contain static pairing keys", firstProfile.buttons.any { it.isStaticPairingKey() })

        val afterHash = hashBundledAsset(CATALOG_ASSET_NAME)
        assertEquals("Read-only evaluation must never mutate catalog_v1.db", beforeHash, afterHash)
        println("READ_ONLY_INTEGRITY bytes=$beforeBytes sha256=$afterHash categories=${categories.size}")
    }

    // -------------------------------------------------------------------------
    // Deterministic cohort selection (read-only via IrDatabaseRepository)
    // -------------------------------------------------------------------------

    private suspend fun selectHighCandidateCohort(catalog: IrCatalog): List<CohortBrand> {
        val categoriesById = catalog.getCategories().associateBy { it.id }
        val tvCat = categoriesById.getValue(TV_CATEGORY_ID)
        val stbCat = categoriesById.getValue(STB_CATEGORY_ID)

        val topTv = catalog.getBrandsForCategory(tvCat.id)
            .filter { !it.isOther && it.nameCn != "其它" }
            .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
            .take(3)
            .map { CohortBrand(tvCat, it, catalog.getRemotesForBrand(tvCat.id, it.brandIdx)) }

        val topStb = catalog.getBrandsForCategory(stbCat.id)
            .filter { !it.isOther && it.nameCn != "其它" }
            .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
            .take(1)
            .map { CohortBrand(stbCat, it, catalog.getRemotesForBrand(stbCat.id, it.brandIdx)) }

        return topTv + topStb
    }

    private suspend fun selectLowCandidateCohort(catalog: IrCatalog): List<CohortBrand> {
        val categoriesById = catalog.getCategories().associateBy { it.id }
        return LOW_COHORT_CATEGORY_IDS.mapNotNull { catId ->
            val category = categoriesById[catId] ?: return@mapNotNull null
            val chosen = catalog.getBrandsForCategory(catId)
                .filter { !it.isOther && it.nameCn != "其它" && it.remoteCount in 2..5 }
                .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
                .firstOrNull() ?: return@mapNotNull null
            CohortBrand(category, chosen, catalog.getRemotesForBrand(catId, chosen.brandIdx))
        }
    }

    private suspend fun discoverCrossBrandCohorts(catalog: IrCatalog): List<CrossBrandCluster> {
        val categoriesById = catalog.getCategories().associateBy { it.id }
        val clusters = mutableListOf<CrossBrandCluster>()

        // 1. Native STB cross-brand shared-scheme cluster (brands with 10..20 candidates).
        val stbCat = categoriesById.getValue(STB_CATEGORY_ID)
        val stbCandidates = catalog.getBrandsForCategory(stbCat.id)
            .filter { !it.isOther && it.nameCn != "其它" && it.remoteCount in 10..20 }
            .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
        clusters += findLargestSharedCluster(
            label = "CROSS_STB_NATIVE",
            category = stbCat,
            brands = stbCandidates,
            catalog = catalog,
            excludeCompatRemotes = true,
            maxBrandsInCluster = 4
        )

        // 2. Native FAN cross-brand shared-scheme cluster (brands with 4..10 candidates).
        val fanCat = categoriesById.getValue(FAN_CATEGORY_ID)
        val fanCandidates = catalog.getBrandsForCategory(fanCat.id)
            .filter { !it.isOther && it.nameCn != "其它" && it.remoteCount in 4..10 }
            .sortedWith(compareByDescending<IrBrand> { it.remoteCount }.thenBy { it.brandIdx })
        clusters += findLargestSharedCluster(
            label = "CROSS_FAN_NATIVE",
            category = fanCat,
            brands = fanCandidates,
            catalog = catalog,
            excludeCompatRemotes = true,
            maxBrandsInCluster = 3
        )

        // 3. TV cross-brand shared-scheme cluster among the first 6 non-generic 3-model brands.
        val tvCat = categoriesById.getValue(TV_CATEGORY_ID)
        val tvCandidates = catalog.getBrandsForCategory(tvCat.id)
            .filter { !it.isOther && it.nameCn != "其它" && it.remoteCount == 3 }
            .sortedBy { it.brandIdx }
            .take(6)
        clusters += findLargestSharedCluster(
            label = "CROSS_TV_SHARED",
            category = tvCat,
            brands = tvCandidates,
            catalog = catalog,
            excludeCompatRemotes = false,
            maxBrandsInCluster = 3
        )

        return clusters
    }

    private suspend fun findLargestSharedCluster(
        label: String,
        category: IrCategory,
        brands: List<IrBrand>,
        catalog: IrCatalog,
        excludeCompatRemotes: Boolean,
        maxBrandsInCluster: Int
    ): CrossBrandCluster {
        val signatureToBrands = LinkedHashMap<Map<StaticFunctionKey, PressCycleKey>, MutableList<CohortBrand>>()
        for (brand in brands) {
            val remotes = catalog.getRemotesForBrand(category.id, brand.brandIdx)
            val cohortBrand = CohortBrand(category, brand, remotes)
            val seenInBrand = HashSet<Map<StaticFunctionKey, PressCycleKey>>()
            for (remote in remotes) {
                if (excludeCompatRemotes && remote.remoteId.startsWith("R_compat_")) continue
                val profile = catalog.buildRemoteProfile(remote)
                val sig = canonicalStaticSignature(profile.buttons)
                if (sig.isNotEmpty() && seenInBrand.add(sig)) {
                    signatureToBrands.getOrPut(sig) { mutableListOf() }.add(cohortBrand)
                }
            }
        }
        val bestEntry = signatureToBrands.entries
            .filter { it.value.size >= 2 }
            .sortedWith(
                compareByDescending<Map.Entry<Map<StaticFunctionKey, PressCycleKey>, MutableList<CohortBrand>>> { it.value.size }
                    .thenByDescending { entry -> entry.value.sumOf { it.remotes.size } }
                    .thenBy { entry -> entry.value.first().brand.brandIdx }
            )
            .first()
        return CrossBrandCluster(
            label = label,
            category = category,
            sharedKeyCount = bestEntry.key.size,
            brands = bestEntry.value.take(maxBrandsInCluster)
        )
    }

    private fun canonicalStaticSignature(buttons: List<RemoteButton>): Map<StaticFunctionKey, PressCycleKey> {
        val labels = buttons.groupingBy { it.label.trim() }.eachCount()
        val ids = buttons.groupingBy { it.id }.eachCount()
        val result = LinkedHashMap<StaticFunctionKey, PressCycleKey>()
        for ((function, matches) in buttons.groupBy { staticFunctionKey(it) }) {
            if (function == null) continue
            val button = matches.singleOrNull() ?: continue
            if (button.label.isBlank() || labels[button.label.trim()] != 1 || ids[button.id] != 1) continue
            val cycle = pressCycleKey(button) ?: continue
            result[function] = cycle
        }
        return result
    }

    private suspend fun preparePool(
        label: String,
        category: IrCategory,
        brand: IrBrand,
        remotes: List<IrRemoteModel>,
        catalog: IrCatalog
    ): PreparedCohortPool {
        val cache = PairingModelCache(catalog)
        val merged = LinkedHashMap<String, List<RemoteButton>>(remotes.size)
        val byId = LinkedHashMap<String, Map<String, RemoteButton>>(remotes.size)
        for (remote in remotes) {
            val prepared = cache.prepare(remote, remotes)
            val buttons = mergeModelPairingButtons(
                prepared.primaryTestKey,
                prepared.secondaryTestKey,
                prepared.allPreviewButtons
            )
            merged[remote.remoteId] = buttons
            byId[remote.remoteId] = buttons.associateBy { it.id }
        }
        val commonGroups = LinkedHashMap<String, List<PairingSignalGroup>>(remotes.size)
        for (remote in remotes) {
            val idMap = byId.getValue(remote.remoteId)
            val groups = cache.allSignalGroups[remote.remoteId].orEmpty()
            commonGroups[remote.remoteId] = groups.entries
                .filter { (buttonId, _) -> idMap[buttonId]?.key in EVAL_COMMON_KEYS }
                .map { it.value }
        }
        return PreparedCohortPool(
            label = label,
            category = category,
            brand = brand,
            remotes = remotes,
            cache = cache,
            mergedButtonsByRemote = merged,
            buttonsByIdByRemote = byId,
            commonGroupsByRemote = commonGroups
        )
    }

    // -------------------------------------------------------------------------
    // Sequential Baseline vs Recommended Simulation (real PairingProgressStore)
    // -------------------------------------------------------------------------

    private fun runSequentialForTarget(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        oracleMode: SignalOracleMode
    ): TargetRunMetrics {
        val store = PairingProgressStore(SavedStateHandle())
        val sentSignals = HashSet<TransmittedSignalKey>()
        var presses = 0
        var duplicatePresses = 0
        var chosenRemoteId = pool.remotes.last().remoteId

        for (index in pool.remotes.indices) {
            val candidate = pool.remotes[index]
            val buttons = pool.mergedButtonsByRemote.getValue(candidate.remoteId)
            val available = buttons.filter { it.isAvailableForPairing() }
            val commonCount = available.count { it.key in EVAL_COMMON_KEYS }
            val confirmBudget = if (commonCount > 0) {
                minOf(SEQUENTIAL_CONFIRM_KEYS, commonCount)
            } else {
                minOf(SEQUENTIAL_CONFIRM_KEYS, available.size)
            }
            if (confirmBudget == 0) continue

            val localObs = LinkedHashMap<String, PairingObservation>()
            var allValid = true
            for (k in 0 until confirmBudget) {
                val nextId = selectRecommendedNextKey(
                    buttons = buttons,
                    distinguishingKeys = emptyList(),
                    observations = localObs,
                    groups = emptyMap()
                ) ?: break
                val button = pool.buttonsByIdByRemote.getValue(candidate.remoteId).getValue(nextId)
                val uiState = buildWizardState(pool, index)

                presses++
                val txKey = transmittedSignalKey(button, pressIndex = 0)
                if (!sentSignals.add(txKey)) duplicatePresses++

                store.recordTransmission(uiState, button, simulated = false)
                val responded = oracleResponds(pool, targetRemoteId, candidate.remoteId, button, 0, oracleMode)
                val result = if (responded) PairingResult.VALID else PairingResult.INVALID
                store.recordConfirmedFeedback(uiState, button, result)
                localObs[button.id] = PairingObservation(
                    fingerprint = pairingFingerprint(button),
                    result = result,
                    sent = true,
                    signalVersion = button.signalVersion()
                )

                if (!responded) {
                    allValid = false
                    break
                }
            }
            if (allValid) {
                chosenRemoteId = candidate.remoteId
                break
            }
        }

        val chosenIndex = pool.remotes.indexOfFirst { it.remoteId == chosenRemoteId }.coerceAtLeast(0)
        val finalEval = evaluateAt(store, pool, chosenIndex)
        val activeIds = finalEval.activeCandidateIds
        val falseExcluded = targetRemoteId !in activeIds
        val (multiClass, hasConflict) = classifyMultiSolution(pool, targetRemoteId, activeIds)
        val (matchedCommon, totalCommon) = measureCommonKeyAgreement(pool, targetRemoteId, chosenRemoteId)

        return TargetRunMetrics(
            targetRemoteId = targetRemoteId,
            chosenRemoteId = chosenRemoteId,
            presses = presses,
            duplicateSignalPresses = duplicatePresses,
            falseExcluded = falseExcluded,
            activeCandidateCount = activeIds.size,
            multiSolutionClass = multiClass,
            hasSharedSignalConflict = hasConflict,
            matchedCommonKeys = matchedCommon,
            totalCommonKeys = totalCommon
        )
    }

    private fun runRecommendedForTarget(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        oracleMode: SignalOracleMode
    ): TargetRunMetrics {
        val store = PairingProgressStore(SavedStateHandle())
        val sentSignals = HashSet<TransmittedSignalKey>()
        val pressCounts = HashMap<String, Int>()
        var currentIndex = 0
        var presses = 0
        var duplicatePresses = 0

        var commonStageCaptured = false
        var commonStagePresses = 0
        var commonStageDups = 0
        var commonStageMultiClass = MultiSolutionClass.UNIQUE
        var commonStageMatchedCommon = 0

        var falseExclusionKey: String? = null
        var falseExclusionAltOverlap = false

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break

            val currentRemote = pool.remotes[currentIndex]
            if (currentRemote.remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }

            val nextButtonId = if (eval.distinguishingKeys.isNotEmpty()) {
                assertEquals(
                    "recommendedKeyId must follow top distinguishing key",
                    eval.distinguishingKeys.first(),
                    eval.recommendedKeyId
                )
                eval.distinguishingKeys.first()
            } else {
                val alternateChoice = findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)
                    ?: break
                currentIndex = alternateChoice.first
                alternateChoice.second
            }

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)

            if (!commonStageCaptured && button.key !in EVAL_COMMON_KEYS) {
                commonStageCaptured = true
                commonStagePresses = presses
                commonStageDups = duplicatePresses
                val stageEval = evaluateAt(store, pool, currentIndex)
                commonStageMultiClass = classifyMultiSolution(pool, targetRemoteId, stageEval.activeCandidateIds).first
                val stageChosen = pickBestActiveCandidate(pool, currentIndex, stageEval)
                commonStageMatchedCommon = measureCommonKeyAgreement(pool, targetRemoteId, stageChosen).first
            }

            val pressIdx = pressCounts[button.id] ?: 0
            pressCounts[button.id] = (pressIdx + 1) and 1
            presses++
            val txKey = transmittedSignalKey(button, pressIdx)
            if (!sentSignals.add(txKey)) duplicatePresses++

            val uiState = buildWizardState(pool, currentIndex)
            store.recordTransmission(uiState, button, simulated = false)
            val responded = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, pressIdx, oracleMode)
            val result = if (responded) PairingResult.VALID else PairingResult.INVALID
            store.recordConfirmedFeedback(uiState, button, result)

            if (falseExclusionKey == null) {
                val afterEval = evaluateAt(store, pool, currentIndex)
                if (targetRemoteId !in afterEval.activeCandidateIds) {
                    falseExclusionKey = "${button.key?.name ?: button.label}@${activeRemote.remoteId}"
                    falseExclusionAltOverlap = isPartialAlternateOverlap(pool, targetRemoteId, activeRemote.remoteId, button)
                }
            }
        }

        val finalEval = evaluateAt(store, pool, currentIndex)
        val activeIds = finalEval.activeCandidateIds
        val chosenRemoteId = pickBestActiveCandidate(pool, currentIndex, finalEval)
        val falseExcluded = targetRemoteId !in activeIds
        val (multiClass, hasConflict) = classifyMultiSolution(pool, targetRemoteId, activeIds)
        val (matchedCommon, totalCommon) = measureCommonKeyAgreement(pool, targetRemoteId, chosenRemoteId)

        if (!commonStageCaptured) {
            commonStagePresses = presses
            commonStageDups = duplicatePresses
            commonStageMultiClass = multiClass
            commonStageMatchedCommon = matchedCommon
        }

        return TargetRunMetrics(
            targetRemoteId = targetRemoteId,
            chosenRemoteId = chosenRemoteId,
            presses = presses,
            duplicateSignalPresses = duplicatePresses,
            falseExcluded = falseExcluded,
            activeCandidateCount = activeIds.size,
            multiSolutionClass = multiClass,
            hasSharedSignalConflict = hasConflict,
            matchedCommonKeys = matchedCommon,
            totalCommonKeys = totalCommon,
            commonStagePresses = commonStagePresses,
            commonStageDuplicatePresses = commonStageDups,
            commonStageMultiClass = commonStageMultiClass,
            commonStageMatchedCommonKeys = commonStageMatchedCommon,
            falseExclusionTriggerKey = falseExclusionKey,
            falseExclusionCausedByAlternateOverlap = falseExclusionAltOverlap
        )
    }

    // -------------------------------------------------------------------------
    // Perturbation Scenarios (Single No-Response, Undo, Missing Keys, Alternate)
    // -------------------------------------------------------------------------

    private data class RetryRunResult(
        val triggered: Boolean,
        val presses: Int,
        val falseExcluded: Boolean
    )

    private fun runSingleNoResponseRetry(pool: PreparedCohortPool, targetRemoteId: String): RetryRunResult {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        var presses = 0
        var injected = false

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val uiState = buildWizardState(pool, currentIndex)
            val truthful = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PRESS_CYCLE_EXACT)

            if (truthful && !injected) {
                injected = true
                // First attempt suffers transient no-response -> recorded as INVALID.
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, PairingResult.INVALID)
                // User taps Retry on the same button -> now device responds VALID.
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, PairingResult.VALID)
            } else {
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, if (truthful) PairingResult.VALID else PairingResult.INVALID)
            }
        }

        val finalEval = evaluateAt(store, pool, currentIndex)
        return RetryRunResult(
            triggered = injected,
            presses = presses,
            falseExcluded = targetRemoteId !in finalEval.activeCandidateIds
        )
    }

    private data class SkipRestoreResult(
        val triggered: Boolean,
        val excludedBeforeRestore: Boolean,
        val enteredFallbackGuard: Boolean,
        val restoredByRestoreAll: Boolean
    )

    private fun runSingleNoResponseSkipAndRestore(pool: PreparedCohortPool, targetRemoteId: String): SkipRestoreResult {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        var injected = false
        var excludedBeforeRestore = false
        var enteredGuard = false

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ||
                eval.candidateStatus == PairingCandidateStatus.CONTRADICTORY
            ) {
                enteredGuard = true
                break
            }
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: (if (injected) eval.recommendedKeyId else null)
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val uiState = buildWizardState(pool, currentIndex)
            val truthful = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PRESS_CYCLE_EXACT)

            if (truthful && !injected) {
                injected = true
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, PairingResult.INVALID)
                val afterSkipEval = evaluateAt(store, pool, currentIndex)
                excludedBeforeRestore = targetRemoteId !in afterSkipEval.activeCandidateIds ||
                    (afterSkipEval.candidateMismatchCounts[targetRemoteId] ?: 0) > 0
                if (afterSkipEval.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ||
                    afterSkipEval.candidateStatus == PairingCandidateStatus.CONTRADICTORY
                ) {
                    enteredGuard = true
                    break
                }
            } else {
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, if (truthful) PairingResult.VALID else PairingResult.INVALID)
            }
        }

        if (!injected) return SkipRestoreResult(false, false, false, false)

        val preRestoreEval = evaluateAt(store, pool, currentIndex)
        if (preRestoreEval.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE ||
            preRestoreEval.candidateStatus == PairingCandidateStatus.CONTRADICTORY
        ) {
            enteredGuard = true
        }
        val restored = if (preRestoreEval.canRestoreCandidates) {
            store.restoreAllCandidates(buildWizardState(pool, currentIndex), pool.loadedButtons)
            val postRestoreEval = evaluateAt(store, pool, currentIndex)
            targetRemoteId in postRestoreEval.activeCandidateIds &&
                (postRestoreEval.candidateMismatchCounts[targetRemoteId] ?: -1) == 0 &&
                postRestoreEval.candidateStatus == PairingCandidateStatus.RESTORED
        } else {
            targetRemoteId in preRestoreEval.activeCandidateIds &&
                (preRestoreEval.candidateMismatchCounts[targetRemoteId] ?: -1) == 0
        }
        return SkipRestoreResult(
            triggered = true,
            excludedBeforeRestore = excludedBeforeRestore,
            enteredFallbackGuard = enteredGuard,
            restoredByRestoreAll = restored
        )
    }

    private data class UndoRunResult(
        val triggered: Boolean,
        val excludedBeforeUndo: Boolean,
        val restoredImmediately: Boolean,
        val finalFalseExcluded: Boolean
    )

    private fun runUndoMisjudgment(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        mistakenPositive: Boolean
    ): UndoRunResult {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        var injected = false
        var excludedBeforeUndo = false
        var restoredImmediately = false

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val uiState = buildWizardState(pool, currentIndex)
            val truthful = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PRESS_CYCLE_EXACT)

            val shouldInject = !injected && ((mistakenPositive && !truthful) || (!mistakenPositive && truthful))
            if (shouldInject) {
                injected = true
                val wrongResult = if (mistakenPositive) PairingResult.VALID else PairingResult.INVALID
                store.recordTransmission(uiState, button, simulated = false)
                val beforeError = evaluateAt(store, pool, currentIndex)
                val brandKey = store.brandKey(pool.category.id, pool.brand.brandIdx)
                val priorFeedback = store.progress.brands[brandKey]?.feedbackHistory.orEmpty()
                store.recordConfirmedFeedback(uiState, button, wrongResult)

                val afterWrong = evaluateAt(store, pool, currentIndex)
                excludedBeforeUndo = targetRemoteId !in afterWrong.activeCandidateIds ||
                    (afterWrong.candidateMismatchCounts[targetRemoteId] ?: 0) > 0

                val undone = store.undoLastFeedback(uiState, pool.loadedButtons)
                assertNotNull("undoLastFeedback must pop the mistaken record", undone)
                val afterUndo = evaluateAt(store, pool, currentIndex)
                assertEquals(targetRemoteId, priorFeedback, store.progress.brands[brandKey]?.feedbackHistory)
                assertEquals(targetRemoteId, beforeError, afterUndo)
                restoredImmediately = targetRemoteId in afterUndo.activeCandidateIds &&
                    (afterUndo.candidateMismatchCounts[targetRemoteId] ?: -1) == 0

                // Re-record the truthful observation and continue to convergence.
                store.recordConfirmedFeedback(uiState, button, if (truthful) PairingResult.VALID else PairingResult.INVALID)
            } else {
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, if (truthful) PairingResult.VALID else PairingResult.INVALID)
            }
        }

        val finalEval = evaluateAt(store, pool, currentIndex)
        return UndoRunResult(
            triggered = injected,
            excludedBeforeUndo = excludedBeforeUndo,
            restoredImmediately = restoredImmediately,
            finalFalseExcluded = targetRemoteId !in finalEval.activeCandidateIds
        )
    }

    private fun traceMissingKeyEvents(pool: PreparedCohortPool, targetRemoteId: String): Pair<Int, Int> {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        var targetMissingInvalidCount = 0
        var peerMissingPreservedCount = 0

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val group = pool.signalGroups[activeRemote.remoteId]?.get(button.id)
            val uiState = buildWizardState(pool, currentIndex)
            val responded = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PRESS_CYCLE_EXACT)

            if (group != null) {
                if (!responded && targetRemoteId in group.unknown) {
                    targetMissingInvalidCount++
                }
                if (responded && group.unknown.any { it in eval.activeCandidateIds && it != targetRemoteId }) {
                    peerMissingPreservedCount++
                }
            }
            store.recordTransmission(uiState, button, simulated = false)
            store.recordConfirmedFeedback(uiState, button, if (responded) PairingResult.VALID else PairingResult.INVALID)
        }
        return targetMissingInvalidCount to peerMissingPreservedCount
    }

    private fun runToggleFirstPressMissRetry(pool: PreparedCohortPool, targetRemoteId: String): RetryRunResult {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        var presses = 0
        var toggleSimulated = false

        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val uiState = buildWizardState(pool, currentIndex)
            val truthful = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PRESS_CYCLE_EXACT)

            if (truthful && button.alternateRawPattern.isNotEmpty() && !toggleSimulated) {
                toggleSimulated = true
                // Press 0 sends primary frame; receiver ignores matching toggle bit -> INVALID.
                val frame0 = button.toIrSignal(0)
                val frame1 = button.toIrSignal(1)
                assertNotEquals("Alternate button must toggle between distinct frames", frame0, frame1)
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, PairingResult.INVALID)
                // Press 1 (Retry) sends alternate frame -> receiver responds VALID.
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, PairingResult.VALID)
            } else {
                presses++
                store.recordTransmission(uiState, button, simulated = false)
                store.recordConfirmedFeedback(uiState, button, if (truthful) PairingResult.VALID else PairingResult.INVALID)
            }
        }
        val finalEval = evaluateAt(store, pool, currentIndex)
        return RetryRunResult(
            triggered = toggleSimulated,
            presses = presses,
            falseExcluded = targetRemoteId !in finalEval.activeCandidateIds
        )
    }

    private fun verifySingleFrameExclusionRecoverable(pool: PreparedCohortPool, targetRemoteId: String): Boolean {
        val store = PairingProgressStore(SavedStateHandle())
        var currentIndex = 0
        for (step in 0 until MAX_SIMULATION_STEPS) {
            var eval = evaluateAt(store, pool, currentIndex)
            if (eval.activeCandidateIds.size <= 1) break
            if (pool.remotes[currentIndex].remoteId !in eval.activeCandidateIds) {
                currentIndex = nextActiveCandidateIndex(pool, currentIndex, eval)
                eval = evaluateAt(store, pool, currentIndex)
            }
            val nextButtonId = eval.distinguishingKeys.firstOrNull()
                ?: findActiveCandidateWithDistinguishingKey(store, pool, currentIndex, eval.activeCandidateIds)?.let {
                    currentIndex = it.first
                    it.second
                }
                ?: break

            val activeRemote = pool.remotes[currentIndex]
            val button = pool.buttonsByIdByRemote.getValue(activeRemote.remoteId).getValue(nextButtonId)
            val uiState = buildWizardState(pool, currentIndex)
            store.recordTransmission(uiState, button, simulated = false)
            val responded = oracleResponds(pool, targetRemoteId, activeRemote.remoteId, button, 0, SignalOracleMode.PHYSICAL_SINGLE_FRAME)
            store.recordConfirmedFeedback(uiState, button, if (responded) PairingResult.VALID else PairingResult.INVALID)

            val afterEval = evaluateAt(store, pool, currentIndex)
            if (targetRemoteId !in afterEval.activeCandidateIds ||
                (afterEval.candidateMismatchCounts[targetRemoteId] ?: 0) > 0
            ) {
                val undone = store.undoLastFeedback(uiState, pool.loadedButtons)
                val afterUndo = evaluateAt(store, pool, currentIndex)
                if (undone != null &&
                    targetRemoteId in afterUndo.activeCandidateIds &&
                    (afterUndo.candidateMismatchCounts[targetRemoteId] ?: -1) == 0
                ) return true
                store.restoreAllCandidates(uiState, pool.loadedButtons)
                val afterRestore = evaluateAt(store, pool, currentIndex)
                return targetRemoteId in afterRestore.activeCandidateIds &&
                    (afterRestore.candidateMismatchCounts[targetRemoteId] ?: -1) == 0
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Helper Functions (Oracle, Classification, Navigation, Statistics)
    // -------------------------------------------------------------------------

    private fun evaluateAt(
        store: PairingProgressStore,
        pool: PreparedCohortPool,
        index: Int
    ) = store.evaluateSession(
        categoryId = pool.category.id,
        brandIdx = pool.brand.brandIdx,
        remotes = pool.remotes,
        currentRemoteId = pool.remotes[index].remoteId,
        currentButtons = pool.mergedButtonsByRemote.getValue(pool.remotes[index].remoteId),
        loadedButtonsByRemote = pool.loadedButtons,
        signalGroupsByRemote = pool.signalGroups
    )

    private fun buildWizardState(pool: PreparedCohortPool, index: Int): AddRemoteUiState {
        val remote = pool.remotes[index]
        val prepared = checkNotNull(pool.cache[remote.remoteId])
        return AddRemoteUiState(
            selectedCategory = pool.category,
            selectedBrand = pool.brand,
            remotes = pool.remotes,
            currentRemoteId = remote.remoteId,
            primaryTestKey = prepared.primaryTestKey,
            secondaryTestKey = prepared.secondaryTestKey,
            allPreviewButtons = prepared.allPreviewButtons
        )
    }

    /** Exact active-candidate jump rule used by PairingModelSelection.skipNoResponse(). */
    private fun nextActiveCandidateIndex(
        pool: PreparedCohortPool,
        currentIndex: Int,
        eval: org.qinyan.rimoat.ui.viewmodel.PairingSessionEvaluation
    ): Int {
        val activeIndices = pool.remotes.indices.filter { pool.remotes[it].remoteId in eval.activeCandidateIds }
        if (activeIndices.isEmpty()) return (currentIndex + 1) % pool.remotes.size
        val bestMatch = activeIndices.maxOf { eval.candidateMatchCounts[pool.remotes[it].remoteId] ?: 0 }
        val preferred = activeIndices.filter { (eval.candidateMatchCounts[pool.remotes[it].remoteId] ?: 0) == bestMatch }
        return preferred.firstOrNull { it > currentIndex } ?: preferred.first()
    }

    private fun findActiveCandidateWithDistinguishingKey(
        store: PairingProgressStore,
        pool: PreparedCohortPool,
        currentIndex: Int,
        activeIds: Set<String>
    ): Pair<Int, String>? {
        val orderedIndices = pool.remotes.indices
            .filter { it != currentIndex && pool.remotes[it].remoteId in activeIds }
        for (idx in orderedIndices) {
            val otherEval = evaluateAt(store, pool, idx)
            val key = otherEval.distinguishingKeys.firstOrNull()
            if (key != null) return idx to key
        }
        return null
    }

    private fun pickBestActiveCandidate(
        pool: PreparedCohortPool,
        currentIndex: Int,
        eval: org.qinyan.rimoat.ui.viewmodel.PairingSessionEvaluation
    ): String {
        val activeIds = eval.activeCandidateIds
        if (activeIds.isEmpty()) return pool.remotes[currentIndex].remoteId
        val bestMatch = activeIds.maxOf { eval.candidateMatchCounts[it] ?: 0 }
        val currentId = pool.remotes[currentIndex].remoteId
        if (currentId in activeIds && (eval.candidateMatchCounts[currentId] ?: 0) == bestMatch) {
            return currentId
        }
        return pool.remotes.first { it.remoteId in activeIds && (eval.candidateMatchCounts[it.remoteId] ?: 0) == bestMatch }.remoteId
    }

    private fun oracleResponds(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        candidateRemoteId: String,
        button: RemoteButton,
        pressIndex: Int,
        mode: SignalOracleMode
    ): Boolean {
        val group = pool.signalGroups[candidateRemoteId]?.get(button.id)
        if (mode == SignalOracleMode.PRESS_CYCLE_EXACT) {
            if (group != null) return targetRemoteId in group.same
            if (candidateRemoteId == targetRemoteId && button.isAvailableForPairing()) return true
            val candCycle = pressCycleKey(button) ?: return false
            val fn = staticFunctionKey(button) ?: return false
            val targetButtons = pool.mergedButtonsByRemote.getValue(targetRemoteId)
            return targetButtons.any { staticFunctionKey(it) == fn && pressCycleKey(it) == candCycle }
        }

        // PHYSICAL_SINGLE_FRAME: target responds if the emitted single frame equals target's primary or alternate frame.
        if (group == null && candidateRemoteId == targetRemoteId && button.isAvailableForPairing()) return true
        val emitted = button.toIrSignal(pressIndex)
        val targetButton: RemoteButton? = if (group != null) {
            val targetButtonId = group.knownMembers[targetRemoteId]
            targetButtonId?.let { pool.buttonsByIdByRemote.getValue(targetRemoteId)[it] }
        } else {
            val fn = staticFunctionKey(button)
            if (fn == null) null else pool.mergedButtonsByRemote.getValue(targetRemoteId)
                .singleOrNull { staticFunctionKey(it) == fn }
        }
        if (targetButton == null || !targetButton.isStaticPairingKey()) return false
        if (emitted == targetButton.toIrSignal(0)) return true
        return targetButton.alternateRawPattern.isNotEmpty() && emitted == targetButton.toIrSignal(1)
    }

    private fun isPartialAlternateOverlap(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        candidateRemoteId: String,
        button: RemoteButton
    ): Boolean {
        val group = pool.signalGroups[candidateRemoteId]?.get(button.id) ?: return false
        val targetButtonId = group.knownMembers[targetRemoteId] ?: return false
        val targetButton = pool.buttonsByIdByRemote.getValue(targetRemoteId)[targetButtonId] ?: return false
        val candHasAlt = button.alternateRawPattern.isNotEmpty()
        val targetHasAlt = targetButton.alternateRawPattern.isNotEmpty()
        if (!candHasAlt && !targetHasAlt) return false
        val emitted = button.toIrSignal(0)
        val frameMatches = emitted == targetButton.toIrSignal(0) ||
            (targetHasAlt && emitted == targetButton.toIrSignal(1))
        return frameMatches && targetRemoteId in group.different
    }

    private fun classifyMultiSolution(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        activeIds: Set<String>
    ): Pair<MultiSolutionClass, Boolean> {
        val peers = activeIds.filter { it != targetRemoteId }
        if (peers.isEmpty()) return MultiSolutionClass.UNIQUE to false

        val targetAllGroups = pool.signalGroups[targetRemoteId].orEmpty().values
        val targetCommonGroups = pool.commonGroupsByRemote[targetRemoteId].orEmpty()
        var allCompletelyEquivalent = true
        var allCommonKeysSame = true
        var anySharedSignalConflict = false

        for (peerId in peers) {
            val peerAllGroups = pool.signalGroups[peerId].orEmpty().values
            val peerCommonGroups = pool.commonGroupsByRemote[peerId].orEmpty()

            val completelyEq = targetAllGroups.all { peerId in it.same } &&
                peerAllGroups.all { targetRemoteId in it.same }
            if (!completelyEq) allCompletelyEquivalent = false

            val commonEq = targetCommonGroups.all { peerId in it.same } &&
                peerCommonGroups.all { targetRemoteId in it.same }
            if (!commonEq) allCommonKeysSame = false

            if (targetAllGroups.any { peerId in it.different }) {
                anySharedSignalConflict = true
            }
        }

        val multiClass = when {
            allCompletelyEquivalent -> MultiSolutionClass.COMPLETELY_EQUIVALENT
            allCommonKeysSame -> MultiSolutionClass.COMMON_KEYS_ONLY
            else -> MultiSolutionClass.STILL_DISTINGUISHABLE
        }
        return multiClass to anySharedSignalConflict
    }

    private fun measureCommonKeyAgreement(
        pool: PreparedCohortPool,
        targetRemoteId: String,
        chosenRemoteId: String
    ): Pair<Int, Int> {
        val targetCommonGroups = pool.commonGroupsByRemote[targetRemoteId].orEmpty()
        val matched = targetCommonGroups.count { chosenRemoteId in it.same }
        return matched to targetCommonGroups.size
    }

    private fun staticFunctionKey(button: RemoteButton): StaticFunctionKey? {
        button.key?.let { return StaticFunctionKey(key = it) }
        val type = button.sourceKeyType?.takeIf { it >= 0 } ?: return null
        return StaticFunctionKey(sourceKeyType = type, sourceLabel = button.label)
    }

    private fun pressCycleKey(button: RemoteButton): PressCycleKey? {
        if (!button.isStaticPairingKey()) return null
        if (button.signalType == SignalType.NEC) return PressCycleKey(button.toIrSignal(0), null)
        val alternate = if (button.alternateRawPattern.isEmpty()) null else button.toIrSignal(1)
        return PressCycleKey(button.toIrSignal(0), alternate)
    }

    private fun transmittedSignalKey(button: RemoteButton, pressIndex: Int): TransmittedSignalKey {
        val fn = staticFunctionKey(button) ?: StaticFunctionKey(sourceLabel = button.label.trim())
        return TransmittedSignalKey(fn, button.toIrSignal(pressIndex))
    }

    private fun aggregate(label: String, brandCount: Int, runs: List<TargetRunMetrics>): AggregateMetrics {
        val presses = runs.map { it.presses }
        val commonPresses = runs.map { it.commonStagePresses }
        return AggregateMetrics(
            label = label,
            brandCount = brandCount,
            targetCount = runs.size,
            medianPresses = median(presses),
            p90Presses = percentile90(presses),
            maxPresses = presses.maxOrNull() ?: 0,
            totalDuplicatePresses = runs.sumOf { it.duplicateSignalPresses },
            falseExclusions = runs.count { it.falseExcluded },
            multiSolutionCount = runs.count { it.activeCandidateCount > 1 },
            completelyEquivalentCount = runs.count { it.multiSolutionClass == MultiSolutionClass.COMPLETELY_EQUIVALENT },
            commonKeysOnlyCount = runs.count { it.multiSolutionClass == MultiSolutionClass.COMMON_KEYS_ONLY },
            stillDistinguishableCount = runs.count { it.multiSolutionClass == MultiSolutionClass.STILL_DISTINGUISHABLE },
            sharedSignalConflictCount = runs.count { it.hasSharedSignalConflict },
            matchedCommonKeys = runs.sumOf { it.matchedCommonKeys },
            totalCommonKeys = runs.sumOf { it.totalCommonKeys },
            fullCommonKeyMatchTargets = runs.count { it.matchedCommonKeys == it.totalCommonKeys },
            commonStageMedianPresses = median(commonPresses),
            commonStageP90Presses = percentile90(commonPresses),
            commonStageMultiCount = runs.count { it.commonStageMultiClass != MultiSolutionClass.UNIQUE },
            commonStageCompletelyEquivalentCount = runs.count { it.commonStageMultiClass == MultiSolutionClass.COMPLETELY_EQUIVALENT },
            commonStageCommonKeysOnlyCount = runs.count { it.commonStageMultiClass == MultiSolutionClass.COMMON_KEYS_ONLY },
            commonStageStillDistinguishableCount = runs.count { it.commonStageMultiClass == MultiSolutionClass.STILL_DISTINGUISHABLE },
            commonStageMatchedCommonKeys = runs.sumOf { it.commonStageMatchedCommonKeys }
        )
    }

    private fun median(values: List<Int>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid].toDouble()
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }

    /** Nearest-rank 90th percentile: sorted[ceil(0.9 * N) - 1]. */
    private fun percentile90(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val idx = ceil(0.9 * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[idx]
    }

    private fun format1(value: Double): String = String.format(Locale.US, "%.1f", value)
    private fun formatPct(ratio: Double): String = String.format(Locale.US, "%.1f%%", ratio * 100.0)

    private fun printComparisonLine(tag: String, seq: AggregateMetrics, rec: AggregateMetrics) {
        println(
            "$tag[${seq.label}] brands=${seq.brandCount} N=${seq.targetCount} | " +
                "SEQ(med=${format1(seq.medianPresses)}, p90=${seq.p90Presses}, max=${seq.maxPresses}, " +
                "dups=${seq.totalDuplicatePresses}[avg=${format1(seq.meanDuplicatePresses)}], " +
                "falseExcl=${seq.falseExclusions}, " +
                "multi=${seq.multiSolutionCount}/${seq.targetCount}[${formatPct(seq.multiSolutionRatio)}]" +
                "{eq=${seq.completelyEquivalentCount},ckOnly=${seq.commonKeysOnlyCount},dist=${seq.stillDistinguishableCount},conflict=${seq.sharedSignalConflictCount}}, " +
                "ckAgree=${seq.matchedCommonKeys}/${seq.totalCommonKeys}[${formatPct(seq.commonKeyAgreementRatio)}], fullCkTargets=${seq.fullCommonKeyMatchTargets}/${seq.targetCount}) | " +
                "REC_FULL(med=${format1(rec.medianPresses)}, p90=${rec.p90Presses}, max=${rec.maxPresses}, " +
                "dups=${rec.totalDuplicatePresses}[avg=${format1(rec.meanDuplicatePresses)}], " +
                "falseExcl=${rec.falseExclusions}, " +
                "multi=${rec.multiSolutionCount}/${rec.targetCount}[${formatPct(rec.multiSolutionRatio)}]" +
                "{eq=${rec.completelyEquivalentCount},ckOnly=${rec.commonKeysOnlyCount},dist=${rec.stillDistinguishableCount},conflict=${rec.sharedSignalConflictCount}}, " +
                "ckAgree=${rec.matchedCommonKeys}/${rec.totalCommonKeys}[${formatPct(rec.commonKeyAgreementRatio)}], fullCkTargets=${rec.fullCommonKeyMatchTargets}/${rec.targetCount}) | " +
                "REC_COMMON_STAGE(med=${format1(rec.commonStageMedianPresses)}, p90=${rec.commonStageP90Presses}, " +
                "multi=${rec.commonStageMultiCount}/${rec.targetCount}{eq=${rec.commonStageCompletelyEquivalentCount},ckOnly=${rec.commonStageCommonKeysOnlyCount},dist=${rec.commonStageStillDistinguishableCount}}, " +
                "ckAgree=${rec.commonStageMatchedCommonKeys}/${rec.totalCommonKeys}[${formatPct(rec.commonStageCommonKeyAgreementRatio)}])"
        )
    }

    private fun hashBundledAsset(assetName: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        appContext.assets.open(assetName).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        private const val CATALOG_ASSET_NAME = "catalog_v1.db"
        private const val TV_CATEGORY_ID = 1
        private const val AC_CATEGORY_ID = 2
        private const val FAN_CATEGORY_ID = 3
        private const val STB_CATEGORY_ID = 5
        private const val SEQUENTIAL_CONFIRM_KEYS = 3
        private const val MAX_SIMULATION_STEPS = 200

        private val LOW_COHORT_CATEGORY_IDS = listOf(1, 3, 4, 5, 10, 11)

        /** Mirrors commonPairingKeys in PairingSignalGroups.kt for common-key agreement metrics. */
        private val EVAL_COMMON_KEYS = setOf(
            ButtonKey.POWER,
            ButtonKey.POWER_ON,
            ButtonKey.POWER_OFF,
            ButtonKey.SOURCE,
            ButtonKey.OK,
            ButtonKey.VOLUME_UP,
            ButtonKey.VOLUME_DOWN,
            ButtonKey.MUTE,
            ButtonKey.CHANNEL_UP,
            ButtonKey.CHANNEL_DOWN,
            ButtonKey.HOME,
            ButtonKey.MENU,
            ButtonKey.BACK,
            ButtonKey.MODE,
            ButtonKey.FAN_SPEED
        )
    }
}
