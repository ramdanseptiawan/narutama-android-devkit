package id.narutama.devkit

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.InstallerState
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.OpenAiAgentConfig
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalRequest
import id.narutama.devkit.core.model.TerminalSessionState
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimeapi.TerminalConnection
import id.narutama.devkit.core.runtimetermux.standalone.AgentPackCatalog
import id.narutama.devkit.core.terminal.VtAnsiTerminalBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal class TerminalSessionController(
    private val scope: CoroutineScope,
    private val backend: RuntimeBackend,
    private val uiState: MutableStateFlow<DevKitUiState>,
    private val readOpenAiConfig: () -> OpenAiAgentConfig?,
    private val saveOpenAiConfig: (String, String, String) -> OpenAiAgentConfig,
    private val selectProjectFirstMessage: () -> String,
    private val downloadInProgressMessage: (String) -> String,
    private val postMessage: (String) -> Unit,
    private val navigateTo: (TopLevelDestination) -> Unit,
    private val downloadAndInstallAgentPack: (AgentId) -> Unit,
    private val refreshGitAndTree: suspend (String) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val terminalAttaches = Mutex()
    private val diagnosticWrites = Mutex()
    private val terminalBuffers = ConcurrentHashMap<String, VtAnsiTerminalBuffer>()
    private val activeConnections = ConcurrentHashMap<String, TerminalConnection>()
    private val outputCollectors = ConcurrentHashMap<String, Job>()
    private var ptyRefreshJob: Job? = null

    fun sendRedactedDiagnosticToAi(job: JobId, session: TerminalId, prompt: String) {
        scope.launch {
            diagnosticWrites.withLock {
                val state = uiState.value
                val project = state.activeProject ?: return@withLock
                val approvedSession = state.terminalSessions.any {
                    it.id == session && it.projectId == project.id && it.agentId != AgentId.SHELL
                }
                if (!approvedSession || state.activeTerminalId != session || session.value !in activeConnections.keys ||
                    state.activeJob?.id != job || state.activeJob.projectId != project.id
                ) {
                    postMessage("Open the approved AI session in this workspace and try again.")
                    return@withLock
                }
                if (state.aiFixIterationsUsed >= state.preferences.maxAiAutoFixIterations) {
                    postMessage("Diagnostic limit reached for this workspace.")
                    return@withLock
                }
                try {
                    backend.stageBuildDiagnostic(session, job, prompt)
                    uiState.update {
                        if (it.activeProject?.id == project.id) it.copy(aiFixIterationsUsed = it.aiFixIterationsUsed + 1) else it
                    }
                    postMessage("Diagnostic inserted. Review it in the AI terminal and press Enter to send.")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    postMessage(e.message ?: "Could not insert the build diagnostic.")
                }
            }
        }
    }

    fun startTerminalForAgent(agentId: AgentId) {
        val state = uiState.value
        val proj = state.activeProject
        if (proj == null) {
            postMessage(selectProjectFirstMessage())
            return
        }
        if (agentId != AgentId.OPENAI_COMPATIBLE) {
            val catalogEntry = AgentPackCatalog.UI_ENTRIES[agentId]
            val isReady = state.agents.any { it.agentId == agentId && it.installerState == InstallerState.READY }
            if (catalogEntry != null && !isReady) {
                if (state.agentPackInstallStates[agentId]?.isWorking == true) {
                    postMessage(downloadInProgressMessage(catalogEntry.displayName))
                    navigateTo(TopLevelDestination.AGENTS)
                } else {
                    uiState.update { it.copy(pendingAgentDownload = catalogEntry) }
                }
                return
            }
            launchTerminal(proj, agentId)
            return
        }
        if (proj.trustState != TrustState.TRUSTED_EXECUTION) {
            postMessage("Open a trusted project to start the OpenAI-compatible Agent.")
            return
        }
        scope.launch {
            val config = withContext(ioDispatcher) { readOpenAiConfig() }
            if (uiState.value.activeProject?.id != proj.id) return@launch
            if (config == null) {
                uiState.update { it.copy(openAiAgentSetup = OpenAiAgentSetup(launchProjectId = proj.id)) }
            } else {
                launchTerminal(proj, agentId, config)
            }
        }
    }

    fun dismissPendingAgentDownload() {
        uiState.update { it.copy(pendingAgentDownload = null) }
    }

    fun confirmPendingAgentDownload() {
        val entry = uiState.value.pendingAgentDownload ?: return
        uiState.update { it.copy(pendingAgentDownload = null, currentDestination = TopLevelDestination.AGENTS) }
        downloadAndInstallAgentPack(entry.agentId)
    }

    fun configureOpenAiAgent() {
        scope.launch {
            val config = withContext(ioDispatcher) { readOpenAiConfig() }
            uiState.update {
                it.copy(
                    openAiAgentSetup = OpenAiAgentSetup(
                        baseUrl = config?.baseUrl.orEmpty(),
                        model = config?.model.orEmpty(),
                        hasSavedKey = !config?.apiKey.isNullOrEmpty()
                    )
                )
            }
        }
    }

    fun dismissOpenAiAgentSetup() {
        uiState.update { it.copy(openAiAgentSetup = null) }
    }

    fun saveOpenAiAgentSetup(baseUrl: String, model: String, apiKey: String) {
        val setup = uiState.value.openAiAgentSetup?.takeUnless { it.saving } ?: return
        uiState.update { it.copy(openAiAgentSetup = setup.copy(saving = true, error = null)) }
        scope.launch {
            val config = try {
                withContext(ioDispatcher) { saveOpenAiConfig(baseUrl, model, apiKey) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                uiState.update { it.copy(openAiAgentSetup = setup.copy(error = invalid.message)) }
                return@launch
            } catch (_: Exception) {
                uiState.update { it.copy(openAiAgentSetup = setup.copy(error = "Couldn't save the agent settings.")) }
                return@launch
            }
            dismissOpenAiAgentSetup()
            val project = uiState.value.activeProject
            if (project != null && project.id == setup.launchProjectId) {
                launchTerminal(project, AgentId.OPENAI_COMPATIBLE, config)
            }
        }
    }

    private fun launchTerminal(proj: Project, agentId: AgentId, openAiConfig: OpenAiAgentConfig? = null) {
        scope.launch {
            runCatching {
                val id = backend.startTerminal(
                    TerminalRequest(projectId = proj.id, agentId = agentId, openAiConfig = openAiConfig)
                )
                val sessions = backend.listTerminalSessions(proj.id)
                uiState.update {
                    if (it.activeProject?.id == proj.id) it.copy(terminalSessions = sessions) else it
                }
                if (uiState.value.activeProject?.id == proj.id) selectTerminalSession(id)
            }.onFailure {
                if (it is CancellationException) throw it
                postMessage(it.message ?: "Failed to spawn PTY session.")
            }
        }
    }

    fun selectTerminalSession(id: TerminalId) {
        val project = uiState.value.activeProject ?: return
        if (uiState.value.terminalSessions.none { it.id == id && it.projectId == project.id }) return
        val lines = terminalBuffers[id.value]?.snapshotAnnotatedLines().orEmpty()
        uiState.update {
            it.copy(
                activeTerminalId = id,
                terminalRenderedLines = lines,
                terminalPlainTranscript = lines.joinToString("\n") { line -> line.text }
            )
        }
        scope.launch {
            try {
                terminalAttaches.withLock {
                    if (activeConnections.containsKey(id.value)) return@withLock
                    val session = uiState.value.terminalSessions.firstOrNull { it.id == id && it.projectId == project.id }
                    if (session == null || session.state == TerminalSessionState.EXITED) return@withLock
                    val connection = backend.attachTerminal(id)
                    val buffer = VtAnsiTerminalBuffer(session.cols, session.rows, uiState.value.preferences.terminalScrollbackLines)
                    terminalBuffers[id.value] = buffer
                    activeConnections[id.value] = connection
                    outputCollectors.remove(id.value)?.cancel()
                    outputCollectors[id.value] = scope.launch {
                        connection.outputBytes.collect { chunk ->
                            val replies = buffer.feedBytes(chunk)
                            if (replies.isNotEmpty()) connection.sendInput(replies)
                            if (uiState.value.activeTerminalId == id && uiState.value.activeProject?.id == project.id) {
                                val snapshot = buffer.snapshotAnnotatedLines()
                                uiState.update {
                                    it.copy(
                                        terminalRenderedLines = snapshot,
                                        terminalPlainTranscript = snapshot.joinToString("\n") { line -> line.text }
                                    )
                                }
                            }
                            if (uiState.value.activeProject?.id == project.id) {
                                ptyRefreshJob?.cancel()
                                ptyRefreshJob = scope.launch {
                                    delay(900)
                                    if (uiState.value.activeProject?.id == project.id) {
                                        runCatching { refreshGitAndTree(project.id) }
                                            .onFailure { if (it is CancellationException) throw it }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not attach to the terminal.")
            }
        }
    }

    fun sendTerminalBytes(bytes: ByteArray) {
        val activeId = uiState.value.activeTerminalId ?: return
        val conn = activeConnections[activeId.value] ?: return
        val payload = terminalBuffers[activeId.value]?.translateOutboundBytes(bytes) ?: bytes
        scope.launch {
            conn.sendInput(payload)
        }
    }

    fun resizeActiveTerminal(cols: Int, rows: Int) {
        val activeId = uiState.value.activeTerminalId ?: return
        val buf = terminalBuffers[activeId.value] ?: return
        if (buf.cols == cols && buf.rows == rows) return
        buf.resize(cols, rows)
        scope.launch {
            activeConnections[activeId.value]?.resize(cols, rows)
            val proj = uiState.value.activeProject
            if (proj != null) {
                uiState.update {
                    it.copy(
                        terminalSessions = backend.listTerminalSessions(proj.id),
                        terminalRenderedLines = buf.snapshotAnnotatedLines()
                    )
                }
            }
        }
    }

    fun stopTerminalSession(id: TerminalId) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            backend.stopTerminal(id)
            outputCollectors.remove(id.value)?.cancel()
            activeConnections.remove(id.value)?.close()
            uiState.update {
                it.copy(terminalSessions = backend.listTerminalSessions(proj.id))
            }
        }
    }

    fun closeAll() {
        ptyRefreshJob?.cancel()
        outputCollectors.values.forEach { it.cancel() }
        outputCollectors.clear()
        activeConnections.values.forEach { runCatching { it.close() } }
        activeConnections.clear()
    }
}
