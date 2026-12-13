package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.DevKitException
import java.net.URI

data class BuildLogLocation(val relativePath: String, val line: Int, val column: Int)

object BuildLogLocations {
    private val kotlinLocation = Regex("""^[ewi]: (.+?\.(?:kt|kts)):(\d+):(\d+)(?=[:\s]|$)""")
    private val legacyKotlinLocation = Regex("""^[ewi]: (.+?\.(?:kt|kts)):\s*\((\d+),\s*(\d+)\)""")
    private val javaLocation = Regex("""^(.+?\.java):(\d+):\s*(?:error|warning):""")

    fun resolve(message: String, projectRootId: String, projectFiles: Set<String>): BuildLogLocation? {
        val diagnostic = message.trimStart()
        val match = kotlinLocation.find(diagnostic)
            ?: legacyKotlinLocation.find(diagnostic)
            ?: javaLocation.find(diagnostic)
            ?: return null
        val rawPath = match.groupValues[1]
        val path = when {
            rawPath.startsWith("file:///") ->
                runCatching { URI(rawPath.replace(" ", "%20")).path }.getOrNull() ?: return null
            rawPath.startsWith("file:") -> return null
            else -> rawPath
        }
        if (path.split('/').any { it == ".." }) return null
        val workspacePath = if (path.startsWith('/')) {
            val rootSegment = "/$projectRootId/"
            if (projectRootId.isBlank() || !path.contains(rootSegment)) return null
            path.substringAfter(rootSegment)
        } else {
            path
        }
        val relativePath = try {
            SafePathValidator.normalizeRelativePath(workspacePath)
        } catch (_: DevKitException.SecurityViolationException) {
            return null
        }
        if (relativePath !in projectFiles) return null

        val line = match.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val column = if (match.groupValues.size == 4) {
            match.groupValues[3].toIntOrNull()?.takeIf { it > 0 } ?: return null
        } else {
            1
        }
        return BuildLogLocation(relativePath, line, column)
    }
}
