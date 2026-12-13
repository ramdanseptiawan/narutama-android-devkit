package id.narutama.devkit.core.filesystem

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.DevKitException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Handles sanitized SAF project ZIP export (excluding keystores, secrets, and build caches
 * by default — prd.md PRJ-06) and SHA-256 verified APK staging for Android Package Installer
 * handoff (prd.md BLD-07; architecture.md §9.4).
 */
class WorkspaceExportAndInstaller(private val context: Context) {

    data class ExportSummary(
        val exportedFileCount: Int,
        val excludedSecretOrCacheCount: Int,
        val totalBytes: Long
    )

    suspend fun exportProjectZipToStream(
        projectRoot: File,
        outputStream: OutputStream,
        includeExcludedSecrets: Boolean = false
    ): ExportSummary = withContext(Dispatchers.IO) {
        var exported = 0
        var excluded = 0
        var bytesWritten = 0L

        ZipOutputStream(outputStream.buffered()).use { zos ->
            projectRoot.walkTopDown().onEnter { directory ->
                !Files.isSymbolicLink(directory.toPath()) &&
                    (directory == projectRoot || (directory.name != ".git" &&
                        (includeExcludedSecrets || directory.name !in setOf(".gradle", "build"))))
            }.forEach { file ->
                if (file == projectRoot || file.isDirectory || Files.isSymbolicLink(file.toPath())) return@forEach
                val relPath = file.relativeTo(projectRoot).invariantSeparatorsPath
                if (!includeExcludedSecrets && SafePathValidator.isExcludedSecretOrKeystorePath(relPath)) {
                    excluded++
                    return@forEach
                }
                zos.putNextEntry(ZipEntry(relPath))
                bytesWritten += file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
                exported++
            }
        }
        ExportSummary(
            exportedFileCount = exported,
            excludedSecretOrCacheCount = excluded,
            totalBytes = bytesWritten
        )
    }

    /**
     * Verifies staged APK SHA-256 against build artifact metadata and creates an explicit
     * user-confirmed system package installer Intent via FileProvider (no silent installs).
     */
    @Suppress("DEPRECATION") // The system installer returns its result to the foreground activity.
    fun buildVerifiedApkInstallIntent(
        stagedApkFile: File,
        artifact: Artifact,
        fileProviderAuthority: String,
        returnResult: Boolean = false
    ): Intent {
        if (!artifact.isDirectlyInstallable) {
            throw DevKitException.SecurityViolationException(
                "Android App Bundles (.aab) are distribution archives and cannot be installed directly on-device."
            )
        }
        val actualHash = Sha256Hasher.sha256Hex(stagedApkFile.readBytes())
        if (!actualHash.equals(artifact.sha256, ignoreCase = true)) {
            stagedApkFile.delete()
            throw DevKitException.SecurityViolationException(
                "Staged APK SHA-256 mismatch! Expected ${artifact.sha256}, found $actualHash. Aborting install."
            )
        }
        val contentUri: Uri = FileProvider.getUriForFile(
            context,
            fileProviderAuthority,
            stagedApkFile
        )
        return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = contentUri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (returnResult) {
                putExtra(Intent.EXTRA_RETURN_RESULT, true)
            } else {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
