package id.narutama.devkit.core.runtimetermux.standalone

internal object GitCheckpointRecovery {
    private val checkpointRef = Regex("refs/narutama/checkpoints/(\\d+-[a-z0-9-]+)")

    fun createBranch(refName: String, runGit: (List<String>) -> Triple<Int, String, String>): String {
        val match = requireNotNull(checkpointRef.matchEntire(refName)) { "Invalid checkpoint ref." }
        val (resolveCode, output, resolveError) = runGit(listOf("rev-parse", "--verify", "$refName^{commit}"))
        check(resolveCode == 0) { resolveError.trim().ifBlank { "Checkpoint not found." } }
        val commit = output.trim()
        val branch = "narutama-recovery-${match.groupValues[1]}"

        val (createCode, _, createError) = runGit(listOf("branch", "--no-track", branch, commit))
        if (createCode != 0) {
            val (existingCode, existingCommit, _) = runGit(listOf("rev-parse", "--verify", "refs/heads/$branch"))
            check(existingCode == 0 && existingCommit.trim() == commit) {
                createError.trim().ifBlank { "Could not create the recovery branch." }
            }
        }
        return branch
    }
}
