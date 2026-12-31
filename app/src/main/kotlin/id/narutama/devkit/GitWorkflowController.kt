package id.narutama.devkit

import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.model.GitRemoteBranch
import id.narutama.devkit.core.model.GitRemoteBranchesInfo
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class GitWorkflowController(
    private val scope: CoroutineScope,
    private val backend: RuntimeBackend,
    private val uiState: MutableStateFlow<DevKitUiState>,
    private val editorWrites: Mutex,
    private val postMessage: (String) -> Unit,
    private val refreshTabsAfterCheckout: suspend (String) -> Unit,
    private val generateEd25519SshKey: suspend () -> String
) {
    private var remoteBranchRequest = 0
    private var branchCheckout: Job? = null

    fun onProjectSwitched() {
        remoteBranchRequest += 1
    }

    suspend fun refreshGitAndTree(projectId: String) {
        val flat = backend.listFiles(projectId, "", recursive = true)
        val gs = backend.gitStatus(projectId)
        val gd = backend.gitDiff(projectId)
        val gb = runCatching { backend.gitBranches(projectId) }.getOrNull()
        val gl = runCatching { backend.gitLog(projectId, 25) }.getOrDefault(emptyList())
        val gc = runCatching { backend.gitListCheckpoints(projectId) }.getOrDefault(emptyList())
        val stashes = runCatching { backend.gitListStashes(projectId) }.getOrDefault(emptyList())
        uiState.update {
            if (it.activeProject?.id != projectId) it
            else it.copy(
                workspaceFilesFlat = flat,
                gitStatus = gs,
                gitDiff = gd,
                gitBranches = gb,
                gitCommits = gl,
                gitCheckpoints = gc,
                gitStashes = stashes
            )
        }
    }

    fun refreshGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch { refreshGitAndTree(proj.id) }
    }

    fun createGitCheckpoint() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                val cp = backend.gitCreateCheckpoint(proj.id, "manual")
                refreshGitAndTree(proj.id)
                postMessage(if (cp != null) "Saved Git checkpoint '${cp.label}'." else "Repository has no Git history yet.")
            }.onFailure { postMessage("Checkpoint failed: ${it.message}") }
        }
    }

    fun recoverGitCheckpoint(refName: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                val branch = backend.gitCreateRecoveryBranch(proj.id, refName)
                refreshGitAndTree(proj.id)
                postMessage("Recovery branch '$branch' is in the Git branch menu. Save or stash your edits before switching.")
            }.onFailure { postMessage("Could not create recovery branch: ${it.message}") }
        }
    }

    fun acceptGitHunk(patch: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitApplyHunk(proj.id, patch, stageOnly = true, reverse = false)
                refreshGitAndTree(proj.id)
                postMessage("Staged selected hunk.")
            }.onFailure { postMessage("Accept hunk failed: ${it.message}") }
        }
    }

    fun discardGitHunk(patch: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitApplyHunk(proj.id, patch, stageOnly = false, reverse = true)
                refreshGitAndTree(proj.id)
                postMessage("Discarded selected hunk.")
            }.onFailure { postMessage("Discard hunk failed: ${it.message}") }
        }
    }

    fun stashSaveGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitStashSave(proj.id, "Narutama stash")
                refreshGitAndTree(proj.id)
                postMessage("Changes stashed.")
            }.onFailure { postMessage("Git stash failed: ${it.message}") }
        }
    }

    fun stashPopGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitStashPop(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Restored latest stash.")
            }.onFailure { postMessage("Git stash pop failed: ${it.message}") }
        }
    }

    fun unshallowGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitUnshallow(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Fetched full Git history (unshallowed).")
            }.onFailure { postMessage("Unshallow failed: ${it.message}") }
        }
    }

    fun resolveGitConflict(relativePath: String, keepOurs: Boolean) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                changeTrackedFile(proj.id, relativePath) { backend.gitResolveConflict(proj.id, relativePath, keepOurs) }
                postMessage("Resolved ${relativePath.substringAfterLast('/')} (${if (keepOurs) "ours" else "theirs"}).")
            }.onFailure { postMessage("Conflict resolve failed: ${it.message}") }
        }
    }

    fun ensureEd25519SshKey() {
        scope.launch {
            runCatching {
                val pubKey = generateEd25519SshKey()
                uiState.update { it.copy(sshPublicKey = pubKey) }
                postMessage("Ed25519 SSH key ready. Copy it to GitHub/GitLab SSH keys.")
            }.onFailure { postMessage("SSH key generation failed: ${it.message}") }
        }
    }

    fun stageGitFile(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                val gs = backend.gitStageFile(proj.id, relativePath)
                val gd = backend.gitDiff(proj.id)
                uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
            }.onFailure { postMessage("Stage failed: ${it.message}") }
        }
    }

    fun unstageGitFile(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                val gs = backend.gitUnstageFile(proj.id, relativePath)
                val gd = backend.gitDiff(proj.id)
                uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
            }.onFailure { postMessage("Unstage failed: ${it.message}") }
        }
    }

    private suspend fun changeTrackedFile(projectId: String, path: String, change: suspend () -> Unit) {
        editorWrites.withLock {
            val state = uiState.value
            check(state.activeProject?.id == projectId) { "Project changed." }
            check(state.openEditorTabs.none { it.relativePath == path && it.isDirty }) {
                "Save or discard your editor draft first."
            }
            change()
        }
        refreshGitAndTree(projectId)
        refreshTabsAfterCheckout(projectId)
    }

    fun discardGitFile(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                changeTrackedFile(proj.id, relativePath) { backend.gitDiscardFile(proj.id, relativePath) }
                postMessage("Discarded changes in ${relativePath.substringAfterLast('/')}.")
            }.onFailure { postMessage("Discard failed: ${it.message}") }
        }
    }

    fun checkoutGitBranch(branch: String, create: Boolean) {
        val message = if (create) "Created and switched to '$branch'." else "Switched to branch '$branch'."
        switchGitBranch(message) { projectId -> backend.gitCheckoutBranch(projectId, branch, create) }
    }

    fun checkoutGitRemoteBranch(branch: GitRemoteBranch) {
        switchGitBranch("Switched to '${branch.name}', tracking '${branch.displayName}'.") { projectId ->
            backend.gitCheckoutRemoteBranch(projectId, branch)
        }
    }

    private fun switchGitBranch(message: String, checkout: suspend (String) -> GitStatus) {
        val proj = uiState.value.activeProject ?: return
        if (branchCheckout?.isActive == true) return
        branchCheckout = scope.launch {
            try {
                editorWrites.withLock { checkout(proj.id) }
                refreshGitAndTree(proj.id)
                refreshTabsAfterCheckout(proj.id)
                postMessage(message)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                postMessage("Branch switch failed: ${failure.message}")
            }
        }
    }

    fun loadGitRemoteBranches() {
        val proj = uiState.value.activeProject ?: return
        if (uiState.value.gitRemoteBranchesLoading) return
        val request = ++remoteBranchRequest
        uiState.update { it.copy(gitRemoteBranchesLoading = true) }
        scope.launch {
            val result = try {
                backend.gitRemoteBranches(proj.id)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                GitRemoteBranchesInfo(emptyList(), listOf(SecretRedactor.redact(failure.message ?: "Could not load remote branches.")))
            }
            uiState.update {
                if (remoteBranchRequest == request && it.activeProject?.id == proj.id) {
                    it.copy(gitRemoteBranches = result, gitRemoteBranchesLoading = false)
                } else it
            }
        }
    }

    fun pullGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitPull(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Git pull completed.")
            }.onFailure { postMessage("Git pull failed: ${it.message}") }
        }
    }

    fun pushGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.gitPush(proj.id)
                refreshGitAndTree(proj.id)
                postMessage("Git push completed.")
            }.onFailure { postMessage("Git push failed: ${it.message}") }
        }
    }

    fun stageAllGit() {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            try {
                val gs = backend.gitStageAll(proj.id)
                val gd = backend.gitDiff(proj.id)
                uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs, gitDiff = gd) else it }
                postMessage("Staged ${gs.changes.count { it.staged }} files.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Stage failed: ${e.message}")
            }
        }
    }

    fun commitGit(message: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            try {
                val gs = backend.gitCommit(proj.id, message)
                uiState.update { if (it.activeProject?.id == proj.id) it.copy(gitStatus = gs) else it }
                val hash = gs.commitHash?.take(12)
                postMessage(if (hash == null) "Commit completed on ${gs.branch}." else "Committed $hash on ${gs.branch}.")
                runCatching { refreshGitAndTree(proj.id) }.onFailure { if (it is CancellationException) throw it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Commit failed: ${e.message}")
            }
        }
    }
}
