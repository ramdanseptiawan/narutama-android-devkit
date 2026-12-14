package id.narutama.devkit

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import id.narutama.devkit.core.model.Artifact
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
    private val queue = ArrayDeque<Pending>()
    private val checkpoint = context.getSharedPreferences("active_build", Context.MODE_PRIVATE)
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
        queue.addLast(Pending(label, project, task, offline, install, signing, target, customTask))
        publishQueue()
        startServiceIfNeeded()
    }

    fun recoverIfNeeded() {
        if (checkpoint.contains("job")) startServiceIfNeeded()
    }

    private fun startServiceIfNeeded() {
        if (serviceRequested) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, BuildService::class.java))
            serviceRequested = true
        } catch (e: IllegalStateException) {
            mutableState.update { it.copy(message = e.message ?: "Open Narutama to start the build.") }
        }
    }

    fun remove(id: String) {
        queue.removeAll { it.label.id == id }
        publishQueue()
    }

    private fun publishQueue() = mutableState.update { it.copy(pending = queue.map(Pending::label)) }

    fun serviceStopped() { serviceRequested = false }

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

    suspend fun drain(onStarted: (String) -> Unit, onFinished: (String, String) -> Unit) {
        checkpoint.getString("job", null)?.let { id ->
            val name = checkpoint.getString("project", null) ?: "Android project"
            onStarted(name)
            begin(name)
            try {
                container.prepareRuntime()
                val result = observe(JobId(id))
                finish(result, checkpoint.getBoolean("install", false))
                onFinished(name, result.snapshot.status.notice)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                container.database.reconcileStaleJobsOnStartup()
                val notice = "Build interrupted. Run it again from the workspace."
                mutableState.update { it.copy(message = notice) }
                onFinished(name, notice)
            }
            clearCheckpoint()
        }

        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            publishQueue()
            begin(next.project.displayName)
            onStarted(next.project.displayName)
            try {
                val settings = container.preferencesRepository.preferencesFlow.first()
                val ram = container.telemetryReader.readDeviceTelemetry().availableRamMiB
                val target = next.target
                val debugTask = next.task == BuildTask.ASSEMBLE_DEBUG || next.task == BuildTask.TEST_DEBUG_UNIT_TEST
                val request = BuildRequest(
                    next.project.id, next.project.profileId, next.task,
                    module = target?.module ?: ":app",
                    options = settings.buildOptions(ram, next.offline),
                    idempotencyKey = next.label.id, signing = next.signing,
                    variant = target?.variant?.takeIf { debugTask },
                    customTask = next.customTask
                )
                container.prepareRuntime()
                val id = start(request)
                withContext(Dispatchers.IO) {
                    checkpoint.edit().putString("job", id.value).putString("project", next.project.displayName)
                        .putBoolean("install", next.install).commit()
                }
                val result = observe(id)
                finish(result, next.install)
                onFinished(next.project.displayName, result.snapshot.status.notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = e.message ?: "Could not finish the build."
                mutableState.update { it.copy(message = message) }
                onFinished(next.project.displayName, "Build failed. Open Narutama for details.")
            }
            clearCheckpoint()
        }
    }

    private fun begin(name: String) = mutableState.update {
        it.copy(projectName = name, snapshot = null, events = emptyList(), artifacts = null, message = null)
    }

    private suspend fun clearCheckpoint() = withContext(Dispatchers.IO) { checkpoint.edit().clear().commit() }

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

    private suspend fun observe(id: JobId): FinishedBuild = coroutineScope {
        var snapshot = status(id)
        mutableState.update { it.copy(snapshot = snapshot) }
        val logs = launch {
            var after = 0L
            while (mutableState.value.snapshot?.let { !it.status.isTerminal || after < it.lastSeq } == true) {
                try {
                    backend.observeJob(id, after).collect { event ->
                        after = event.seq
                        mutableState.update { it.copy(events = (it.events + event).takeLast(1500)) }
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
                mutableState.update { it.copy(snapshot = snapshot) }
            }
            withTimeoutOrNull(2_500) { state.first { (it.events.lastOrNull()?.seq ?: 0) >= snapshot.lastSeq } }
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
