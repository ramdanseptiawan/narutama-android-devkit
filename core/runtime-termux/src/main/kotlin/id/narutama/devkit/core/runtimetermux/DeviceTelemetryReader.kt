package id.narutama.devkit.core.runtimetermux

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import id.narutama.devkit.core.model.DeviceTelemetry

data class PhantomProcessProbe(
    val atRisk: Boolean,
    val statusLabel: String,
    val detail: String,
    val remediation: String? = null
)

class DeviceTelemetryReader(private val context: Context) {
    fun isThermalThrottled(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return runCatching { pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE }.getOrDefault(false)
    }

    fun registerThermalListener(onStatusChanged: (Int) -> Unit): PowerManager.OnThermalStatusChangedListener {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            onStatusChanged(status)
        }
        runCatching { pm.addThermalStatusListener(listener) }
        return listener
    }

    fun unregisterThermalListener(listener: PowerManager.OnThermalStatusChangedListener) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        runCatching { pm.removeThermalStatusListener(listener) }
    }

    /**
     * Detects Android 12–16 PhantomProcessList child-process restriction risk (RT-04).
     */
    fun probePhantomProcessRisk(): PhantomProcessProbe {
        val monitorEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, "settings_enable_monitor_phantom_procs", 1)
        }.getOrDefault(1)
        return if (monitorEnabled == 0) {
            PhantomProcessProbe(
                atRisk = false,
                statusLabel = "Disabled",
                detail = "Child process restrictions are disabled on Android ${Build.VERSION.RELEASE}."
            )
        } else {
            PhantomProcessProbe(
                atRisk = true,
                statusLabel = "Restriction Active",
                detail = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) may terminate long-running Gradle workers or AI CLI subprocesses (SIGKILL / exit 137).",
                remediation = "Try low resource mode and close unused terminal sessions."
            )
        }
    }
    fun readDeviceTelemetry(): DeviceTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val freeMiB = statFs.availableBytes / (1024L * 1024L)
        val totalRamMiB = memInfo.totalMem / (1024L * 1024L)
        val availRamMiB = memInfo.availMem / (1024L * 1024L)

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalLabel = when (runCatching { pm.currentThermalStatus }.getOrNull()) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate Load"
            PowerManager.THERMAL_STATUS_SEVERE -> "Throttling (Severe)"
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical Thermal!"
            else -> "Unknown"
        }

        val primaryAbi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val arm64 = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" }

        return DeviceTelemetry(
            hostAbi = primaryAbi,
            isArm64Supported = arm64,
            androidRelease = "Android ${Build.VERSION.RELEASE}",
            sdkInt = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            totalRamMiB = totalRamMiB,
            availableRamMiB = availRamMiB,
            freeStorageMiB = freeMiB,
            thermalStatusLabel = thermalLabel,
            isLowMemoryWarning = memInfo.lowMemory || availRamMiB < 1024L,
            isLowStorageWarning = freeMiB < 4096L
        )
    }

}
