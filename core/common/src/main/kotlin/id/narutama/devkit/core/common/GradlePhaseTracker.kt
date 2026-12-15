package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.BuildPhaseProgress
import id.narutama.devkit.core.model.BuildPhaseStage

/**
 * Stateful parser mapping Gradle console output lines into the 6-stage
 * Build Phase Pipeline (`MUX-04`) with per-stage durations and cache-hit counts.
 */
class GradlePhaseTracker(
    private val startedAtMs: Long = System.currentTimeMillis(),
    private val previousTotalDurationMs: Long? = null,
    private val isOfflineRun: Boolean = false
) {
    private var activeStage: BuildPhaseStage? = null
    private var activeStageStartedAtMs: Long = startedAtMs
    private val completedStages = linkedSetOf<BuildPhaseStage>()
    private val stageDurationsMs = linkedMapOf<BuildPhaseStage, Long>()
    private var cacheHits = 0
    private var latestTaskName: String? = null

    fun onLine(line: String, nowMs: Long = System.currentTimeMillis()): BuildPhaseProgress {
        val trimmed = line.trim()
        if (trimmed.contains("FROM-CACHE") || trimmed.contains("UP-TO-DATE")) {
            cacheHits++
        }
        if (trimmed.startsWith("> Task ")) {
            latestTaskName = trimmed.removePrefix("> Task ").substringBefore(' ')
        }

        val detected = classifyStage(trimmed)
        if (detected != null && detected != activeStage) {
            activeStage?.let { prev ->
                val dur = (nowMs - activeStageStartedAtMs).coerceAtLeast(0L)
                stageDurationsMs[prev] = (stageDurationsMs[prev] ?: 0L) + dur
                completedStages += prev
            }
            activeStage = detected
            activeStageStartedAtMs = nowMs
        }

        if (trimmed.startsWith("BUILD SUCCESSFUL")) {
            activeStage?.let { prev ->
                val dur = (nowMs - activeStageStartedAtMs).coerceAtLeast(0L)
                stageDurationsMs[prev] = (stageDurationsMs[prev] ?: 0L) + dur
                completedStages += prev
            }
            activeStage = null
        }

        return snapshot(nowMs)
    }

    fun currentTaskLabel(): String? {
        val stage = activeStage?.label
        val task = latestTaskName
        return when {
            stage != null && task != null -> "$stage · $task"
            stage != null -> stage
            task != null -> task
            else -> null
        }
    }

    fun snapshot(nowMs: Long = System.currentTimeMillis()): BuildPhaseProgress {
        val durations = stageDurationsMs.toMutableMap()
        activeStage?.let { cur ->
            val live = (nowMs - activeStageStartedAtMs).coerceAtLeast(0L)
            durations[cur] = (durations[cur] ?: 0L) + live
        }
        return BuildPhaseProgress(
            activeStage = activeStage,
            completedStages = completedStages.toSet(),
            stageDurationsMs = durations,
            totalElapsedMs = (nowMs - startedAtMs).coerceAtLeast(0L),
            previousTotalDurationMs = previousTotalDurationMs,
            cacheHitCount = cacheHits,
            isOfflineRun = isOfflineRun
        )
    }

    companion object {
        fun classifyStage(line: String): BuildPhaseStage? {
            if (line.startsWith("> Configure project") || line.startsWith("Evaluating ")) {
                return BuildPhaseStage.CONFIGURE
            }
            if (!line.startsWith("> Task ")) return null
            val task = line.removePrefix("> Task ").substringBefore(' ').lowercase()
            return when {
                ":ksp" in task || ":kapt" in task || "buildconfig" in task || "sync" in task -> BuildPhaseStage.SYNC_KSP
                "compile" in task && ("kotlin" in task || "java" in task) -> BuildPhaseStage.KOTLIN
                "resource" in task || "aapt" in task || "manifest" in task || "assets" in task -> BuildPhaseStage.RESOURCES
                "dex" in task -> BuildPhaseStage.DEX
                "package" in task || "sign" in task || "bundle" in task || "assemble" in task -> BuildPhaseStage.PACKAGE_SIGN
                else -> null
            }
        }
    }
}
