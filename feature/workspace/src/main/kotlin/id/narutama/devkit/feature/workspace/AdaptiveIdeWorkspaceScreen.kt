package id.narutama.devkit.feature.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.designsystem.AdjustableHorizontalSplitPane
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.TrustBadge
import id.narutama.devkit.core.editor.NarutamaCodeEditor
import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildTask
import id.narutama.devkit.core.model.FileEntry
import id.narutama.devkit.core.model.GitBranchesInfo
import id.narutama.devkit.core.model.GitCommitSummary
import id.narutama.devkit.core.model.GitDiff
import id.narutama.devkit.core.model.GitStatus
import id.narutama.devkit.core.model.JobEvent
import id.narutama.devkit.core.model.JobId
import id.narutama.devkit.core.model.JobSnapshot
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.model.ProjectBuildModel
import id.narutama.devkit.core.model.ProjectSearchMatch
import id.narutama.devkit.core.model.RunTarget
import id.narutama.devkit.core.model.QueuedBuild
import id.narutama.devkit.core.model.TerminalId
import id.narutama.devkit.core.model.TerminalSession
import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.feature.build.BuildCenterPanel
import id.narutama.devkit.feature.git.GitChangesPanel
import id.narutama.devkit.feature.terminal.TerminalCenterPanel

data class OpenEditorTab(
    val relativePath: String,
    val content: String,
    val baseRevision: String,
    val isDirty: Boolean = false,
    val isReadOnly: Boolean = false,
    val conflictExternalRevision: String? = null
)

enum class WorkspacePhoneTab(val title: String) {
    FILES("Files"),
    EDITOR("Editor"),
    TERMINAL("AI / PTY"),
    BUILD("Build"),
    GIT("Git Diff")
}

enum class WorkspaceRightDockMode(val title: String) {
    TERMINAL("AI / PTY"),
    BUILD("Build"),
    GIT("Git Diff")
}

/**
 * Adaptive Unified IDE Workspace (prd.md §7.2; architecture.md §14):
 * - Phone Portrait (<720.dp): Focused tab switcher (Files / Editor / AI PTY / Build / Git Diff)
 * - Tablet / Foldable / Samsung DeX (>=720.dp): Collapsible File Tree + Multi-Tab Code Editor
 *   + Resizable Side Dock (AI PTY / Build Console / Git Diff) + Hardware Keyboard Shortcuts!
 */
