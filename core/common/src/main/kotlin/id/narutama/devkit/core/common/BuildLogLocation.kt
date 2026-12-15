package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.DevKitException
import java.net.URI

data class BuildLogLocation(val relativePath: String, val line: Int, val column: Int)

object BuildLogLocations {
    private val kotlinLocation = Regex("""^[ewi]: (.+?\.(?:kt|kts)):(\d+):(\d+)(?=[:\s]|$)""")
    private val legacyKotlinLocation = Regex("""^[ewi]: (.+?\.(?:kt|kts)):\s*\((\d+),\s*(\d+)\)""")
    private val javaLocation = Regex("""^(.+?\.java):(\d+):\s*(?:error|warning):""")
    private val stackTraceLocation = Regex("""\bat\s+([\w.$]+)\(([\w$-]+\.(?:kt|java)):(\d+)\)""")
    private val inlineSourceLocation = Regex("""\b([\w$-]+\.(?:kt|java)):(\d+)\b""")

    fun resolveStackTrace(line: String, projectFiles: Set<String>): BuildLogLocation? {
        if (projectFiles.isEmpty()) return null
        val stackMatch = stackTraceLocation.find(line)
        if (stackMatch != null) {
            val fqMethod = stackMatch.groupValues[1]
            val fileName = stackMatch.groupValues[2]
            val lineNum = stackMatch.groupValues[3].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val packagePath = fqMethod.substringBeforeLast('.', "").substringBeforeLast('.', "").replace('.', '/')
            val preferred = if (packagePath.isNotEmpty()) {
                projectFiles.firstOrNull { it.endsWith("$packagePath/$fileName") }
            } else null
            val resolved = preferred ?: projectFiles.firstOrNull { it == fileName || it.endsWith("/$fileName") }
            if (resolved != null) return BuildLogLocation(resolved, lineNum, 1)
        }
        val inlineMatch = inlineSourceLocation.find(line) ?: return null
        val fileName = inlineMatch.groupValues[1]
        val lineNum = inlineMatch.groupValues[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val resolved = projectFiles.firstOrNull { it == fileName || it.endsWith("/$fileName") } ?: return null
        return BuildLogLocation(resolved, lineNum, 1)
    }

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
