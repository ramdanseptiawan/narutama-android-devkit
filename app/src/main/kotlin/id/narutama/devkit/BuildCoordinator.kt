package id.narutama.devkit

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import id.narutama.devkit.core.common.GradlePhaseTracker
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildPhaseProgress
import id.narutama.devkit.core.model.BuildRequest
import id.narutama.devkit.core.model.BuildSigning
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.RunTarget
import id.narutama.devkit.core.model.QueuedBuild
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

internal data class FinishedBuild(val snapshot: JobSnapshot, val artifacts: List<Artifact>)

internal data class BuildState(
    val pending: List<QueuedBuild> = emptyList(),
    val projectName: String? = null,
    val snapshot: JobSnapshot? = null,
    val events: List<JobEvent> = emptyList(),
    val phaseProgress: BuildPhaseProgress? = null,
    val artifacts: List<Artifact>? = null,
    val message: String? = null,
    val readyToInstall: List<FinishedBuild> = emptyList()
)

internal class BuildCoordinator(private val context: Context, private val container: DevKitAppContainer) {
    private data class Pending(
        val label: QueuedBuild, val project: Project, val task: BuildTask,
        val offline: Boolean, val install: Boolean, val signing: BuildSigning?, val target: RunTarget?,
        val customTask: String? = null
    )

