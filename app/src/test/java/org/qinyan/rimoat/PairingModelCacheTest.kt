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
        assertEquals(models.map { it.remoteId }, profiles)
        assertEquals(listOf(models.first().remoteId), tests)
        val prepared = checkNotNull(cache[models.first().remoteId])
        val best = prepared.distinguishingKeys.first()
        val group = prepared.signalGroups.getValue(best)
        assertTrue(group.groupCount > 1)
        assertTrue(group.separatedPairs > 0)
        assertEquals(models.map { it.remoteId }.toSet(), group.same + group.different + group.unknown)
        val switchTime = measureNanoTime { models.drop(1).forEach { cache.prepare(it, models) } }
        val revisitTime = measureNanoTime { models.reversed().forEach { cache.prepare(it, models) } }
        assertEquals(models.map { it.remoteId }, profiles)
        assertEquals(profiles, tests)
        assertSame(prepared, cache[models.first().remoteId])
        val key = prepared.allPreviewButtons.single { it.id == best }
        println("TV brand=${brand.brandIdx} candidates=${models.size} profiles=${profiles.size} testKeys=${tests.size} " +
            "best=${key.key} groups=${group.groupCount} same=${group.same.size} different=${group.different.size} " +
            "unknown=${group.unknown.size} firstUs=${firstTime / 1000} switchUs=${switchTime / 1000} revisitUs=${revisitTime / 1000}")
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
        val load = launch { cache.prepare(models.first(), models) }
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
}
