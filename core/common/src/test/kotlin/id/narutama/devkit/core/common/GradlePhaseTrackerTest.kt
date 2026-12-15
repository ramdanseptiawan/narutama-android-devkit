package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.BuildPhaseStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GradlePhaseTrackerTest {

    @Test
    fun tracksAllSixGradlePhasesDurationsAndCacheHits() {
        val tracker = GradlePhaseTracker(startedAtMs = 1000L, previousTotalDurationMs = 15_000L, isOfflineRun = true)

        var snap = tracker.onLine("> Configure project :app", nowMs = 1500L)
        assertEquals(BuildPhaseStage.CONFIGURE, snap.activeStage)

        snap = tracker.onLine("> Task :app:kspDebugKotlin UP-TO-DATE", nowMs = 3000L)
        assertEquals(BuildPhaseStage.SYNC_KSP, snap.activeStage)
        assertTrue(BuildPhaseStage.CONFIGURE in snap.completedStages)
        assertEquals(1, snap.cacheHitCount)

        snap = tracker.onLine("> Task :app:compileDebugKotlin", nowMs = 5000L)
        assertEquals(BuildPhaseStage.KOTLIN, snap.activeStage)

        snap = tracker.onLine("> Task :app:processDebugResources FROM-CACHE", nowMs = 7000L)
        assertEquals(BuildPhaseStage.RESOURCES, snap.activeStage)
        assertEquals(2, snap.cacheHitCount)

        snap = tracker.onLine("> Task :app:mergeDexDebug", nowMs = 9000L)
        assertEquals(BuildPhaseStage.DEX, snap.activeStage)

        snap = tracker.onLine("> Task :app:packageDebug", nowMs = 11000L)
        assertEquals(BuildPhaseStage.PACKAGE_SIGN, snap.activeStage)

        snap = tracker.onLine("BUILD SUCCESSFUL in 11s", nowMs = 12000L)
        assertNull(snap.activeStage)
        assertEquals(6, snap.completedStages.size)
        assertEquals(11_000L, snap.totalElapsedMs)
        assertTrue(snap.isOfflineRun)
    }
}
