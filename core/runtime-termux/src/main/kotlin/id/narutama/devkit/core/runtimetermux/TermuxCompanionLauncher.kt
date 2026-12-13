package id.narutama.devkit.core.runtimetermux

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import androidx.core.content.ContextCompat
import id.narutama.devkit.core.model.DeviceTelemetry

/**
 * Companion Termux package discovery, permission checks, fixed-path RUN_COMMAND launching,
 * and live ARM64 device telemetry (architecture.md §6.1, §6.2, §14).
 */
class TermuxCompanionLauncher(private val context: Context) {

    fun isTermuxInstalled(): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    fun getTermuxVersionName(): String? {
        return runCatching {
            context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0).versionName
        }.getOrNull()
    }

    fun isRunCommandPermissionGranted(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            PERMISSION_RUN_COMMAND
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Launches the audited fixed bridge launcher inside Termux without any shell interpolation
     * of user input (architecture.md §6.2).
     */
    fun startBridgeViaRunCommand(subcommand: String = "start"): Result<Unit> {
        require(subcommand in ALLOWED_LAUNCHER_ARGS) {
            "Disallowed launcher subcommand: $subcommand"
        }
        if (!isTermuxInstalled()) {
            return Result.failure(IllegalStateException("Termux (com.termux) is not installed."))
        }
        if (!isRunCommandPermissionGranted()) {
            return Result.failure(SecurityException("Permission $PERMISSION_RUN_COMMAND not granted."))
        }
        return runCatching {
            val intent = Intent(ACTION_RUN_COMMAND).apply {
                setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
                putExtra(EXTRA_COMMAND_PATH, FIXED_BRIDGE_LAUNCHER_PATH)
                putExtra(EXTRA_ARGUMENTS, arrayOf(subcommand))
                putExtra(EXTRA_WORKDIR, FIXED_NARUTAMA_HOME)
                putExtra(EXTRA_BACKGROUND, true)
            }
            context.startService(intent)
            Unit
        }
    }

    /**
     * Honest foreground Termux fallback when embedded PTY bridge is not yet paired
     * (prd.md §1, §8.4 AI-04).
     */
    fun openTermuxForegroundApp(): Result<Unit> {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE)
            ?: return Result.failure(IllegalStateException("Termux is not installed on this device."))
        return runCatching {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
        }
    }

    fun readDeviceTelemetry(): DeviceTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        val statFs = StatFs(Environment.getDataDirectory().path)
        val freeMiB = (statFs.availableBlocksLong * statFs.blockSizeLong) / (1024L * 1024L)
        val totalRamMiB = memInfo.totalMem / (1024L * 1024L)
        val availRamMiB = memInfo.availMem / (1024L * 1024L)

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalLabel = when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Nominal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate Load"
            PowerManager.THERMAL_STATUS_SEVERE -> "Throttling (Severe)"
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Critical Thermal!"
            else -> "Nominal"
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

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
        const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"

        const val FIXED_NARUTAMA_HOME = "/data/data/com.termux/files/home/.narutama"
        const val FIXED_BRIDGE_LAUNCHER_PATH = "/data/data/com.termux/files/home/.narutama/bin/devkit-launch"
        private val ALLOWED_LAUNCHER_ARGS = setOf("start", "stop", "status", "doctor")

        val AUDITED_BOOTSTRAP_SCRIPT: String = """
            #!/data/data/com.termux/files/usr/bin/bash
            set -euo pipefail
            umask 077
            echo "[Narutama] Initializing canonical companion directory (~/.narutama)..."
            mkdir -p "${'$'}HOME/.narutama"/{bin,state/pairing,state/jobs,state/manifests,sdk,tools,agents,cache,projects}
            chmod 700 "${'$'}HOME/.narutama" "${'$'}HOME/.narutama/state"
            pkg update -y
            pkg install -y git openjdk-17 aapt2 openssl-tool
            echo "[Narutama] Ensure allow-external-apps=true is enabled in ~/.termux/termux.properties"
            echo "[Narutama] Starting loopback TLS bridge (127.0.0.1)..."
        """.trimIndent()
    }
}
