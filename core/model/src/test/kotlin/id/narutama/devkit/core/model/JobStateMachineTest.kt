package id.narutama.devkit.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobStateMachineTest {

    @Test
    fun `valid job state transitions follow architecture section 7_3`() {
        assertTrue(JobStatus.QUEUED.canTransitionTo(JobStatus.RUNNING))
        assertTrue(JobStatus.QUEUED.canTransitionTo(JobStatus.CANCELLED))
        assertTrue(JobStatus.RUNNING.canTransitionTo(JobStatus.SUCCEEDED))
        assertTrue(JobStatus.RUNNING.canTransitionTo(JobStatus.FAILED))
        assertTrue(JobStatus.RUNNING.canTransitionTo(JobStatus.CANCELLING))
        assertTrue(JobStatus.RUNNING.canTransitionTo(JobStatus.INTERRUPTED))
        assertTrue(JobStatus.CANCELLING.canTransitionTo(JobStatus.CANCELLED))
        // Completed before signal edge case
        assertTrue(JobStatus.CANCELLING.canTransitionTo(JobStatus.SUCCEEDED))
    }

    @Test
    fun `terminal job states reject any subsequent transitions`() {
        val terminals = listOf(
            JobStatus.SUCCEEDED,
            JobStatus.FAILED,
            JobStatus.CANCELLED,
            JobStatus.INTERRUPTED
        )
        for (term in terminals) {
            assertTrue(term.isTerminal)
            for (next in JobStatus.entries) {
                assertFalse("Terminal $term must not transition to $next", term.canTransitionTo(next))
            }
        }
    }

    @Test
    fun `apk is directly installable while aab is distribution only`() {
        val apk = Artifact(
            id = "a1", jobId = "j1", projectId = "p1", variant = "debug",
            type = "APK", fileName = "app-debug.apk", relativeRef = "app-debug.apk",
            sizeBytes = 1024, sha256 = "abc", signatureVerified = true,
            reusedFromUpToDate = false, createdAtEpochMs = 0L
        )
        val aab = apk.copy(type = "AAB", fileName = "app-release.aab")
        assertTrue(apk.isDirectlyInstallable)
        assertFalse(aab.isDirectlyInstallable)
    }
}
