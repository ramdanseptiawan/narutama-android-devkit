package id.narutama.devkit.core.common

data class ParsedDiffHunk(
    val index: Int,
    val headerLine: String,
    val bodyLines: List<String>,
    val standalonePatch: String
)

/**
 * Splits a single-file unified diff into individually applicable hunk patches
 * suitable for `git apply --cached` (Accept Hunk) and `git apply --reverse` (Discard Hunk).
 */
object UnifiedDiffHunkSplitter {
    fun split(unifiedDiff: String): List<ParsedDiffHunk> {
        val lines = unifiedDiff.lines()
        val firstHunkIdx = lines.indexOfFirst { it.startsWith("@@ ") }
        if (firstHunkIdx < 0) return emptyList()

        val fileHeader = lines.subList(0, firstHunkIdx).joinToString("\n")
        val hunks = mutableListOf<ParsedDiffHunk>()
        var currentHeader: String? = null
        var currentBody = mutableListOf<String>()

        fun flush() {
            val hdr = currentHeader ?: return
            val bodyCopy = currentBody.toList()
            val patch = buildString {
                append(fileHeader)
                append('\n')
                append(hdr)
                if (bodyCopy.isNotEmpty()) {
                    append('\n')
                    append(bodyCopy.joinToString("\n"))
                }
                append('\n')
            }
            hunks += ParsedDiffHunk(
                index = hunks.size,
                headerLine = hdr,
                bodyLines = bodyCopy,
                standalonePatch = patch
            )
        }

        for (i in firstHunkIdx until lines.size) {
            val line = lines[i]
            if (line.startsWith("@@ ")) {
                flush()
                currentHeader = line
                currentBody = mutableListOf()
            } else if (currentHeader != null) {
                currentBody += line
            }
        }
        flush()
        return hunks
    }
}
