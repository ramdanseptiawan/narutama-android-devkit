package id.narutama.devkit

import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.database.EditorDraftRecord
import id.narutama.devkit.core.editor.ProjectSymbolIndex
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.feature.workspace.OpenEditorTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface EditorDraftStore {
    suspend fun readDraft(projectId: String, relativePath: String): EditorDraftRecord?
    suspend fun saveDraft(draft: EditorDraftRecord)
    suspend fun clearDraft(projectId: String, relativePath: String)
}

interface OpenTabPersistence {
    fun readSavedPaths(projectId: String): List<String>
    fun savePaths(projectId: String, paths: List<String>)
}

internal class WorkspaceEditorController(
    private val scope: CoroutineScope,
    private val backend: RuntimeBackend,
    private val draftStore: EditorDraftStore,
    private val tabPersistence: OpenTabPersistence,
    private val uiState: MutableStateFlow<DevKitUiState>,
    private val postMessage: (String) -> Unit,
    private val refreshGitAndTree: suspend (String) -> Unit,
    private val symbolDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private data class ProjectEditor(val tabs: List<OpenEditorTab>, val activePath: String?)

    val editorWrites = Mutex()
    private val inactiveProjectEditors = mutableMapOf<String, ProjectEditor>()
    private val projectSymbolIndex = ProjectSymbolIndex()
    private var openFileJob: Job? = null
    private var searchJob: Job? = null

    fun removeProjectEditor(projectId: String) {
        inactiveProjectEditors.remove(projectId)
    }

    suspend fun flushDirtyTabsForBuild(projectId: String): Boolean = editorWrites.withLock {
        for (tab in projectTabs(projectId).filter { it.isDirty }) {
            if (!writeEditorTab(projectId, tab)) {
                postMessage("Resolve the edit conflict in ${tab.relativePath} before building.")
                return@withLock false
            }
        }
        if (projectTabs(projectId).any { it.isDirty }) {
            postMessage("Files changed while saving. Run the build again.")
            return@withLock false
        }
        true
    }

    fun stashAndRestoreForProjectSwitch(
        previousProjectId: String?,
        previousTabs: List<OpenEditorTab>,
        previousActivePath: String?,
        nextProjectId: String?
    ): Pair<List<OpenEditorTab>, String?> {
        openFileJob?.cancel()
        previousProjectId?.let { inactiveProjectEditors[it] = ProjectEditor(previousTabs, previousActivePath) }
        val restored = nextProjectId?.let { inactiveProjectEditors.remove(it) }
        return (restored?.tabs.orEmpty()) to restored?.activePath
    }

    fun restoreOrOpenDefaultTabs(project: Project, flatFiles: List<FileEntry>) {
        if (openFileJob?.isActive == true || uiState.value.openEditorTabs.isNotEmpty()) return
        val existingPaths = flatFiles.filterNot { it.isDirectory }.mapTo(mutableSetOf()) { it.relativePath }
        val restoredPaths = tabPersistence.readSavedPaths(project.id)
            .filter { it.isNotBlank() && it in existingPaths }
        if (restoredPaths.isNotEmpty()) {
            restoredPaths.take(6).forEach { openFileTab(it) }
        } else {
            val defaultFile = flatFiles.firstOrNull { !it.isDirectory && (it.name == "MainActivity.kt" || it.name == "MainActivity.java") }
                ?: flatFiles.firstOrNull { !it.isDirectory && it.name == "README.md" }
                ?: flatFiles.firstOrNull { !it.isDirectory }
            if (defaultFile != null) {
                openFileTab(defaultFile.relativePath)
            }
        }
    }

    fun updateEditorTabs(projectId: String, transform: (List<OpenEditorTab>) -> List<OpenEditorTab>) {
        if (uiState.value.activeProject?.id == projectId) {
            uiState.update { it.copy(openEditorTabs = transform(it.openEditorTabs)) }
        } else {
            inactiveProjectEditors[projectId]?.let { editor ->
                val tabs = transform(editor.tabs)
                val activePath = editor.activePath?.takeIf { path -> tabs.any { it.relativePath == path } }
                inactiveProjectEditors[projectId] = ProjectEditor(tabs, activePath ?: tabs.lastOrNull()?.relativePath)
            }
        }
    }

    fun openFileTab(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        openFileJob?.cancel()
        val existing = uiState.value.openEditorTabs.firstOrNull { it.relativePath == relativePath }
        if (existing != null) {
            uiState.update { it.copy(activeEditorTabPath = relativePath) }
            return
        }
        openFileJob = scope.launch {
            try {
                val tab = editorWrites.withLock {
                    val snap = backend.readFile(proj.id, relativePath)
                    val readOnly = snap.isReadOnlyLargeFile || snap.isBinary
                    val draft = draftStore.readDraft(proj.id, snap.relativePath)
                        ?.takeIf { it.draftContent != snap.content }
                    OpenEditorTab(
                        relativePath = snap.relativePath,
                        content = draft?.draftContent ?: snap.content,
                        baseRevision = draft?.baseRevision ?: snap.revision,
                        isDirty = draft != null,
                        isReadOnly = readOnly,
                        conflictExternalRevision = draft?.let { snap.revision.takeIf { revision -> revision != it.baseRevision } }
                    )
                }
                uiState.update {
                    if (it.activeProject?.id != proj.id) it else {
                        val updatedTabs = it.openEditorTabs + tab
                        tabPersistence.savePaths(proj.id, updatedTabs.map { t -> t.relativePath })
                        it.copy(
                            openEditorTabs = updatedTabs,
                            activeEditorTabPath = tab.relativePath
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (uiState.value.activeProject?.id == proj.id) postMessage("Open file error: ${e.message}")
            }
        }
    }

    fun closeFileTab(relativePath: String) {
        val tab = uiState.value.openEditorTabs.firstOrNull { it.relativePath == relativePath } ?: return
        if (tab.isDirty) {
            uiState.update { it.copy(pendingCloseTabPath = relativePath) }
        } else {
            removeActiveTab(relativePath)
        }
    }

    fun cancelCloseFileTab() = uiState.update { it.copy(pendingCloseTabPath = null) }

    fun confirmCloseFileTab(save: Boolean) {
        val state = uiState.value
        val project = state.activeProject ?: return
        val path = state.pendingCloseTabPath ?: return
        cancelCloseFileTab()
        scope.launch {
            try {
                editorWrites.withLock {
                    val tab = projectTabs(project.id).firstOrNull { it.relativePath == path } ?: return@withLock
                    if (save && (!writeEditorTab(project.id, tab) || projectTabs(project.id).any { it.relativePath == path && it.isDirty })) {
                        uiState.update { if (it.activeProject?.id == project.id) it.copy(activeEditorTabPath = path) else it }
                        return@withLock
                    }
                    if (!save) draftStore.clearDraft(project.id, path)
                    if (uiState.value.activeProject?.id == project.id) removeActiveTab(path)
                    else updateEditorTabs(project.id) { tabs -> tabs.filterNot { it.relativePath == path } }
                }
                if (save) refreshGitAndTree(project.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not close the file.")
            }
        }
    }

    fun removeActiveTab(relativePath: String) {
        uiState.update { st ->
            val nextTabs = st.openEditorTabs.filterNot { it.relativePath == relativePath }
            st.activeProject?.let { proj ->
                tabPersistence.savePaths(proj.id, nextTabs.map { t -> t.relativePath })
            }
            val nextActive = if (st.activeEditorTabPath == relativePath) {
                nextTabs.lastOrNull()?.relativePath
            } else st.activeEditorTabPath
            st.copy(openEditorTabs = nextTabs, activeEditorTabPath = nextActive)
        }
    }

    fun editTabContent(relativePath: String, newContent: String) {
        val proj = uiState.value.activeProject ?: return
        if (proj.trustState != TrustState.TRUSTED_EXECUTION ||
            uiState.value.openEditorTabs.none { it.relativePath == relativePath && !it.isReadOnly }) return
        uiState.update { st ->
            st.copy(
                openEditorTabs = st.openEditorTabs.map { tab ->
                    if (tab.relativePath == relativePath) tab.copy(content = newContent, isDirty = true)
                    else tab
                }
            )
        }
        scope.launch {
            try {
                editorWrites.withLock {
                    val tab = projectTabs(proj.id).firstOrNull { it.relativePath == relativePath && it.isDirty }
                    if (tab?.content == newContent) persistEditorDraft(proj.id, tab)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not preserve the draft.")
            }
        }
    }

    fun saveActiveFile() {
        val proj = uiState.value.activeProject ?: return
        val activePath = uiState.value.activeEditorTabPath ?: return
        scope.launch {
            try {
                val saved = editorWrites.withLock {
                    val tab = projectTabs(proj.id).firstOrNull { it.relativePath == activePath } ?: return@launch
                    writeEditorTab(proj.id, tab)
                }
                if (saved) {
                    refreshGitAndTree(proj.id)
                    postMessage("Saved ${activePath.substringAfterLast('/')}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage("Save failed: ${e.message}")
            }
        }
    }

    fun reviewDiskVersion(relativePath: String) {
        val project = uiState.value.activeProject ?: return
        scope.launch {
            try {
                val file = backend.readFile(project.id, relativePath)
                uiState.update { if (it.activeProject?.id == project.id) it.copy(diskVersionToReview = file) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postMessage(e.message ?: "Could not read the file on disk.")
            }
        }
    }

    fun dismissDiskVersion() = uiState.update { it.copy(diskVersionToReview = null) }

    fun useReviewedDiskRevision() {
        val file = uiState.value.diskVersionToReview ?: return
        if (file.isBinary || file.isReadOnlyLargeFile) return
        dismissDiskVersion()
        scope.launch {
            editorWrites.withLock {
                updateEditorTabs(file.projectId) { tabs ->
                    tabs.map { tab ->
                        if (tab.relativePath == file.relativePath) {
                            tab.copy(baseRevision = file.revision, conflictExternalRevision = null)
                        } else tab
                    }
                }
                projectTabs(file.projectId).firstOrNull { it.relativePath == file.relativePath && it.isDirty }
                    ?.let { persistEditorDraft(file.projectId, it) }
            }
        }
    }

    fun saveConflictDraftAsCopy() {
        val file = uiState.value.diskVersionToReview ?: return
        val tab = projectTabs(file.projectId).firstOrNull { it.relativePath == file.relativePath } ?: return
        dismissDiskVersion()
        val dir = file.relativePath.substringBeforeLast('/', "")
        val base = file.relativePath.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        val copyName = if (dot > 0) "${base.substring(0, dot)}.conflict${base.substring(dot)}" else "$base.conflict"
        val copyPath = if (dir.isEmpty()) copyName else "$dir/$copyName"
        scope.launch {
            runCatching {
                backend.performFileAction(file.projectId, FileAction.CreateFile(copyPath, tab.content))
                refreshGitAndTree(file.projectId)
                if (uiState.value.activeProject?.id == file.projectId) openFileTab(copyPath)
                postMessage("Saved draft copy as $copyName")
            }.onFailure { postMessage("Save copy failed: ${it.message}") }
        }
    }

    fun reloadTabFromDisk(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                editorWrites.withLock {
                    val snap = backend.readFile(proj.id, relativePath)
                    draftStore.clearDraft(proj.id, relativePath)
                    updateEditorTabs(proj.id) { tabs ->
                        tabs.map {
                            if (it.relativePath == relativePath) {
                                it.copy(
                                    content = snap.content,
                                    baseRevision = snap.revision,
                                    isDirty = false,
                                    isReadOnly = snap.isBinary || snap.isReadOnlyLargeFile,
                                    conflictExternalRevision = null
                                )
                            } else it
                        }
                    }
                }
            }
        }
    }

    suspend fun refreshTabsAfterCheckout(projectId: String) = editorWrites.withLock {
        val state = uiState.value
        if (state.activeProject?.id != projectId) return@withLock
        val paths = state.workspaceFilesFlat.asSequence()
            .filterNot { it.isDirectory }.map { it.relativePath }.toSet()
        for (tab in state.openEditorTabs) {
            if (uiState.value.activeProject?.id != projectId) return@withLock
            val path = tab.relativePath
            if (path !in paths) {
                val current = uiState.value.openEditorTabs.firstOrNull { it.relativePath == path }
                if (current?.isDirty == false) removeActiveTab(path)
                continue
            }
            val snapshot = try {
                backend.readFile(projectId, path)
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                continue
            }
            updateEditorTabs(projectId) { tabs ->
                tabs.map { current ->
                    when {
                        current.relativePath != path -> current
                        current.isDirty -> current.copy(
                            conflictExternalRevision = snapshot.revision.takeIf { it != current.baseRevision }
                        )
                        else -> current.copy(
                            content = snapshot.content,
                            baseRevision = snapshot.revision,
                            isReadOnly = snapshot.isBinary || snapshot.isReadOnlyLargeFile,
                            conflictExternalRevision = null
                        )
                    }
                }
            }
        }
    }

    fun createNewWorkspaceFile(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.performFileAction(
                    proj.id,
                    FileAction.CreateFile(
                        relativePath = relativePath,
                        initialContent = proj.packageName.takeIf(String::isNotBlank)?.let { "package $it\n\n" }.orEmpty()
                    )
                )
                refreshGitAndTree(proj.id)
                if (uiState.value.activeProject?.id == proj.id) openFileTab(relativePath)
            }.onFailure { postMessage("Create file failed: ${it.message}") }
        }
    }

    fun createNewWorkspaceFolder(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                backend.performFileAction(proj.id, FileAction.CreateDirectory(relativePath))
                refreshGitAndTree(proj.id)
                postMessage("Created folder '$relativePath'.")
            }.onFailure { postMessage("Create folder failed: ${it.message}") }
        }
    }

    private suspend fun changeWorkspacePath(projectId: String, source: String, destination: String?) = editorWrites.withLock {
        val from = SafePathValidator.normalizeRelativePath(source)
        val to = destination?.let(SafePathValidator::normalizeRelativePath)
        require(from.isNotEmpty() && to != "") { "Choose a file or folder." }
        fun affected(path: String) = path == from || path.startsWith("$from/")
        fun remap(path: String): String? = if (affected(path)) to?.plus(path.removePrefix(from)) else path
        check(projectTabs(projectId).none { affected(it.relativePath) && it.isDirty }) {
            "Save or discard edits in $from first."
        }
        val action = if (to == null) FileAction.Delete(from) else FileAction.Rename(from, to)
        backend.performFileAction(projectId, action)
        val tabs = projectTabs(projectId).mapNotNull { tab ->
            val path = remap(tab.relativePath)
            when {
                path != null -> tab.copy(relativePath = path)
                tab.isDirty -> tab.copy(conflictExternalRevision = "deleted")
                else -> null
            }
        }
        fun active(path: String?): String? = path?.let(::remap) ?: tabs.lastOrNull()?.relativePath
        if (uiState.value.activeProject?.id == projectId) {
            uiState.update { it.copy(openEditorTabs = tabs, activeEditorTabPath = active(it.activeEditorTabPath)) }
        } else {
            inactiveProjectEditors[projectId]?.let { inactiveProjectEditors[projectId] = ProjectEditor(tabs, active(it.activePath)) }
        }
        tabPersistence.savePaths(projectId, tabs.map { it.relativePath })
        tabs.filter { it.isDirty }.forEach { persistEditorDraft(projectId, it) }
    }

    fun renameWorkspaceFile(fromPath: String, toPath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                changeWorkspacePath(proj.id, fromPath, toPath)
                refreshGitAndTree(proj.id)
                postMessage("Renamed to '${toPath.substringAfterLast('/')}'.")
            }.onFailure { postMessage("Rename failed: ${it.message}") }
        }
    }

    fun searchInFiles(query: String, caseSensitive: Boolean) {
        val proj = uiState.value.activeProject ?: return
        searchJob?.cancel()
        if (query.isBlank()) {
            uiState.update { it.copy(searchResults = emptyList(), searchInProgress = false) }
            return
        }
        uiState.update { it.copy(searchInProgress = true) }
        searchJob = scope.launch {
            try {
                val matches = backend.searchInFiles(proj.id, query, caseSensitive)
                uiState.update {
                    if (it.activeProject?.id == proj.id) it.copy(searchResults = matches, searchInProgress = false)
                    else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uiState.update { it.copy(searchInProgress = false) }
                postMessage("Search failed: ${e.message}")
            }
        }
    }

    fun deleteWorkspaceFile(relativePath: String) {
        val proj = uiState.value.activeProject ?: return
        scope.launch {
            runCatching {
                changeWorkspacePath(proj.id, relativePath, null)
                refreshGitAndTree(proj.id)
            }.onFailure { postMessage("Delete failed: ${it.message}") }
        }
    }

    fun refreshOpenTabSymbols() {
        val tabs = uiState.value.openEditorTabs
        if (tabs.isEmpty()) return
        scope.launch(symbolDispatcher) {
            val map = tabs.associate { it.relativePath to it.content }
            val symbols = projectSymbolIndex.indexInMemory(map).map { sym ->
                "${sym.kind.badge} ${sym.name}" to BuildLogLocation(sym.relativePath, sym.line, 1)
            }
            uiState.update { it.copy(projectSymbols = symbols) }
        }
    }

    private fun projectTabs(projectId: String): List<OpenEditorTab> =
        uiState.value.let { state ->
            if (state.activeProject?.id == projectId) state.openEditorTabs
            else inactiveProjectEditors[projectId]?.tabs.orEmpty()
        }

    private suspend fun persistEditorDraft(projectId: String, tab: OpenEditorTab) {
        draftStore.saveDraft(
            EditorDraftRecord(
                id = "${projectId}_${tab.relativePath}",
                projectId = projectId,
                relativePath = tab.relativePath,
                baseRevision = tab.baseRevision,
                draftContent = tab.content,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun writeEditorTab(projectId: String, tab: OpenEditorTab): Boolean {
        val revision = try {
            backend.writeFile(projectId, tab.relativePath, tab.content, tab.baseRevision)
        } catch (conflict: DevKitException.ConflictRevisionException) {
            updateEditorTabs(projectId) { tabs ->
                tabs.map { if (it.relativePath == tab.relativePath) it.copy(conflictExternalRevision = conflict.actualRevision) else it }
            }
            return false
        }
        updateEditorTabs(projectId) { tabs ->
            tabs.map {
                if (it.relativePath == tab.relativePath) {
                    it.copy(
                        baseRevision = revision.revision,
                        isDirty = it.content != tab.content,
                        conflictExternalRevision = null
                    )
                } else it
            }
        }
        val remainingDraft = projectTabs(projectId).firstOrNull { it.relativePath == tab.relativePath && it.isDirty }
        if (remainingDraft != null) persistEditorDraft(projectId, remainingDraft)
        else draftStore.clearDraft(projectId, tab.relativePath)
        return true
    }
}