    private val backend get() = container.runtimeBackend
    private val queueLock = Any()
    private val queue = ArrayDeque<Pending>()
    private val checkpoint = context.getSharedPreferences("active_build", Context.MODE_PRIVATE)
    private val buildHistoryPrefs = context.getSharedPreferences("build_phase_history", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(BuildState())
    val state = mutableState.asStateFlow()
    private var serviceRequested = false

    fun enqueue(
        project: Project,
        task: BuildTask,
        offline: Boolean,
        install: Boolean,
        signing: BuildSigning?,
        target: RunTarget?,
        customTask: String? = null
    ) {
        val title = when {
            task == BuildTask.CUSTOM && !customTask.isNullOrBlank() -> customTask
            install -> target?.let { "Run ${it.module} · ${it.variant}" } ?: "Run Debug"
            else -> task.displayTitle
        }
        val label = QueuedBuild(UUID.randomUUID().toString(), title, project.displayName)
        val pendingLabels = synchronized(queueLock) {
            queue.addLast(Pending(label, project, task, offline, install, signing, target, customTask))
            queue.map(Pending::label)
        }
        mutableState.update { it.copy(pending = pendingLabels) }
        startServiceIfNeeded()
    }

    fun recoverIfNeeded() {
        if (checkpoint.contains("job")) startServiceIfNeeded()
    }

    private fun startServiceIfNeeded() {
        val shouldStart = synchronized(queueLock) {
            if (serviceRequested) false
            else {
                serviceRequested = true
                true
            }
        }
        if (!shouldStart) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, BuildService::class.java))
        } catch (e: IllegalStateException) {
            synchronized(queueLock) { serviceRequested = false }
            mutableState.update { it.copy(message = e.message ?: "Open Narutama to start the build.") }
        }
    }

    fun remove(id: String) {
        val pendingLabels = synchronized(queueLock) {
            queue.removeAll { it.label.id == id }
            queue.map(Pending::label)
        }
        mutableState.update { it.copy(pending = pendingLabels) }
    }

    private fun pollNextPending(): Pair<Pending, List<QueuedBuild>>? = synchronized(queueLock) {
        if (queue.isEmpty()) null
        else queue.removeFirst() to queue.map(Pending::label)
    }

    fun serviceStopped() {
        val hasMoreWork = synchronized(queueLock) {
            serviceRequested = false
            queue.isNotEmpty()
        }
        if (hasMoreWork) startServiceIfNeeded()
    }

    fun consumeMessage(message: String) = mutableState.update {
        if (it.message == message) it.copy(message = null) else it
    }

    fun consumeInstaller(id: JobId) = mutableState.update {
        it.copy(readyToInstall = it.readyToInstall.filterNot { build -> build.snapshot.id == id })
    }

    suspend fun cancel(id: JobId) {
        val cancelled = backend.cancelJob(id)
        mutableState.update { if (it.snapshot?.id == id) it.copy(snapshot = cancelled) else it }
    }

    suspend fun cancelActive() {
        val activeId = mutableState.value.snapshot?.takeIf { !it.status.isTerminal }?.id ?: return
        runCatching { cancel(activeId) }
    }

    suspend fun drain(
        onStarted: (String) -> Unit,
        onProgressUpdate: (project: String, activeTask: String) -> Unit = { _, _ -> },
        onFinished: (project: String, result: String, hasInstallableApk: Boolean) -> Unit
    ) {
        checkpoint.getString("job", null)?.let { id ->
            val name = checkpoint.getString("project", null) ?: "Android project"
            onStarted(name)
            begin(name)
            try {
                container.prepareRuntime()
                val result = observe(JobId(id), name, offline = false, onProgressUpdate = onProgressUpdate)
                finish(result, checkpoint.getBoolean("install", false))
                val hasApk = result.snapshot.status == JobStatus.SUCCEEDED && result.artifacts.any { it.isDirectlyInstallable }
                onFinished(name, result.snapshot.status.notice, hasApk)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                container.database.reconcileStaleJobsOnStartup()
                val notice = "Build interrupted. Run it again from the workspace."
                mutableState.update { it.copy(message = notice) }
                onFinished(name, notice, false)
            }
            clearCheckpoint()
        }

        while (true) {
            val (next, remainingLabels) = pollNextPending() ?: break
            mutableState.update { it.copy(pending = remainingLabels) }
            begin(next.project.displayName)
            onStarted(next.project.displayName)
            try {
                val settings = container.preferencesRepository.preferencesFlow.first()
                val ram = container.telemetryReader.readDeviceTelemetry().availableRamMiB
                val thermalThrottled = container.telemetryReader.isThermalThrottled()
                val baseOptions = settings.buildOptions(ram, next.offline)
                val governedOptions = if (thermalThrottled && baseOptions.workers > 1) {
                    mutableState.update { it.copy(message = "Thermal governor active: capping Gradle to 1 worker.") }
                    baseOptions.copy(workers = 1)
                } else baseOptions
                val target = next.target
                val debugTask = next.task == BuildTask.ASSEMBLE_DEBUG || next.task == BuildTask.TEST_DEBUG_UNIT_TEST
                val request = BuildRequest(
                    next.project.id, next.project.profileId, next.task,
                    module = target?.module ?: ":app",
                    options = governedOptions,
                    idempotencyKey = next.label.id, signing = next.signing,
                    variant = target?.variant?.takeIf { debugTask },
                    customTask = next.customTask
                )
                container.prepareRuntime()
                val id = start(request)
                withContext(Dispatchers.IO) {
                    checkpoint.edit(commit = true) {
                        putString("job", id.value)
                        putString("project", next.project.displayName)
                        putBoolean("install", next.install)
                    }
                }
                val result = observe(id, next.project.displayName, offline = next.offline, onProgressUpdate = onProgressUpdate)
                finish(result, next.install)
                val hasApk = result.snapshot.status == JobStatus.SUCCEEDED && result.artifacts.any { it.isDirectlyInstallable }
                onFinished(next.project.displayName, result.snapshot.status.notice, hasApk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Could not finish the build."
                mutableState.update { it.copy(message = message) }
                onFinished(next.project.displayName, "Build failed. Open Narutama for details.", false)
            }
            clearCheckpoint()
        }
    }

    private fun begin(name: String) = mutableState.update {
        it.copy(projectName = name, snapshot = null, events = emptyList(), phaseProgress = null, artifacts = null, message = null)
    }

    private suspend fun clearCheckpoint() = withContext(Dispatchers.IO) { checkpoint.edit(commit = true) { clear() } }

    private suspend fun start(request: BuildRequest): JobId {
        repeat(5) {
            try { return backend.startBuild(request) }
            catch (_: DevKitException.BusyBuildLockException) { delay(600) }
        }
        return backend.startBuild(request)
    }

    private suspend fun status(id: JobId): JobSnapshot {
        repeat(4) {
            try { return backend.jobStatus(id) }
            catch (_: IOException) {
                delay(1_000)
                container.prepareRuntime()
            }
        }
        return backend.jobStatus(id)
    }

    private suspend fun observe(
        id: JobId,
        projectName: String,
        offline: Boolean,
        onProgressUpdate: (project: String, activeTask: String) -> Unit
    ): FinishedBuild = coroutineScope {
        var snapshot = status(id)
        val prevDuration = buildHistoryPrefs.getLong("dur_${snapshot.projectId}_${snapshot.task.name}", -1L).takeIf { it > 0L }
        val tracker = GradlePhaseTracker(previousTotalDurationMs = prevDuration, isOfflineRun = offline)
        var lastNotifiedTask: String? = null
        mutableState.update { it.copy(snapshot = snapshot, phaseProgress = tracker.snapshot()) }
        val logs = launch {
            var after = 0L
            while (mutableState.value.snapshot?.let { !it.status.isTerminal || after < it.lastSeq } == true) {
                try {
                    backend.observeJob(id, after).collect { event ->
                        after = event.seq
                        val phaseSnap = tracker.onLine(event.message)
                        val taskLabel = tracker.currentTaskLabel()
                        if (taskLabel != null && taskLabel != lastNotifiedTask) {
                            lastNotifiedTask = taskLabel
                            onProgressUpdate(projectName, taskLabel)
                        }
                        mutableState.update {
                            it.copy(events = (it.events + event).takeLast(1500), phaseProgress = phaseSnap)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Status and the subsequent stream request reconcile a dropped connection.
                }
                delay(1_000)
            }
        }
        try {
            while (!snapshot.status.isTerminal) {
                delay(1_000)
                snapshot = status(id)
                mutableState.update { it.copy(snapshot = snapshot, phaseProgress = tracker.snapshot()) }
            }
            withTimeoutOrNull(2_500) { state.first { (it.events.lastOrNull()?.seq ?: 0) >= snapshot.lastSeq } }
            val finalPhase = tracker.snapshot()
            mutableState.update { it.copy(phaseProgress = finalPhase) }
            if (snapshot.status == JobStatus.SUCCEEDED && finalPhase.totalElapsedMs > 0L) {
                buildHistoryPrefs.edit { putLong("dur_${snapshot.projectId}_${snapshot.task.name}", finalPhase.totalElapsedMs) }
            }
        } finally {
            logs.cancel()
        }
        FinishedBuild(snapshot, backend.listArtifacts(snapshot.projectId))
    }

    private suspend fun finish(result: FinishedBuild, install: Boolean) {
        val ready = install && result.snapshot.status == JobStatus.SUCCEEDED
        mutableState.update {
            it.copy(artifacts = result.artifacts, readyToInstall = if (ready) it.readyToInstall + result else it.readyToInstall)
        }
        if (result.snapshot.status == JobStatus.SUCCEEDED && result.snapshot.task != BuildTask.SYNC_PROJECT) {
            try {
                container.projectStorage.saveBuildOutputs(result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(message = "Build succeeded. Could not write to the selected project folder.") }
            }
        }
    }

    private val JobStatus.notice: String get() = when (this) {
        JobStatus.SUCCEEDED -> "Build completed"
        JobStatus.CANCELLED -> "Build cancelled"
        JobStatus.INTERRUPTED -> "Build interrupted"
        else -> "Build failed. Open Narutama for details."
    }
}
