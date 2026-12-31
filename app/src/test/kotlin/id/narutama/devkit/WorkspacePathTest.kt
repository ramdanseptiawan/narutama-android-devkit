package id.narutama.devkit

import id.narutama.devkit.core.model.TrustState
import id.narutama.devkit.feature.workspace.OpenEditorTab
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspacePathTest {
    private val backend = FakeRuntimeBackend()
    private val saved = FakeOpenTabPersistence()
    private val project = testProject()
    private val state = MutableStateFlow(DevKitUiState(
        telemetry = testTelemetry(),
        activeProject = project,
        openEditorTabs = listOf(OpenEditorTab("src/App.kt", "original", "rev"), OpenEditorTab("src2/B.kt", "", "rev")),
        activeEditorTabPath = "src/App.kt"
    ))

    private fun TestScope.controller() =
        WorkspaceEditorController(this, backend, FakeEditorDraftStore(), saved, state, {}, {})

    @Test fun folderRenameAndDeleteUpdateActiveAndPersistedTabs() = runTest {
        val editor = controller()
        editor.renameWorkspaceFile("src/", "main")
        advanceUntilIdle()
        assertEquals("main/App.kt", state.value.activeEditorTabPath)
        assertEquals(listOf("main/App.kt", "src2/B.kt"), saved.readSavedPaths(project.id))
        editor.deleteWorkspaceFile("main")
        advanceUntilIdle()
        assertEquals("src2/B.kt", state.value.activeEditorTabPath)
        assertEquals(listOf("src2/B.kt"), saved.readSavedPaths(project.id))
    }

    @Test fun unsavedChildrenBlockFolderChanges() = runTest {
        val editor = controller()
        editor.editTabContent("src/App.kt", "unsaved")
        editor.deleteWorkspaceFile("./src/")
        editor.renameWorkspaceFile("src", "other")
        advanceUntilIdle()
        assertTrue(backend.performedActions.isEmpty())
        assertEquals("unsaved", state.value.openEditorTabs.first().content)
    }

    @Test fun readOnlyProjectRejectsEdits() = runTest {
        state.value = state.value.copy(activeProject = project.copy(trustState = TrustState.UNTRUSTED_READ_ONLY))
        controller().editTabContent("src/App.kt", "changed")
        advanceUntilIdle()
        assertEquals("original", state.value.openEditorTabs.first().content)
    }
}
