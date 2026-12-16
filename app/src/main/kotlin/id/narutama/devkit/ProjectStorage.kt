package id.narutama.devkit

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import androidx.core.content.edit
import id.narutama.devkit.core.model.Project
import id.narutama.devkit.core.security.ArchiveSecurityValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal class ProjectStorage(private val context: Context, private val container: DevKitAppContainer) {
    private val folders = context.getSharedPreferences("project_folders", Context.MODE_PRIVATE)
    private val resolver get() = context.contentResolver

    private fun stagingDirectoryFor(projectId: String): File {
        val devkitHome = File(context.filesDir, "embedded-devkit").apply { mkdirs() }.canonicalFile
        val importsRoot = File(devkitHome, "imports").apply { mkdirs() }
        return File(importsRoot, projectId)
    }

    suspend fun importFolder(tree: Uri): Project = withContext(Dispatchers.IO) {
        container.prepareRuntime()
        val writable = try {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            false
        }
        val treeId = DocumentsContract.getTreeDocumentId(tree)
        val sourceDocument = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
        val name = resolver.query(sourceDocument, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "Android project"
        val existing = folders.getString("source:$tree", null)?.let { id ->
            container.runtimeBackend.listProjects().firstOrNull { it.id == id }
        }
        if (existing != null) return@withContext existing
        val projectId = UUID.randomUUID().toString()
        val staging = stagingDirectoryFor(projectId)
        check(staging.mkdirs()) { "Could not stage the selected folder." }
        try {
            copyFolder(tree, treeId, staging, mutableSetOf())
            val project = try {
                container.runtimeBackend.registerImportedFolder(projectId, name)
            } catch (_: IOException) {
                container.runtimeBackend.registerImportedFolder(projectId, name)
            }
            folders.edit {
                putString("source:$tree", project.id)
                if (writable) putString(project.id, tree.toString())
            }
            project
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun importZip(zipUri: Uri): Project = withContext(Dispatchers.IO) {
        container.prepareRuntime()
        val rawName = resolver.query(zipUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "Imported Project"
        val displayName = rawName.removeSuffix(".zip").ifBlank { "Imported Project" }
        val projectId = UUID.randomUUID().toString()
        val staging = stagingDirectoryFor(projectId)
        check(staging.mkdirs()) { "Could not stage the selected ZIP archive." }
        val canonicalStaging = staging.canonicalFile
        try {
            currentCoroutineContext().ensureActive()
            val stream = resolver.openInputStream(zipUri) ?: error("Could not read the selected ZIP file.")
            stream.use { input ->
                ArchiveSecurityValidator.extractValidatedZip(
                    zipInput = input,
                    stagingDir = canonicalStaging,
                    maxEntries = 10_000,
                    maxUncompressedBytes = 256L * 1024L * 1024L
                )
            }
            // If ZIP wrapped everything in a single top-level directory, unwrap it cleanly.
            val topChildren = canonicalStaging.listFiles()?.filterNot { it.name == "__MACOSX" }.orEmpty()
            File(canonicalStaging, "__MACOSX").deleteRecursively()
            if (topChildren.size == 1 && topChildren[0].isDirectory) {
                val inner = topChildren[0]
                inner.listFiles().orEmpty().forEach { child ->
                    val target = File(canonicalStaging, child.name)
                    Files.move(child.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                inner.delete()
            }
            pruneExcludedImportPaths(canonicalStaging)
            try {
                container.runtimeBackend.registerImportedFolder(projectId, displayName)
            } catch (_: IOException) {
                container.runtimeBackend.registerImportedFolder(projectId, displayName)
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun pruneExcludedImportPaths(root: File) {
        root.listFiles().orEmpty().forEach { child ->
            if (child.name in EXCLUDED_IMPORT_NAMES) {
                child.deleteRecursively()
            } else if (child.isDirectory) {
                pruneExcludedImportPaths(child)
            }
        }
    }

    private suspend fun copyFolder(tree: Uri, id: String, target: File, visited: MutableSet<String>) {
        check(visited.add(id)) { "The selected provider returned a folder cycle." }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val entries = resolver.query(
            children,
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE),
            null,
            null,
            null
        )?.use { cursor ->
            buildList<Triple<String, String, String>> {
                while (cursor.moveToNext()) add(Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2)))
            }
        } ?: error("Could not read the selected project folder.")
        for ((childId, name, mime) in entries) {
            currentCoroutineContext().ensureActive()
            if (name in EXCLUDED_IMPORT_NAMES) continue
            require(name.isNotEmpty() && name !in setOf(".", "..") && '/' !in name && '\\' !in name && '\u0000' !in name) {
                "The selected folder contains an invalid file name."
            }
            val file = File(target, name)
            check(!file.exists()) { "The selected folder contains duplicate file names." }
            if (mime == Document.MIME_TYPE_DIR) {
                check(file.mkdir()) { "Could not create an imported folder." }
                copyFolder(tree, childId, file, visited)
            } else {
                val source = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
                val stream = resolver.openInputStream(source) ?: error("Could not read $name.")
                stream.use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        }
        visited.remove(id)
    }

    fun workspaceRoot(project: Project): File {
        val parent = File(context.filesDir, "embedded-devkit/projects").canonicalFile
        val root = File(parent, project.id).canonicalFile
        require(root.parentFile == parent && root.isDirectory) { "Workspace files are unavailable." }
        return root
    }

    suspend fun selectFolder(project: Project, tree: Uri) = withContext(Dispatchers.IO) {
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val staged = File.createTempFile("project-", ".zip", context.cacheDir)
        try {
            staged.outputStream().use { container.exportAndInstaller.exportProjectZipToStream(workspaceRoot(project), it) }
            val name = project.displayName.replace(Regex("[^A-Za-z0-9._-]"), "-").trim('-', '.')
            writeFile(tree, "${name.ifEmpty { "project" }}.zip", "application/zip", staged)
            folders.edit { putString(project.id, tree.toString()) }
        } finally {
            staged.delete()
        }
    }

    suspend fun saveBuildOutputs(result: FinishedBuild) = withContext(Dispatchers.IO) {
        val tree = folders.getString(result.snapshot.projectId, null)?.let(Uri::parse) ?: return@withContext
        val job = result.snapshot.id.value
        for (artifact in result.artifacts.filter { it.jobId == job && it.id in result.snapshot.artifactIds }) {
            val staged = File.createTempFile("artifact-", ".tmp", context.cacheDir)
            try {
                container.runtimeBackend.stageArtifactToLocalFile(artifact.id, staged)
                val digest = MessageDigest.getInstance("SHA-256")
                staged.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var read = input.read(buffer)
                    while (read != -1) {
                        digest.update(buffer, 0, read)
                        read = input.read(buffer)
                    }
                }
                check(digest.digest().joinToString("") { "%02x".format(it) }.equals(artifact.sha256, ignoreCase = true)) {
                    "Build output checksum did not match."
                }
                val mime = if (artifact.isDirectlyInstallable) "application/vnd.android.package-archive" else "application/octet-stream"
                writeFile(tree, artifact.fileName.substringAfterLast('/'), mime, staged)
            } finally {
                staged.delete()
            }
        }
    }

    private fun writeFile(tree: Uri, name: String, mime: String, file: File) {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val document = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: error("Could not create the file in the selected folder.")
        try {
            val output = resolver.openOutputStream(document, "w") ?: error("The selected folder is not writable.")
            output.use { stream -> file.inputStream().use { it.copyTo(stream) } }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, document) }
            throw e
        }
    }

    companion object {
        private val EXCLUDED_IMPORT_NAMES = setOf(".git", ".gradle", "build", "local.properties", "__MACOSX")
    }
}
