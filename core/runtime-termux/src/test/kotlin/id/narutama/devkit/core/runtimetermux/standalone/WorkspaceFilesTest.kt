package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.TrustState
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyExplicitTrustAllowsExecution() {
        for (trust in listOf(null, TrustState.REVOKED, TrustState.UNTRUSTED_READ_ONLY)) {
            assertThrows(DevKitException.UntrustedProjectException::class.java) { requireTrustedProject("p", trust) }
        }
        requireTrustedProject("p", TrustState.TRUSTED_EXECUTION)
    }

    @Test fun createAndRenamePreserveExistingFiles() {
        val files = WorkspaceFiles(temp.root)
        files.applyAction(FileAction.CreateFile("a", "original"))
        files.applyAction(FileAction.CreateFile("b", "second"))
        assertThrows(FileAlreadyExistsException::class.java) { files.applyAction(FileAction.CreateFile("a")) }
        assertThrows(FileAlreadyExistsException::class.java) { files.applyAction(FileAction.Rename("b", "a")) }
        assertEquals("original", files.resolve("a").readText())
        assertEquals("second", files.resolve("b").readText())
    }

    @Test fun saveDetectsChangedAndDeletedSourcesAndCleansTemporaryFiles() {
        val files = WorkspaceFiles(temp.root)
        val target = temp.newFile("source")
        target.writeText("initial")
        val rev = StandaloneUtils.revHex(target)
        files.write("source", "next".toByteArray(), rev, false)
        assertThrows(DevKitException.ConflictRevisionException::class.java) {
            files.write("source", byteArrayOf(), rev, false)
        }
        assertEquals("next", target.readText())
        target.delete()
        assertThrows(DevKitException.ConflictRevisionException::class.java) {
            files.write("source", byteArrayOf(), rev, false)
        }
        assertEquals(0, temp.root.listFiles()!!.size)
    }

    @Test fun searchAndDeleteNeverFollowDirectoryLinks() = runBlocking {
        val root = temp.newFolder("project")
        val folder = root.resolve("folder").apply { mkdir() }
        val other = temp.newFolder("other")
        other.resolve("outside").writeText("secret")
        Files.createSymbolicLink(folder.resolve("link").toPath(), other.toPath())
        val files = WorkspaceFiles(root)
        assertThrows(DevKitException.SecurityViolationException::class.java) { files.resolve("folder/link/outside") }
        assertEquals(0, files.search("secret", true).size)
        files.applyAction(FileAction.Delete("folder"))
        assertFalse(folder.exists())
        assertEquals("secret", other.resolve("outside").readText())
    }

    @Test fun mutationsCannotTargetProjectRoot() {
        val files = WorkspaceFiles(temp.root)
        for (path in listOf("", ".", "  ")) {
            assertThrows(IllegalArgumentException::class.java) { files.applyAction(FileAction.Delete(path)) }
        }
    }

    @Test fun searchBoundsMatchesAndHonorsCase() = runBlocking {
        temp.newFile("source").writeText("Hello\n".repeat(300))
        val files = WorkspaceFiles(temp.root)
        assertEquals(0, files.search("hello", true).size)
        assertEquals(200, files.search("hello", false).size)
    }
}
