package id.narutama.devkit

import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.DeviceTelemetry

internal data class BuildResources(val options: BuildOptions, val reason: String? = null)

internal fun BuildOptions.forDevice(device: DeviceTelemetry, throttled: Boolean): BuildResources {
    val reason = when {
        throttled -> "Elevated device temperature"
        device.availableRamMiB in 1..2048L -> "Low available RAM"
        device.totalRamMiB in 1..6144L -> "Device RAM up to 6 GiB"
        else -> return BuildResources(this)
    }
    return BuildResources(
        copy(
            maxHeapMiB = minOf(1024, maxHeapMiB),
            workers = 1,
            lowResourceProfile = true,
            parallelProjects = false,
            useGradleDaemon = false
        ),
        reason
    )
}
