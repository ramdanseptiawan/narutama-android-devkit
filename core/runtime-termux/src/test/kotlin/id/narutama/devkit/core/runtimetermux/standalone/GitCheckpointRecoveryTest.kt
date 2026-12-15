package id.narutama.devkit.core.runtimetermux.standalone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitCheckpointRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    private val checkpoint = "refs/narutama/checkpoints/1760000000000-pre-codex"

    @Test
    fun recoveryBranchPreservesHeadIndexAndWorkingTree() {
        val repo = repository()
        val original = git(repo, "rev-parse", "HEAD").trim()
        git(repo, "update-ref", checkpoint, original)
        File(repo, "tracked").writeText("new commit\n")
        git(repo, "commit", "-am", "Subsequent commit")
        File(repo, "tracked").writeText("staged manual edit\n")
        git(repo, "add", "tracked")
        File(repo, "tracked").writeText("unstaged manual edit\n")
        File(repo, "new.txt").writeText("untracked manual edit\n")
        val head = git(repo, "rev-parse", "HEAD")
        val status = git(repo, "status", "--porcelain=v1")

        val recovery = recover(repo, checkpoint)

        assertEquals(original, git(repo, "rev-parse", "refs/heads/$recovery").trim())
        assertEquals("baseline\n", git(repo, "show", "$recovery:tracked"))
        assertEquals("main", git(repo, "branch", "--show-current").trim())
        assertEquals(head, git(repo, "rev-parse", "HEAD"))
        assertEquals(status, git(repo, "status", "--porcelain=v1"))
        assertEquals("staged manual edit\n", git(repo, "show", ":tracked"))
        assertEquals("unstaged manual edit\n", File(repo, "tracked").readText())
        assertEquals("untracked manual edit\n", File(repo, "new.txt").readText())
        assertEquals(recovery, recover(repo, checkpoint))
    }

    @Test
    fun movedRecoveryBranchAndMissingCheckpointAreNeverOverwritten() {
        val repo = repository()
        git(repo, "update-ref", checkpoint, "HEAD")
        val branch = recover(repo, checkpoint)
        git(repo, "commit", "--allow-empty", "-m", "Other work")
        val otherCommit = git(repo, "rev-parse", "HEAD")
        git(repo, "branch", "-f", branch, "HEAD")

        assertThrows(IllegalStateException::class.java) { recover(repo, checkpoint) }
        assertEquals(otherCommit, git(repo, "rev-parse", "refs/heads/$branch"))
        assertThrows(IllegalStateException::class.java) {
            recover(repo, "refs/narutama/checkpoints/1760000000001-missing")
        }
        assertThrows(IllegalArgumentException::class.java) { recover(repo, "$checkpoint^") }
    }

    private fun recover(repo: File, ref: String) =
        GitCheckpointRecovery.createBranch(ref) { args -> runGit(repo, args) }

    private fun repository(): File = temp.newFolder().apply {
        git(this, "init", "-b", "main")
        git(this, "config", "user.email", "qa@example.invalid")
        git(this, "config", "user.name", "Narutama QA")
        git(this, "config", "commit.gpgsign", "false")
        File(this, "tracked").writeText("baseline\n")
        git(this, "add", "tracked")
        git(this, "commit", "-m", "Initial commit")
    }

    private fun git(repo: File, vararg args: String): String {
        val (code, output, error) = runGit(repo, args.toList())
        check(code == 0) { error }
        return output
    }

    private fun runGit(repo: File, args: List<String>) =
        StandaloneUtils.runCommand(listOf("git") + args, repo, mapOf("GIT_CONFIG_NOSYSTEM" to "1"))
}
