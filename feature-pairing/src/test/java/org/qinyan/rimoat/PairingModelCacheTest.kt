package org.qinyan.rimoat

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.ui.viewmodel.PairingModelCache
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PairingModelCacheTest {
    private val catalog get() = IrDatabaseRepository(RuntimeEnvironment.getApplication())

    @Test fun largeCatalogBuildsOneIndexAndReusesProfilesForModelChanges() = runBlocking {
        val real = catalog
        val brand = real.getBrandsForCategory(1).maxBy { it.remoteCount }
        val models = real.getRemotesForBrand(1, brand.brandIdx)
        assertTrue(models.size >= 20)
        val profiles = mutableListOf<String>()
        val tests = mutableListOf<String>()
        val counted = object : IrCatalog by real {
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                profiles += model.remoteId
                return real.buildRemoteProfile(model, customName)
            }

            override suspend fun getTestKeysForRemote(remoteId: String): Pair<RemoteButton?, RemoteButton?> {
                tests += remoteId
                return real.getTestKeysForRemote(remoteId)
            }
        }
        val cache = PairingModelCache(counted)
        val firstTime = measureNanoTime { cache.prepare(models.first(), models) }
        // Large brands (> EAGER_INDEX_THRESHOLD) prepare ONLY the first candidate immediately.
        assertEquals(listOf(models.first().remoteId), profiles)
        assertEquals(listOf(models.first().remoteId), tests)
        assertTrue(cache.hasUnindexedCandidates(models))

        // On-demand navigation to another candidate decompresses only that candidate.
        cache.prepare(models[1], models)
        assertEquals(listOf(models[0].remoteId, models[1].remoteId), profiles)
        assertEquals(listOf(models[0].remoteId, models[1].remoteId), tests)

        // Progressive background indexing finishes the remaining candidates in batches without re-reading loaded ones.
        var batchUpdates = 0
        val indexTime = measureNanoTime {
            cache.indexRemaining(models) { batchUpdates++ }
        }
        assertTrue("Expected multiple progressive batches for large brand", batchUpdates >= 2)
        assertFalse(cache.hasUnindexedCandidates(models))
        assertEquals(models.map { it.remoteId }.toSet(), profiles.toSet())
        assertEquals("Each candidate profile must be built at most once", models.size, profiles.size)

        val prepared = cache.prepare(models.first(), models)
        val best = prepared.distinguishingKeys.first()
        val group = prepared.signalGroups.getValue(best)
        assertTrue(group.groupCount > 1)
        assertTrue(group.separatedPairs > 0)
        assertEquals(models.map { it.remoteId }.toSet(), group.same + group.different + group.unknown)
        val switchTime = measureNanoTime { models.drop(1).forEach { cache.prepare(it, models) } }
        val revisitTime = measureNanoTime { models.reversed().forEach { cache.prepare(it, models) } }
        assertEquals(models.size, profiles.size)
        assertEquals(models.map { it.remoteId }.toSet(), tests.toSet())
        assertSame(prepared, cache[models.first().remoteId])
        val key = prepared.allPreviewButtons.single { it.id == best }
        println("TV brand=${brand.brandIdx} candidates=${models.size} profiles=${profiles.size} testKeys=${tests.size} " +
            "batches=$batchUpdates best=${key.key} groups=${group.groupCount} same=${group.same.size} " +
            "different=${group.different.size} unknown=${group.unknown.size} firstUs=${firstTime / 1000} " +
            "indexUs=${indexTime / 1000} switchUs=${switchTime / 1000} revisitUs=${revisitTime / 1000}")
    }

    @Test fun cancelledCatalogReadCannotOverwriteAnotherBrandsCache() = runBlocking {
        val real = catalog
        val brands = real.getBrandsForCategory(1).sortedByDescending { it.remoteCount }
        val models = real.getRemotesForBrand(1, brands.first().brandIdx)
        val nextModels = real.getRemotesForBrand(1, brands.first { it.remoteCount in 2..5 }.brandIdx)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val profiles = mutableListOf<String>()
        val cache = PairingModelCache(object : IrCatalog by real {
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                profiles += model.remoteId
                val profile = real.buildRemoteProfile(model, customName)
                if (model == models[1]) {
                    started.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
                return profile
            }
        })
        val load = launch {
            cache.prepare(models.first(), models)
            cache.indexRemaining(models)
        }
        try {
            withTimeout(10_000) { started.await() }
            load.cancel()
            cache.clear()
            val next = cache.prepare(nextModels.first(), nextModels)
            release.complete(Unit)
            load.join()
            assertTrue(load.isCancelled)
            assertNull(cache[models.first().remoteId])
            assertSame(next, cache[nextModels.first().remoteId])
            assertEquals((models.take(2) + nextModels).map { it.remoteId }, profiles)
            val nextIds = nextModels.map { it.remoteId }.toSet()
            assertTrue(next.signalGroups.isNotEmpty())
            next.signalGroups.values.forEach { group ->
                assertEquals(nextIds, group.same + group.different + group.unknown)
            }
            println("cancelledProfiles=2 nextBrand=${nextModels.first().brandIdx} nextProfiles=${nextIds.size}")
        } finally {
            release.complete(Unit)
            load.cancel()
        }
    }

    @Test fun failedCandidateRemainsUnknownUntilManualRetryRefreshesGroups() = runBlocking {
        val models = (1..3).map { IrRemoteModel("m$it", 1, "TV", 1, "Test", "Test", it, "model", 1) }
        var failed = true
        val reads = mutableListOf<String>()
        val cache = PairingModelCache(object : IrCatalog by catalog {
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null

            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?): RemoteProfile {
                reads += model.remoteId
                if (model == models.last() && failed) throw IOException()
                val pulse = if (model == models.last()) 570 else 560
                val button = RemoteButton("power", "Power", key = ButtonKey.POWER, rawPattern = listOf(9000, 4500, pulse))
                return RemoteProfile(model.remoteId, "model", buttons = listOf(button))
            }
        })
        val first = cache.prepare(models.first(), models)
        assertTrue(first.distinguishingKeys.isEmpty())
        assertEquals(setOf("m3"), first.signalGroups.getValue("power").unknown)
        cache.prepare(models[1], models)
        failed = false
        assertEquals(listOf("power"), cache.prepare(models.last(), models).distinguishingKeys)
        val refreshed = cache.prepare(models.first(), models)
        assertEquals(listOf("power"), refreshed.distinguishingKeys)
        assertTrue(refreshed.signalGroups.getValue("power").unknown.isEmpty())
        assertEquals(listOf("m1", "m2", "m3", "m3"), reads)
    }

    @Test fun acInitialTrialSignalsBuildGroupsAndSeparateRedundantProtocols() = runBlocking {
        val models = listOf(
            IrRemoteModel("ac_1", 2, "空调", 20, "TestAC", "TestAC", 1, "M1", 2),
            IrRemoteModel("ac_2", 2, "空调", 20, "TestAC", "TestAC", 2, "M2", 2),
            IrRemoteModel("ac_3", 2, "空调", 20, "TestAC", "TestAC", 3, "M3", 2)
        )
        val encoder = object : org.qinyan.rimoat.data.AcSignalEncoder {
            override suspend fun protocolFor(sourceRemoteId: String): Int = when (sourceRemoteId) {
                "ac_1", "ac_2" -> 628
                else -> 637
            }
            override suspend fun supportedModes(protocol: Int) = listOf(org.qinyan.rimoat.data.AcMode.COOL)
            override suspend fun supportsAction(
                protocol: Int,
                settings: org.qinyan.rimoat.data.AcSettings,
                action: org.qinyan.rimoat.data.AcAction
            ) = true
            override suspend fun encode(
                protocol: Int,
                settings: org.qinyan.rimoat.data.AcSettings,
                action: org.qinyan.rimoat.data.AcAction
            ) = listOf(
                org.qinyan.rimoat.hardware.IrSignal.Raw(
                    38000,
                    intArrayOf(9000, 4500, protocol * 100 + action.ordinal)
                )
            )
        }
        fun acButtons(remoteId: String) = listOf(
            RemoteButton(
                id = "${remoteId}_power_on",
                label = "开机",
                key = ButtonKey.POWER_ON,
                acAction = org.qinyan.rimoat.data.AcAction.POWER_ON,
                rawPattern = listOf(9000, 4500, 560)
            ),
            RemoteButton(
                id = "${remoteId}_temp_up",
                label = "升温",
                key = ButtonKey.TEMPERATURE_UP,
                acAction = org.qinyan.rimoat.data.AcAction.TEMP_UP,
                rawPattern = listOf(9000, 4500, 561)
            )
        )
        val acCatalog = object : IrCatalog by catalog {
            override suspend fun getTestKeysForRemote(remoteId: String) = acButtons(remoteId).let { it[0] to it[1] }
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = RemoteProfile(
                id = model.remoteId,
                name = model.modelName,
                category = org.qinyan.rimoat.data.DeviceCategory.AC,
                sourceRemoteId = model.remoteId,
                acProtocolId = encoder.protocolFor(model.remoteId),
                buttons = acButtons(model.remoteId)
            )
            override suspend fun initialAcTrialSettings(model: IrRemoteModel) = org.qinyan.rimoat.data.AcSettings()
            override suspend fun prepareAcTrialStep(
                model: IrRemoteModel,
                button: RemoteButton,
                currentSettings: org.qinyan.rimoat.data.AcSettings
            ) = org.qinyan.rimoat.data.db.prepareStatefulAcTrialStep(
                encoder = encoder,
                protocol = encoder.protocolFor(model.remoteId),
                base = currentSettings,
                action = checkNotNull(button.acAction)
            )
        }
        val cache = PairingModelCache(acCatalog)
        val prepared = cache.prepare(models.first(), models)
        val powerGroup = checkNotNull(prepared.signalGroups["ac_1_power_on"])
        assertEquals(setOf("ac_1", "ac_2"), powerGroup.same)
        assertEquals(setOf("ac_3"), powerGroup.different)
        assertTrue(powerGroup.unknown.isEmpty())
        assertEquals(2, powerGroup.groupCount)
        assertEquals(2L, powerGroup.separatedPairs)
        assertTrue("ac_1_power_on" in prepared.distinguishingKeys)
    }
}