@Composable
fun AdaptiveIdeWorkspaceScreen(
    project: Project?,
    allFilesFlat: List<FileEntry>,
    openTabs: List<OpenEditorTab>,
    activeTabPath: String?,
    editorFontSizeSp: Int,
    editorTabSpaces: Int,
    editorWordWrap: Boolean,
    terminalSessions: List<TerminalSession>,
    activeTerminalId: TerminalId?,
    terminalLines: List<AnnotatedString>,
    terminalTranscript: String,
    terminalFontSizeSp: Int,
    showTerminalAccessoryBar: Boolean,
    openAiAgentAvailable: Boolean,
    activeJob: JobSnapshot?,
    buildProjectName: String?,
    buildModel: ProjectBuildModel?,
    runTarget: RunTarget?,
    queuedBuilds: List<QueuedBuild>,
    jobEvents: List<JobEvent>,
    artifacts: List<Artifact>,
    maxHeapMiB: Int,
    workers: Int,
    buildOfflineMode: Boolean = false,
    onToggleBuildOfflineMode: (Boolean) -> Unit = {},
    aiFixIterationsUsed: Int,
    gitStatus: GitStatus?,
    gitDiff: GitDiff?,
    gitBranches: GitBranchesInfo? = null,
    gitCommits: List<GitCommitSummary> = emptyList(),
    searchResults: List<ProjectSearchMatch> = emptyList(),
    searchInProgress: Boolean = false,
    logcatLines: List<String> = emptyList(),
    requestedTab: WorkspacePhoneTab? = null,
    onRequestedTabConsumed: () -> Unit = {},
    onGoToProjects: () -> Unit = {},
    onOpenFile: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onEditTabContent: (String, String) -> Unit,
    onSaveActiveFile: () -> Unit,
    onReloadConflictFromDisk: (String) -> Unit,
    onReviewDiskConflict: (String) -> Unit,
    onCreateNewFile: (String) -> Unit,
    onCreateNewFolder: (String) -> Unit = {},
    onRenameFile: (String, String) -> Unit = { _, _ -> },
    onDeleteFile: (String) -> Unit,
    onSearchInFiles: (String, Boolean) -> Unit = { _, _ -> },
    onGrantProjectTrust: () -> Unit,
    onRunBuildTask: (BuildTask, Boolean) -> Unit,
    onRunCustomGradleTask: (String, Boolean) -> Unit = { _, _ -> },
    onRunDebug: () -> Unit,
    onSelectRunTarget: (RunTarget) -> Unit,
    onCancelBuildJob: (JobId) -> Unit,
    onRemoveQueuedBuild: (String) -> Unit,
    onSendRedactedDiagnosticToAi: (JobId, TerminalId, String) -> Unit,
    onStartAiForDiagnostic: () -> Unit = {},
    onInstallArtifactApk: (Artifact) -> Unit,
    onExportArtifactSaf: (Artifact) -> Unit,
    onRefreshLogcat: () -> Unit = {},
    onClearLogcat: () -> Unit = {},
    onSelectTerminalSession: (TerminalId) -> Unit,
    onStartAgentSession: (AgentId) -> Unit,
    onStopTerminalSession: (TerminalId) -> Unit,
    onSendTerminalBytes: (ByteArray) -> Unit,
    onResizeTerminalGrid: (Int, Int) -> Unit,
    onCopiedTerminalTranscript: () -> Unit = {},
    onRefreshGit: () -> Unit,
    onStageAllGit: () -> Unit,
    onStageFileGit: (String) -> Unit = {},
    onUnstageFileGit: (String) -> Unit = {},
    onDiscardFileGit: (String) -> Unit = {},
    onCommitGit: (String) -> Unit,
    onCheckoutBranchGit: (String, Boolean) -> Unit = { _, _ -> },
    onPullGit: () -> Unit = {},
    onPushGit: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var phoneTab by remember { mutableStateOf(WorkspacePhoneTab.EDITOR) }
    var rightDockMode by remember { mutableStateOf(WorkspaceRightDockMode.TERMINAL) }
    var showFileTreeOnWide by remember { mutableStateOf(true) }
    var showQuickOpenDialog by remember { mutableStateOf(false) }
    var showSearchInFilesDialog by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var pendingSourceJump by remember(project?.id) { mutableStateOf<BuildLogLocation?>(null) }
    val buildPanelState = rememberSaveableStateHolder()

    LaunchedEffect(requestedTab) {
        val target = requestedTab ?: return@LaunchedEffect
        phoneTab = target
        when (target) {
            WorkspacePhoneTab.TERMINAL -> rightDockMode = WorkspaceRightDockMode.TERMINAL
            WorkspacePhoneTab.BUILD -> rightDockMode = WorkspaceRightDockMode.BUILD
            WorkspacePhoneTab.GIT -> rightDockMode = WorkspaceRightDockMode.GIT
            else -> Unit
        }
        onRequestedTabConsumed()
    }

    if (project == null) {
        Box(modifier = modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("No Active Workspace", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Open an existing Android project or create a new template from Projects to start coding.",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Button(onClick = onGoToProjects) {
                    Text("Go to Projects")
                }
            }
        }
        return
    }

    val files = remember(allFilesFlat) { allFilesFlat.filterNot { it.isDirectory } }
    val openWorkspaceFile: (String) -> Unit = { path ->
        pendingSourceJump = null
        onOpenFile(path)
    }
    if (showQuickOpenDialog) {
        QuickOpenFileDialog(
            files = files,
            onDismiss = { showQuickOpenDialog = false },
            onSelectFile = { path ->
                openWorkspaceFile(path)
                phoneTab = WorkspacePhoneTab.EDITOR
                showQuickOpenDialog = false
            }
        )
    }

    if (showSearchInFilesDialog) {
        SearchInFilesDialog(
            results = searchResults,
            inProgress = searchInProgress,
            onSearch = onSearchInFiles,
            onDismiss = { showSearchInFilesDialog = false },
            onSelectMatch = { match ->
                focusManager.clearFocus()
                keyboardController?.hide()
                pendingSourceJump = BuildLogLocation(match.relativePath, match.line, match.column)
                onOpenFile(match.relativePath)
                phoneTab = WorkspacePhoneTab.EDITOR
                showSearchInFilesDialog = false
            }
        )
    }

    if (showNewFolderDialog) {
        NewFolderDialog(
            defaultPrefix = "app/src/main/kotlin/${project.packageName.replace('.', '/')}/",
            onDismiss = { showNewFolderDialog = false },
            onCreate = { relPath ->
                onCreateNewFolder(relPath)
                showNewFolderDialog = false
            }
        )
    }

    val projectPaths = remember(files) { files.mapTo(mutableSetOf()) { it.relativePath } }
    val buildPanel: @Composable (Modifier) -> Unit = { panelModifier ->
        buildPanelState.SaveableStateProvider("build") {
            BuildCenterPanel(
                activeProject = project,
                buildModel = buildModel,
                runTarget = runTarget,
                activeJob = activeJob,
                buildProjectName = buildProjectName,
                queuedBuilds = queuedBuilds,
                jobEvents = jobEvents,
                artifacts = artifacts,
                diagnosticTerminal = terminalSessions.firstOrNull {
                    it.id == activeTerminalId && it.projectId == project.id && it.agentId != AgentId.SHELL
                },
                maxHeapMiB = maxHeapMiB,
                workers = workers,
                offlineMode = buildOfflineMode,
                onToggleOfflineMode = onToggleBuildOfflineMode,
                aiFixIterationsUsed = aiFixIterationsUsed,
                onRunTask = onRunBuildTask,
                onRunCustomTask = onRunCustomGradleTask,
                onSelectRunTarget = onSelectRunTarget,
                onCancelJob = onCancelBuildJob,
                onRemoveQueuedBuild = onRemoveQueuedBuild,
                onSendRedactedDiagnosticToAi = { job, session, message ->
                    onSendRedactedDiagnosticToAi(job, session, message)
                    rightDockMode = WorkspaceRightDockMode.TERMINAL
                    phoneTab = WorkspacePhoneTab.TERMINAL
                },
                onStartAiForDiagnostic = {
                    onStartAiForDiagnostic()
                    rightDockMode = WorkspaceRightDockMode.TERMINAL
                    phoneTab = WorkspacePhoneTab.TERMINAL
                },
                onInstallArtifactApk = onInstallArtifactApk,
                onExportArtifactSaf = onExportArtifactSaf,
                logcatLines = logcatLines,
                onRefreshLogcat = onRefreshLogcat,
                onClearLogcat = onClearLogcat,
                projectFiles = projectPaths,
                onOpenSource = { location ->
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    pendingSourceJump = location
                    onOpenFile(location.relativePath)
                    phoneTab = WorkspacePhoneTab.EDITOR
                },
                modifier = panelModifier
            )
        }
    }

    if (showNewFileDialog) {
        NewFileDialog(
            defaultPrefix = "app/src/main/kotlin/${project.packageName.replace('.', '/')}/",
            onDismiss = { showNewFileDialog = false },
            onCreate = { relPath ->
                onCreateNewFile(relPath)
                phoneTab = WorkspacePhoneTab.EDITOR
                showNewFileDialog = false
            }
        )
    }

    // Physical Keyboard & Samsung DeX Shortcuts: Ctrl+S, Ctrl+P, Ctrl+Shift+F, Ctrl+Shift+B, Ctrl+`
    // Respects terminal input when the Terminal tab is active on compact screens.
    val shortcutModifier = modifier
        .fillMaxSize()
        .onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.isCtrlPressed) {
                when {
                    ev.key == Key.Grave -> {
                        rightDockMode = WorkspaceRightDockMode.TERMINAL
                        phoneTab = WorkspacePhoneTab.TERMINAL
                        true
                    }
                    ev.isShiftPressed && ev.key == Key.B -> {
                        onRunBuildTask(BuildTask.ASSEMBLE_DEBUG, buildOfflineMode)
                        rightDockMode = WorkspaceRightDockMode.BUILD
                        phoneTab = WorkspacePhoneTab.BUILD
                        true
                    }
                    ev.isShiftPressed && ev.key == Key.F -> {
                        showSearchInFilesDialog = true
                        true
                    }
                    phoneTab == WorkspacePhoneTab.TERMINAL -> false
                    ev.key == Key.S -> {
                        onSaveActiveFile()
                        true
                    }
                    ev.key == Key.P -> {
                        showQuickOpenDialog = true
                        true
                    }
                    else -> false
                }
            } else false
        }

    Column(modifier = shortcutModifier.background(forge.canvasBg)) {
        // Top Unified IDE Header Bar
        Surface(
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(
                        onClick = {
                            showFileTreeOnWide = !showFileTreeOnWide
                            phoneTab = if (phoneTab == WorkspacePhoneTab.FILES) WorkspacePhoneTab.EDITOR else WorkspacePhoneTab.FILES
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = "Toggle project file tree")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = project.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${project.profileId} • ${gitStatus?.changes?.size ?: 0} diffs • ${project.trustState.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (project.trustState == TrustState.TRUSTED_EXECUTION) forge.emeraldVerified else forge.amberWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (project.trustState != TrustState.TRUSTED_EXECUTION) {
                        FilledTonalButton(
                            onClick = onGrantProjectTrust,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Trust Repo")
                        }
                    }
                    IconButton(onClick = { showSearchInFilesDialog = true }) {
                        Icon(Icons.Default.FindInPage, contentDescription = "Search in Files (Ctrl+Shift+F)")
                    }
                    IconButton(onClick = { showQuickOpenDialog = true }) {
                        Icon(Icons.Default.Search, contentDescription = "Quick Open File (Ctrl+P)")
                    }
                    Button(
                        onClick = {
                            onRunDebug()
                            rightDockMode = WorkspaceRightDockMode.BUILD
                            phoneTab = WorkspacePhoneTab.BUILD
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Run Debug")
                    }
                }
            }
        }

        val activeTab = openTabs.firstOrNull { it.relativePath == activeTabPath } ?: openTabs.firstOrNull()
        val sourceJump = pendingSourceJump?.takeIf { it.relativePath == activeTabPath }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val isWideScreen = maxWidth >= 720.dp

            if (isWideScreen) {
                // TABLET / FOLDABLE / SAMSUNG DeX MULTI-PANE LAYOUT
                Row(modifier = Modifier.fillMaxSize()) {
                    if (showFileTreeOnWide) {
                        WorkspaceFileTreePane(
                            files = allFilesFlat,
                            selectedPath = activeTab?.relativePath,
                            onSelectFile = openWorkspaceFile,
                            onNewFileClick = { showNewFileDialog = true },
                            onNewFolderClick = { showNewFolderDialog = true },
                            onRenameFile = onRenameFile,
                            onDeleteFile = onDeleteFile,
                            onRefreshTree = onRefreshGit,
                            modifier = Modifier
                                .width(245.dp)
                                .fillMaxHeight()
                        )
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(forge.hairlineBorder)
                        )
                    }

                    AdjustableHorizontalSplitPane(
                        initialLeftWeight = 0.55f,
                        leftPane = {
                            EditorTabsAndSurface(
                                openTabs = openTabs,
                                activeTab = activeTab,
                                fontSizeSp = editorFontSizeSp,
                                tabSpaces = editorTabSpaces,
                                wordWrap = editorWordWrap,
                                isProjectReadOnly = project.trustState == TrustState.REVOKED,
                                onSelectTab = openWorkspaceFile,
                                onCloseTab = onCloseTab,
                                onContentChange = { path, text -> onEditTabContent(path, text) },
                                onSaveClick = onSaveActiveFile,
                                onReloadFromDisk = { path -> onReloadConflictFromDisk(path) },
                                onReviewDisk = { path -> onReviewDiskConflict(path) },
                                sourceJump = sourceJump,
                                onSourceJumpHandled = { pendingSourceJump = null }
                            )
                        },
                        rightPane = {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Surface(
                                    color = forge.panelBg,
                                    border = BorderStroke(1.dp, forge.hairlineBorder)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        WorkspaceRightDockMode.entries.forEach { mode ->
                                            val label = when (mode) {
                                                WorkspaceRightDockMode.GIT -> "Git Diff (${gitStatus?.changes?.size ?: 0})"
                                                WorkspaceRightDockMode.TERMINAL -> "AI / PTY (${terminalSessions.size})"
                                                WorkspaceRightDockMode.BUILD -> "Build"
                                            }
                                            FilterChip(
                                                selected = rightDockMode == mode,
                                                onClick = { rightDockMode = mode },
                                                label = { Text(label) }
                                            )
                                        }
                                    }
                                }

                                when (rightDockMode) {
                                    WorkspaceRightDockMode.TERMINAL -> TerminalCenterPanel(
                                        sessions = terminalSessions,
                                        activeSessionId = activeTerminalId,
                                        renderedLines = terminalLines,
                                        plainTranscript = terminalTranscript,
                                        fontSizeSp = terminalFontSizeSp,
                                        showAccessoryBar = showTerminalAccessoryBar,
                                        openAiAgentAvailable = openAiAgentAvailable,
                                        onSelectSession = onSelectTerminalSession,
                                        onStartAgentSession = onStartAgentSession,
                                        onStopActiveSession = onStopTerminalSession,
                                        onSendBytes = onSendTerminalBytes,
                                        onResizeGrid = onResizeTerminalGrid,
                                        onCopiedTranscript = onCopiedTerminalTranscript,
                                        modifier = Modifier.weight(1f)
                                    )
                                    WorkspaceRightDockMode.BUILD -> buildPanel(Modifier.weight(1f))
                                    WorkspaceRightDockMode.GIT -> GitChangesPanel(
                                        gitStatus = gitStatus,
                                        gitDiff = gitDiff,
                                        gitBranches = gitBranches,
                                        gitCommits = gitCommits,
                                        onRefreshGit = onRefreshGit,
                                        onStageAll = onStageAllGit,
                                        onStageFile = onStageFileGit,
                                        onUnstageFile = onUnstageFileGit,
                                        onDiscardFile = onDiscardFileGit,
                                        onCommitChanges = onCommitGit,
                                        onCheckoutBranch = onCheckoutBranchGit,
                                        onPullGit = onPullGit,
                                        onPushGit = onPushGit,
                                        onOpenFileInEditor = openWorkspaceFile,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    )
                }
            } else {
                // COMPACT PHONE PORTRAIT LAYOUT
                Column(modifier = Modifier.fillMaxSize()) {
                    SecondaryScrollableTabRow(
                        selectedTabIndex = phoneTab.ordinal,
                        edgePadding = 8.dp,
                        containerColor = forge.panelBg
                    ) {
                        WorkspacePhoneTab.entries.forEach { tab ->
                            val badgeTitle = when (tab) {
                                WorkspacePhoneTab.GIT -> "Git (${gitStatus?.changes?.size ?: 0})"
                                WorkspacePhoneTab.TERMINAL -> "AI / PTY (${terminalSessions.size})"
                                else -> tab.title
                            }
                            Tab(
                                selected = phoneTab == tab,
                                onClick = { phoneTab = tab },
                                text = { Text(badgeTitle) },
                                icon = {
                                    val ic = when (tab) {
                                        WorkspacePhoneTab.FILES -> Icons.Default.Folder
                                        WorkspacePhoneTab.EDITOR -> Icons.Default.Code
                                        WorkspacePhoneTab.TERMINAL -> Icons.Default.Terminal
                                        WorkspacePhoneTab.BUILD -> Icons.Default.Build
                                        WorkspacePhoneTab.GIT -> Icons.Default.Difference
                                    }
                                    Icon(ic, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (phoneTab) {
                            WorkspacePhoneTab.FILES -> WorkspaceFileTreePane(
                                files = allFilesFlat,
                                selectedPath = activeTab?.relativePath,
                                onSelectFile = { path ->
                                    openWorkspaceFile(path)
                                    phoneTab = WorkspacePhoneTab.EDITOR
                                },
                                onNewFileClick = { showNewFileDialog = true },
                                onNewFolderClick = { showNewFolderDialog = true },
                                onRenameFile = onRenameFile,
                                onDeleteFile = onDeleteFile,
                                onRefreshTree = onRefreshGit,
                                modifier = Modifier.fillMaxSize()
                            )
                            WorkspacePhoneTab.EDITOR -> EditorTabsAndSurface(
                                openTabs = openTabs,
                                activeTab = activeTab,
                                fontSizeSp = editorFontSizeSp,
                                tabSpaces = editorTabSpaces,
                                wordWrap = editorWordWrap,
                                isProjectReadOnly = project.trustState == TrustState.REVOKED,
                                onSelectTab = openWorkspaceFile,
                                onCloseTab = onCloseTab,
                                onContentChange = onEditTabContent,
                                onSaveClick = onSaveActiveFile,
                                onReloadFromDisk = onReloadConflictFromDisk,
                                onReviewDisk = onReviewDiskConflict,
                                sourceJump = sourceJump,
                                onSourceJumpHandled = { pendingSourceJump = null }
                            )
                            WorkspacePhoneTab.TERMINAL -> TerminalCenterPanel(
                                sessions = terminalSessions,
                                activeSessionId = activeTerminalId,
                                renderedLines = terminalLines,
                                plainTranscript = terminalTranscript,
                                fontSizeSp = terminalFontSizeSp,
                                showAccessoryBar = showTerminalAccessoryBar,
                                openAiAgentAvailable = openAiAgentAvailable,
                                onSelectSession = onSelectTerminalSession,
                                onStartAgentSession = onStartAgentSession,
                                onStopActiveSession = onStopTerminalSession,
                                onSendBytes = onSendTerminalBytes,
                                onResizeGrid = onResizeTerminalGrid,
                                onCopiedTranscript = onCopiedTerminalTranscript,
                                modifier = Modifier.fillMaxSize()
                            )
                            WorkspacePhoneTab.BUILD -> buildPanel(Modifier.fillMaxSize())
                            WorkspacePhoneTab.GIT -> GitChangesPanel(
                                gitStatus = gitStatus,
                                gitDiff = gitDiff,
                                gitBranches = gitBranches,
                                gitCommits = gitCommits,
                                onRefreshGit = onRefreshGit,
                                onStageAll = onStageAllGit,
                                onStageFile = onStageFileGit,
                                onUnstageFile = onUnstageFileGit,
                                onDiscardFile = onDiscardFileGit,
                                onCommitChanges = onCommitGit,
                                onCheckoutBranch = onCheckoutBranchGit,
                                onPullGit = onPullGit,
                                onPushGit = onPushGit,
                                onOpenFileInEditor = { path ->
                                    openWorkspaceFile(path)
                                    phoneTab = WorkspacePhoneTab.EDITOR
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkspaceFileTreePane(
    files: List<FileEntry>,
    selectedPath: String?,
    onSelectFile: (String) -> Unit,
    onNewFileClick: () -> Unit,
    onNewFolderClick: () -> Unit,
    onRenameFile: (String, String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onRefreshTree: () -> Unit,
    modifier: Modifier = Modifier
) {
    val forge = LocalForgeColors.current
    var collapsedDirs by remember { mutableStateOf(setOf<String>()) }
    var deleteConfirmTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameInput by remember { mutableStateOf("") }

    deleteConfirmTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirmTarget = null },
            title = { Text("Delete '${target.name}'?") },
            text = {
                Text(
                    if (target.isDirectory) "This will permanently delete folder '${target.relativePath}' and all files inside it."
                    else "This will permanently delete '${target.relativePath}' from the workspace."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = forge.coralError),
                    onClick = {
                        onDeleteFile(target.relativePath)
                        deleteConfirmTarget = null
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { deleteConfirmTarget = null }) { Text("Cancel") }
            }
        )
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename '${target.name}'") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    label = { Text("New relative path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = renameInput.isNotBlank() && renameInput.trim() != target.relativePath,
                    onClick = {
                        onRenameFile(target.relativePath, renameInput.trim())
                        renameTarget = null
                    }
                ) { Text("Rename") }
            },
            dismissButton = {
                OutlinedButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    val visibleEntries = remember(files, collapsedDirs) {
        if (collapsedDirs.isEmpty()) files
        else files.filter { entry ->
            collapsedDirs.none { dir -> entry.relativePath.startsWith("$dir/") }
        }
    }

    Column(
        modifier = modifier
            .background(forge.panelBg)
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("PROJECT FILES", style = MaterialTheme.typography.labelMedium, color = forge.mutedText)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                IconButton(onClick = onNewFileClick, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "Create new file", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onNewFolderClick, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = "Create new folder", modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onRefreshTree, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh file tree", modifier = Modifier.size(16.dp))
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(visibleEntries, key = { it.relativePath }) { entry ->
                val depth = entry.relativePath.count { it == '/' }
                val isSelected = entry.relativePath == selectedPath
                val isCollapsed = entry.isDirectory && entry.relativePath in collapsedDirs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (isSelected) forge.cyanBg else androidx.compose.ui.graphics.Color.Transparent,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable {
                            if (entry.isDirectory) {
                                collapsedDirs = if (isCollapsed) collapsedDirs - entry.relativePath else collapsedDirs + entry.relativePath
                            } else {
                                onSelectFile(entry.relativePath)
                            }
                        }
                        .padding(start = (depth * 10 + 6).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (entry.isDirectory) {
                        Icon(
                            imageVector = if (isCollapsed) Icons.Default.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                            contentDescription = if (isCollapsed) "Expand ${entry.name}" else "Collapse ${entry.name}",
                            tint = forge.mutedText,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Icon(
                        imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.isDirectory) forge.amberWarning else forge.cyanFocus,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                        color = if (isSelected) forge.cyanFocus else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            renameInput = entry.relativePath
                            renameTarget = entry
                        },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Rename ${entry.name}",
                            tint = forge.mutedText,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    IconButton(
                        onClick = { deleteConfirmTarget = entry },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "Delete ${entry.name}",
                            tint = forge.mutedText,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorTabsAndSurface(
    openTabs: List<OpenEditorTab>,
    activeTab: OpenEditorTab?,
    fontSizeSp: Int,
    tabSpaces: Int,
    wordWrap: Boolean,
    isProjectReadOnly: Boolean,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onContentChange: (String, String) -> Unit,
    onSaveClick: () -> Unit,
    onReloadFromDisk: (String) -> Unit,
    onReviewDisk: (String) -> Unit,
    sourceJump: BuildLogLocation?,
    onSourceJumpHandled: () -> Unit
) {
    val forge = LocalForgeColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        if (openTabs.isNotEmpty()) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(openTabs, key = { it.relativePath }) { tab ->
                        val isActive = tab.relativePath == activeTab?.relativePath
                        val shortName = tab.relativePath.substringAfterLast('/')
                        Surface(
                            onClick = { onSelectTab(tab.relativePath) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isActive) forge.cyanBg else forge.elevatedCardBg,
                            border = BorderStroke(1.dp, if (isActive) forge.cyanFocus else forge.hairlineBorder)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (tab.isDirty) "● $shortName" else shortName,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = if (tab.isDirty) forge.amberWarning
                                    else if (isActive) forge.cyanFocus
                                    else MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Close $shortName",
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { onCloseTab(tab.relativePath) },
                                    tint = forge.mutedText
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activeTab == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Open a file from the Project Tree or press Ctrl+P.", color = forge.mutedText)
            }
        } else {
            NarutamaCodeEditor(
                relativePath = activeTab.relativePath,
                content = activeTab.content,
                isDirty = activeTab.isDirty,
                isReadOnly = activeTab.isReadOnly || isProjectReadOnly,
                conflictExternalRevision = activeTab.conflictExternalRevision,
                fontSizeSp = fontSizeSp,
                tabSpaces = tabSpaces,
                wordWrap = wordWrap,
                onContentChange = { next -> onContentChange(activeTab.relativePath, next) },
                onSaveClick = onSaveClick,
                onReloadFromDisk = { onReloadFromDisk(activeTab.relativePath) },
                onReviewDisk = { onReviewDisk(activeTab.relativePath) },
                jumpToLine = sourceJump?.line,
                jumpToColumn = sourceJump?.column ?: 1,
                onJumpHandled = onSourceJumpHandled,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun QuickOpenFileDialog(
    files: List<FileEntry>,
    onDismiss: () -> Unit,
    onSelectFile: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val filtered = remember(files, query) {
        val term = query.trim()
        if (term.isEmpty()) files
        else files.filter { it.relativePath.contains(term, ignoreCase = true) }
            .sortedBy {
                when {
                    it.name.equals(term, ignoreCase = true) -> 0
                    it.name.startsWith(term, ignoreCase = true) -> 1
                    it.name.contains(term, ignoreCase = true) -> 2
                    else -> 3
                }
            }
    }
    val openFirstMatch: () -> Unit = { filtered.firstOrNull()?.let { onSelectFile(it.relativePath) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick Open File (Ctrl+P)") },
        text = {
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        listState.requestScrollToItem(0)
                    },
                    label = { Text("Filename or path") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { openFirstMatch() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                )
                if (filtered.isEmpty()) {
                    Text(if (files.isEmpty()) "No project files available." else "No matching files.")
                } else {
                    LazyColumn(state = listState, modifier = Modifier.height(240.dp)) {
                        items(filtered, key = { it.relativePath }) { entry ->
                            val directory = entry.relativePath.substringBeforeLast('/', "")
                            ListItem(
                                headlineContent = { Text(entry.name) },
                                supportingContent = if (directory.isEmpty()) null else {
                                    { Text(directory, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                                },
                                modifier = Modifier.clickable { onSelectFile(entry.relativePath) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = filtered.isNotEmpty(), onClick = openFirstMatch) { Text("Open first match") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun NewFileDialog(
    defaultPrefix: String,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var relativePath by remember { mutableStateOf("${defaultPrefix}NewComponent.kt") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Workspace File") },
        text = {
            OutlinedTextField(
                value = relativePath,
                onValueChange = { relativePath = it },
                label = { Text("Relative Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = relativePath.isNotBlank(),
                onClick = { onCreate(relativePath.trim()) }
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun NewFolderDialog(
    defaultPrefix: String,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var relativePath by remember { mutableStateOf("${defaultPrefix}ui") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Workspace Folder") },
        text = {
            OutlinedTextField(
                value = relativePath,
                onValueChange = { relativePath = it },
                label = { Text("Relative Folder Path") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = relativePath.isNotBlank(),
                onClick = { onCreate(relativePath.trim()) }
            ) { Text("Create") }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun SearchInFilesDialog(
    results: List<ProjectSearchMatch>,
    inProgress: Boolean,
    onSearch: (query: String, caseSensitive: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onSelectMatch: (ProjectSearchMatch) -> Unit
) {
    val forge = LocalForgeColors.current
    var query by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Search in Files") },
        text = {
            LaunchedEffect(Unit) { focusRequester.requestFocus() }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Text to find across project") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch(query, caseSensitive) }),
                        modifier = Modifier.weight(1f).focusRequester(focusRequester)
                    )
                    FilterChip(
                        selected = caseSensitive,
                        onClick = { caseSensitive = !caseSensitive },
                        label = { Text("Aa") }
                    )
                }
                if (inProgress) {
                    Text("Searching project files…", style = MaterialTheme.typography.bodySmall, color = forge.cyanFocus)
                } else if (results.isEmpty()) {
                    Text(
                        if (query.isBlank()) "Enter text and tap Search." else "No matches found.",
                        style = MaterialTheme.typography.bodySmall,
                        color = forge.mutedText
                    )
                } else {
                    Text("${results.size} match(es)", style = MaterialTheme.typography.labelSmall, color = forge.mutedText)
                    LazyColumn(modifier = Modifier.height(240.dp)) {
                        items(results) { match ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        "${match.relativePath}:${match.line}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                        color = forge.cyanFocus
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        match.preview,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.clickable { onSelectMatch(match) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = query.isNotBlank() && !inProgress, onClick = { onSearch(query, caseSensitive) }) {
                Text("Search")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
