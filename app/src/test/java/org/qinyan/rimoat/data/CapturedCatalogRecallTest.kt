package org.qinyan.rimoat.data

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.i18n.AppStrings
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CapturedCatalogRecallTest {
    private fun RemoteButton.capture() = IrSignal.Raw(frequencyHz, rawPattern.toIntArray())

    @Test
    fun sharedPowerGroupsKeepEveryModelAndItsVolumeAndChannelKeys() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val catalog = IrDatabaseRepository(app)
        val expectedSizes = mapOf(12 to 33, 27 to 24, 37 to 22, 54 to 25, 58 to 43, 60 to 22)
        for ((brand, expectedSize) in expectedSizes) {
            val models = catalog.getRemotesForBrand(1, brand)
            val groups = models.mapNotNull { model ->
                catalog.getTestKeysForRemote(model.remoteId).first
                    ?.takeIf { it.sourceKeyType == 800 }
                    ?.let { it.capture() to model }
            }.groupBy({ it.first }, { it.second })
            val (signal, members) = groups.maxBy { it.value.size }
            assertEquals("brand $brand", expectedSize, members.size)
            val matches = catalog.matchCapturedSignal(signal, categoryId = 1, brandIdx = brand)
            assertTrue(matches.all { it.model.brandIdx == brand && it.model.categoryId == 1 })
            assertEquals(matches.size, matches.distinctBy { it.model.remoteId }.size)
            val fullScore = matches.filter { it.score == 1f }.associateBy { it.model.remoteId }
            val missingIds = members.map { it.remoteId }.toSet() - fullScore.keys
            assertTrue("missing $missingIds", missingIds.isEmpty())
            val firstPage = catalog.matchCapturedSignal(signal, categoryId = 1, brandIdx = brand, limit = 20)
            assertEquals(matches.take(20), firstPage)
            val outside = members.filterNot { model -> firstPage.any { it.model.remoteId == model.remoteId } }
            assertTrue(outside.isNotEmpty())
            val outsideKeys = outside.flatMap { model ->
                val actual = fullScore.getValue(model.remoteId).model
                assertEquals(model, actual)
                catalog.buildRemoteProfile(actual).buttons.mapNotNull { it.sourceKeyType }
            }
            assertTrue("brand $brand keys $outsideKeys", outsideKeys.containsAll(listOf(807, 808, 809, 810)))
        }
    }

    @Test
    fun fullCatalogContainsEveryScopedTvHitIncludingAlternateFrames() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val catalog = IrDatabaseRepository(app)
        for ((brand, targetId, exactCount) in listOf(
            Triple(58, "R_tv_58_80_66", 44),
            Triple(12, "R_tv_12_72_324", 33)
        )) {
            val power = requireNotNull(catalog.getTestKeysForRemote(targetId).first).capture()
            val scoped = catalog.matchCapturedSignal(power, categoryId = 1, brandIdx = brand)
            assertEquals(exactCount, scoped.count { it.score == 1f })
            assertTrue(scoped.indexOfFirst { it.model.remoteId == targetId } >= 20)
            val tv = catalog.matchCapturedSignal(power, categoryId = 1)
            val all = catalog.matchCapturedSignal(power)
            assertTrue(all.any { it.model.categoryId != 1 })
            assertEquals(all.size, all.distinctBy { it.model.remoteId }.size)
            assertTrue(all.zipWithNext().all { (a, b) -> a.score >= b.score })
            val scores = all.associate { it.model.remoteId to it.score }
            for (match in tv + scoped) {
                assertEquals(match.model.remoteId, match.score, scores.getValue(match.model.remoteId), 0f)
            }
            val target = all.single { it.model.remoteId == targetId }
            assertEquals(800, target.matchedKeyType)
            assertEquals(1f, target.score, 0f)
        }
        val alternating = catalog.getRemotesForBrand(1, 12).single { it.remoteId == "R_tv_12_116_326" }
        val key = catalog.buildRemoteProfile(alternating).buttons.first {
            it.alternateRawPattern.isNotEmpty() && it.rawPattern != it.alternateRawPattern
        }
        val alternate = IrSignal.Raw(key.alternateFrequencyHz, key.alternateRawPattern.toIntArray())
        for (category in listOf(1, null)) {
            val result = catalog.matchCapturedSignal(alternate, categoryId = category)
            val match = result.single { it.model.remoteId == alternating.remoteId }
            assertEquals(1f, match.score, 0f)
            assertEquals(key.sourceKeyType, match.matchedKeyType)
        }
    }
}
