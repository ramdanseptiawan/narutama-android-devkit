package id.narutama.devkit

import id.narutama.devkit.core.model.BuildOptions
import org.junit.Assert.*
import org.junit.Test

class BuildResourcePolicyTest {
    private val fast = BuildOptions(4096, 8, offline = true, parallelProjects = true, jdkMajor = 17, useGradleDaemon = true)

    @Test fun limitedDevicesKeepOfflineAndJdkSettings() {
        for (device in listOf(testTelemetry().copy(totalRamMiB = 6144), testTelemetry().copy(availableRamMiB = 1800))) {
            val result = fast.forDevice(device, false)
            assertNotNull(result.reason)
            assertEquals(fast.copy(maxHeapMiB = 1024, workers = 1, parallelProjects = false,
                lowResourceProfile = true, useGradleDaemon = false), result.options)
        }
    }

    @Test fun coolingRestoresOriginalProfileWithoutOverwritingPreferences() {
        val device = testTelemetry()
        assertEquals(1, fast.forDevice(device, true).options.workers)
        assertEquals(BuildResources(fast), fast.forDevice(device, false))
    }

    @Test fun existingSmallerHeapIsPreserved() {
        assertEquals(512, fast.copy(maxHeapMiB = 512).forDevice(testTelemetry(), true).options.maxHeapMiB)
    }
}
