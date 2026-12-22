package id.narutama.devkit

import id.narutama.devkit.core.database.EditorDraftRecord
import id.narutama.devkit.core.model.FileSnapshot
import id.narutama.devkit.core.model.ProjectSearchMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceEditorControllerTest {

    @Test
    fun `opening file restores unsaved draft and flags external conflict`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend().apply {
            files[project.id to "Main.kt"] = FileSnapshot(project.id, "Main.kt", "disk-v2", 7L, "rev-2")
        }
        val drafts = FakeEditorDraftStore().apply {
            drafts[project.id to "Main.kt"] = EditorDraftRecord(
                id = "${project.id}_Main.kt",
                projectId = project.id,
                relativePath = "Main.kt",
                baseRevision = "rev-1",
                draftContent = "unsaved-draft",
                updatedAtEpochMs = 10L
            )
        }
        val persistence = FakeOpenTabPersistence()
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = WorkspaceEditorController(
            scope = this,
            backend = backend,
            draftStore = drafts,
            tabPersistence = persistence,
            uiState = state,
            postMessage = {},
            refreshGitAndTree = {},
            symbolDispatcher = StandardTestDispatcher(testScheduler)
        )

        controller.openFileTab("Main.kt")
        advanceUntilIdle()

        val tab = state.value.openEditorTabs.single()
        assertEquals("unsaved-draft", tab.content)
        assertTrue(tab.isDirty)
        assertEquals("rev-2", tab.conflictExternalRevision)
        assertEquals(listOf("Main.kt"), persistence.readSavedPaths(project.id))
    }

    @Test
    fun `closing dirty tab prompts confirmation and discarding clears draft`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend().apply {
            files[project.id to "App.kt"] = FileSnapshot(project.id, "App.kt", "original", 8L, "rev-1")
        }
        val drafts = FakeEditorDraftStore()
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = WorkspaceEditorController(
            scope = this,
            backend = backend,
            draftStore = drafts,
            tabPersistence = FakeOpenTabPersistence(),
            uiState = state,
            postMessage = {},
            refreshGitAndTree = {},
            symbolDispatcher = StandardTestDispatcher(testScheduler)
        )

        controller.openFileTab("App.kt")
        advanceUntilIdle()
        controller.editTabContent("App.kt", "modified")
        advanceUntilIdle()
        assertTrue(drafts.drafts.containsKey(project.id to "App.kt"))

        controller.closeFileTab("App.kt")
        assertEquals("App.kt", state.value.pendingCloseTabPath)
        assertEquals(1, state.value.openEditorTabs.size)

        controller.confirmCloseFileTab(save = false)
        advanceUntilIdle()

        assertNull(state.value.pendingCloseTabPath)
        assertTrue(state.value.openEditorTabs.isEmpty())
        assertFalse(drafts.drafts.containsKey(project.id to "App.kt"))
    }

    @Test
    fun `flushDirtyTabsForBuild aborts and surfaces message on 412 revision conflict`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend().apply {
            files[project.id to "Build.kt"] = FileSnapshot(project.id, "Build.kt", "v1", 2L, "rev-1")
        }
        val messages = mutableListOf<String>()
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = WorkspaceEditorController(
            scope = this,
            backend = backend,
            draftStore = FakeEditorDraftStore(),
            tabPersistence = FakeOpenTabPersistence(),
            uiState = state,
            postMessage = { messages += it },
            refreshGitAndTree = {},
            symbolDispatcher = StandardTestDispatcher(testScheduler)
        )

        controller.openFileTab("Build.kt")
        advanceUntilIdle()
        controller.editTabContent("Build.kt", "v2-local")
        advanceUntilIdle()

        backend.failWriteWithConflictRevision = "rev-external"
        val flushed = controller.flushDirtyTabsForBuild(project.id)

        assertFalse(flushed)
        assertEquals("rev-external", state.value.openEditorTabs.single().conflictExternalRevision)
        assertTrue(messages.last().contains("Resolve the edit conflict"))
    }

    @Test
    fun `searchInFiles clears results on blank query and populates matches`() = runTest {
        val project = testProject()
        val backend = FakeRuntimeBackend().apply {
            searchResults = listOf(ProjectSearchMatch("Main.kt", 12, 1, "fun main()"))
        }
        val state = MutableStateFlow(DevKitUiState(telemetry = testTelemetry(), activeProject = project))
        val controller = WorkspaceEditorController(
            scope = this,
            backend = backend,
            draftStore = FakeEditorDraftStore(),
            tabPersistence = FakeOpenTabPersistence(),
            uiState = state,
            postMessage = {},
            refreshGitAndTree = {},
            symbolDispatcher = StandardTestDispatcher(testScheduler)
        )

        controller.searchInFiles("main", caseSensitive = false)
        advanceUntilIdle()
        assertEquals(1, state.value.searchResults.size)
        assertFalse(state.value.searchInProgress)

        controller.searchInFiles("   ", caseSensitive = false)
        assertTrue(state.value.searchResults.isEmpty())
    }
}
