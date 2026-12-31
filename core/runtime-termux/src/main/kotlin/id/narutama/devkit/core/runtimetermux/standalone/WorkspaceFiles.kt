package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.deleteTreeWithoutFollowingLinks
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.FileAction
import id.narutama.devkit.core.model.ProjectSearchMatch
import id.narutama.devkit.core.model.TrustState
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun requireTrustedProject(projectId: String, trust: TrustState?) {
    if (trust != TrustState.TRUSTED_EXECUTION) throw DevKitException.UntrustedProjectException(projectId)
}

internal class WorkspaceFiles(private val root: File) {
    init {
        require(!Files.isSymbolicLink(root.toPath())) { "Invalid project directory." }
    }

    fun resolve(path: String): File {
        val relative = SafePathValidator.normalizeRelativePath(path)
        if (relative.isEmpty()) return root
        return relative.split('/').fold(root) { parent, name ->
            val child = File(parent, name)
            if (Files.isSymbolicLink(child.toPath())) {
                throw DevKitException.SecurityViolationException("Workspace links are not supported: $path")
            }
            child
        }
    }

    private fun child(path: String) = resolve(path).also {
        require(it != root) { "Select a file or folder inside the project." }
    }

    fun write(path: String, bytes: ByteArray, expected: String, force: Boolean) {
        val file = child(path)
        file.parentFile!!.mkdirs()
        val temp = File.createTempFile(".narutama-", ".tmp", file.parentFile)
        try {
            temp.outputStream().use { it.write(bytes); it.fd.sync() }
            if (!force && expected.isNotBlank()) {
                val actual = if (file.isFile) StandaloneUtils.revHex(file) else "deleted"
                if (actual != expected) throw DevKitException.ConflictRevisionException(path, expected, actual)
            }
            if (file.canExecute()) check(temp.setExecutable(true))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun applyAction(action: FileAction) {
        when (action) {
            is FileAction.CreateFile -> {
                val file = child(action.relativePath)
                file.parentFile!!.mkdirs()
                Files.write(file.toPath(), action.initialContent.toByteArray(), StandardOpenOption.CREATE_NEW)
            }
            is FileAction.CreateDirectory -> Files.createDirectories(child(action.relativePath).toPath())
            is FileAction.Rename -> {
                val source = child(action.fromRelativePath)
                val target = child(action.toRelativePath)
                target.parentFile!!.mkdirs()
                Files.move(source.toPath(), target.toPath())
            }
            is FileAction.Delete -> deleteTreeWithoutFollowingLinks(child(action.relativePath))
        }
    }

    suspend fun search(query: String, caseSensitive: Boolean): List<ProjectSearchMatch> {
        if (query.isBlank()) return emptyList()
        val matches = mutableListOf<ProjectSearchMatch>()
        val ignored = setOf(".git", ".gradle", "build", ".idea", "node_modules")
        val context = currentCoroutineContext()
        for (file in root.walkTopDown().onEnter {
            context.ensureActive()
            it == root || (it.name !in ignored && !Files.isSymbolicLink(it.toPath()))
        }) {
            context.ensureActive()
            if (Files.isSymbolicLink(file.toPath()) || !file.isFile || file.length() > 512 * 1024) continue
            val relative = file.relativeTo(root).invariantSeparatorsPath
            try {
                file.useLines { lines ->
                    lines.forEachIndexed { index, line ->
                        context.ensureActive()
                        val col = line.indexOf(query, ignoreCase = !caseSensitive)
                        if (col >= 0) {
                            matches += ProjectSearchMatch(relative, index + 1, col + 1, line.trim().take(160))
                            if (matches.size == 200) return matches
                        }
                    }
                }
            } catch (_: IOException) {
                // A file may disappear while scanning a live workspace.
            }
        }
        return matches
    }
}
