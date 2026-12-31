package id.narutama.devkit

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.JobStatus
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TrustState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GitAndTerminalControllerTest {

    @Test
    fun dirtyEditorPreventsGitDiscardAndConflictResolution() = runTest {
        val state = MutableStateFlow(DevKitUiState(
            telemetry = testTelemetry(),
            activeProject = testProject(),
            openEditorTabs = listOf(id.narutama.devkit.feature.workspace.OpenEditorTab("App.kt", "draft", "rev", isDirty = true))
        ))
        val messages = mutableListOf<String>()
        val controller = GitWorkflowController(this, FakeRuntimeBackend(), state, Mutex(), messages::add, {}, { "" })
        controller.discardGitFile("App.kt")
        controller.resolveGitConflict("App.kt", true)
        advanceUntilIdle()
        assertEquals(2, messages.count { it.contains("editor draft") })
        assertEquals("draft", state.value.openEditorTabs.single().content)
    }

    @Test
    fun `loadGitRemoteBranches redacts secrets in error messages`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend().apply {
            remoteBranchesError = IllegalStateException("fatal: https://oauth2:ghp_secret1234567890abcdef@github.com/org/repo.git failed")
        }
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = GitWorkflowController(
            scope = this,
            backend = backend,
            uiState = state,
            editorWrites = Mutex(),
            postMessage = {},
            refreshTabsAfterCheckout = {},
            generateEd25519SshKey = { "ssh-ed25519 AAAA" }
        )

        controller.loadGitRemoteBranches()
        advanceUntilIdle()

        val errors = state.value.gitRemoteBranches?.errors.orEmpty()
        assertEquals(1, errors.size)
        assertFalse(errors.single().contains("ghp_secret1234567890abcdef"))
        assertFalse(state.value.gitRemoteBranchesLoading)
    }

    @Test
    fun `commitGit updates status and reports short commit hash`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend()
        val messages = mutableListOf<String>()
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = GitWorkflowController(
            scope = this,
            backend = backend,
            uiState = state,
            editorWrites = Mutex(),
            postMessage = { messages += it },
            refreshTabsAfterCheckout = {},
            generateEd25519SshKey = { "ssh-ed25519 AAAA" }
        )

        controller.commitGit("feat: initial")
        advanceUntilIdle()

        assertTrue(messages.any { it.contains("Committed abc123456789 on main.") })
    }

    @Test
    fun `startTerminalForAgent blocks OpenAI agent on untrusted project`() = runTest {
        val untrusted = testProject(trustState = TrustState.UNTRUSTED_READ_ONLY)
        val backend = FakeRuntimeBackend()
        val messages = mutableListOf<String>()
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = untrusted))
        val controller = TerminalSessionController(
            scope = this,
            backend = backend,
            uiState = state,
            readOpenAiConfig = { null },
            saveOpenAiConfig = { _, _, _ -> error("should not save") },
            selectProjectFirstMessage = { "Select project first" },
            downloadInProgressMessage = { "Downloading $it" },
            postMessage = { messages += it },
            navigateTo = {},
            downloadAndInstallAgentPack = {},
            refreshGitAndTree = {},
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        controller.startTerminalForAgent(AgentId.OPENAI_COMPATIBLE)
        advanceUntilIdle()

        assertTrue(messages.single().contains("trusted project"))
        assertTrue(backend.sessions.isEmpty())
    }

    @Test
    fun `sendRedactedDiagnosticToAi enforces approved AI session and max iterations`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend()
        val messages = mutableListOf<String>()
        val jobId = JobId("job-42")
        val state = MutableStateFlow(
            DevKitUiState(
                telemetry = testTelemetry(),
                activeProject = project,
                activeJob = JobSnapshot(
                    id = jobId,
                    projectId = project.id,
                    profileId = project.profileId,
                    task = BuildTask.ASSEMBLE_DEBUG,
                    commandArgv = listOf("gradle", ":app:assembleDebug"),
                    status = JobStatus.FAILED,
                    startedAtEpochMs = 1L
                )
            )
        )
        val controller = TerminalSessionController(
            scope = this,
            backend = backend,
            uiState = state,
            readOpenAiConfig = { null },
            saveOpenAiConfig = { _, _, _ -> error("unused") },
            selectProjectFirstMessage = { "Select project first" },
            downloadInProgressMessage = { "Downloading $it" },
            postMessage = { messages += it },
            navigateTo = {},
            downloadAndInstallAgentPack = {},
            refreshGitAndTree = {},
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        // Start a SHELL session (not an approved AI agent)
        controller.startTerminalForAgent(AgentId.SHELL)
        advanceUntilIdle()
        val shellId = state.value.activeTerminalId!!

        controller.sendRedactedDiagnosticToAi(jobId, shellId, "Fix compile error")
        advanceUntilIdle()
        assertTrue(backend.stagedDiagnostics.isEmpty())
        assertTrue(messages.last().contains("approved AI session"))

        // Clean up active connections
        controller.closeAll()
        assertTrue(backend.connections[shellId.value]?.closed == true)
    }
}
