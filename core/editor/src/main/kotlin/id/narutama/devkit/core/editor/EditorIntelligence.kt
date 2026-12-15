package id.narutama.devkit.core.editor

/**
 * Per-line Git diff classification for the 2.dp editor gutter indicator (prd.md MUX-05).
 */
enum class GutterDiffKind {
    ADDED,
    MODIFIED,
    DELETED
}

/**
 * Parses unified diff patches (`@@ -oldStart,oldCount +newStart,newCount @@`) into a
 * 1-based line-number map for inline gutter diff markers.
 */
object GitDiffGutterParser {
    private val hunkHeaderRegex = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

    fun parseLineMarkers(unifiedPatch: String?): Map<Int, GutterDiffKind> {
        if (unifiedPatch.isNullOrBlank()) return emptyMap()
        val markers = LinkedHashMap<Int, GutterDiffKind>()
        var currentNewLine = 0
        var inHunk = false
        var pendingDeletions = 0

        for (line in unifiedPatch.lineSequence()) {
            val header = hunkHeaderRegex.find(line)
            if (header != null) {
                if (inHunk && pendingDeletions > 0) {
                    markers.putIfAbsent(currentNewLine.coerceAtLeast(1), GutterDiffKind.DELETED)
                }
                currentNewLine = header.groupValues[3].toIntOrNull() ?: 1
                inHunk = true
                pendingDeletions = 0
                continue
            }
            if (!inHunk) continue
            when {
                line.startsWith("+") && !line.startsWith("+++") -> {
                    val kind = if (pendingDeletions > 0) {
                        pendingDeletions--
                        GutterDiffKind.MODIFIED
                    } else {
                        GutterDiffKind.ADDED
                    }
                    markers[currentNewLine] = kind
                    currentNewLine++
                }
                line.startsWith("-") && !line.startsWith("---") -> {
                    pendingDeletions++
                }
                line.startsWith(" ") -> {
                    if (pendingDeletions > 0) {
                        markers.putIfAbsent(currentNewLine.coerceAtLeast(1), GutterDiffKind.DELETED)
                        pendingDeletions = 0
                    }
                    currentNewLine++
                }
                line.startsWith("\\") -> {
                    // "\ No newline at end of file"
                }
                else -> {
                    if (pendingDeletions > 0) {
                        markers.putIfAbsent(currentNewLine.coerceAtLeast(1), GutterDiffKind.DELETED)
                        pendingDeletions = 0
                    }
                    inHunk = false
                }
            }
        }
        if (inHunk && pendingDeletions > 0) {
            markers.putIfAbsent(currentNewLine.coerceAtLeast(1), GutterDiffKind.DELETED)
        }
        return markers
    }
}

data class StickyScopeEntry(
    val kind: String,
    val name: String,
    val line: Int
)

/**
 * Resolves the enclosing declaration scope chain (e.g. `class MainActivity › fun onCreate`)
 * for the topmost visible line in the editor (prd.md MUX-05).
 */
object StickyScopeResolver {
    private val braceDeclRegex = Regex(
        """^\s*(?:(?:public|private|protected|internal|open|abstract|sealed|data|override|suspend|inline|final|static|tailrec|operator|infix)\s+)*(class|interface|object|enum\s+class|fun)\s+([A-Za-z_][A-Za-z0-9_]*)"""
    )
    private val gradleBlockRegex = Regex("""^\s*(plugins|android|dependencies|buildTypes|defaultConfig|compileOptions|kotlin|packaging)\s*\{""")
    private val tomlSectionRegex = Regex("""^\s*\[([^\]]+)\]""")
    private val markdownHeadingRegex = Regex("""^(#{1,4})\s+(.+?)\s*$""")

    fun resolve(text: String, language: EditorLanguage, firstVisibleLine: Int): List<StickyScopeEntry> {
        if (firstVisibleLine <= 1 || text.isEmpty()) return emptyList()
        val lines = text.lines()
        val targetLine = firstVisibleLine.coerceAtMost(lines.size)

        return when (language) {
            EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.GRADLE -> {
                resolveBraceScoped(lines, targetLine, includeGradleBlocks = language == EditorLanguage.GRADLE)
            }
            EditorLanguage.TOML -> {
                var lastSection: StickyScopeEntry? = null
                for (i in 0 until targetLine - 1) {
                    val m = tomlSectionRegex.find(lines[i]) ?: continue
                    lastSection = StickyScopeEntry("section", "[${m.groupValues[1]}]", i + 1)
                }
                listOfNotNull(lastSection)
            }
            EditorLanguage.MARKDOWN -> {
                val stack = ArrayDeque<Pair<Int, StickyScopeEntry>>()
                for (i in 0 until targetLine - 1) {
                    val m = markdownHeadingRegex.find(lines[i]) ?: continue
                    val level = m.groupValues[1].length
                    while (stack.isNotEmpty() && stack.last().first >= level) stack.removeLast()
                    stack.addLast(level to StickyScopeEntry("h$level", m.groupValues[2].trim(), i + 1))
                }
                stack.map { it.second }.takeLast(2)
            }
            else -> emptyList()
        }
    }

    private fun resolveBraceScoped(
        lines: List<String>,
        targetLine: Int,
        includeGradleBlocks: Boolean
    ): List<StickyScopeEntry> {
        data class OpenScope(val entry: StickyScopeEntry, val depthAtOpen: Int)

        val stack = ArrayDeque<OpenScope>()
        var depth = 0
        var pendingDecl: StickyScopeEntry? = null

        for (idx in 0 until targetLine) {
            val lineNum = idx + 1
            val rawLine = lines[idx]
            val line = stripLineComment(rawLine)

            if (lineNum < targetLine) {
                val decl = braceDeclRegex.find(line)?.let {
                    StickyScopeEntry(it.groupValues[1], it.groupValues[2], lineNum)
                } ?: if (includeGradleBlocks) {
                    gradleBlockRegex.find(line)?.let {
                        StickyScopeEntry("block", it.groupValues[1], lineNum)
                    }
                } else null

                if (decl != null) {
                    pendingDecl = decl
                }
            }

            var inString = false
            var escaped = false
            for (ch in line) {
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inString) {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    inString = !inString
                    continue
                }
                if (inString) continue
                when (ch) {
                    '{' -> {
                        depth++
                        val decl = pendingDecl
                        if (decl != null) {
                            stack.addLast(OpenScope(decl, depth))
                            pendingDecl = null
                        }
                    }
                    '}' -> {
                        while (stack.isNotEmpty() && stack.last().depthAtOpen >= depth) {
                            stack.removeLast()
                        }
                        depth = (depth - 1).coerceAtLeast(0)
                    }
                }
            }
        }
        return stack.map { it.entry }.takeLast(3)
    }

    private fun stripLineComment(line: String): String {
        val idx = line.indexOf("//")
        return if (idx >= 0) line.substring(0, idx) else line
    }
}

/**
 * Context-aware mobile quick-symbol bar entries adapted to the active file language (prd.md MUX-07).
 */
object ContextualSymbolBarProvider {
    private val kotlinSymbols = listOf("Tab", "val", "fun", "->", "?.", "?:", "{", "}", "(", ")", ":", "=", "\"", ".", "<", ">")
    private val javaSymbols = listOf("Tab", "final", "void", "{", "}", "(", ")", ";", "=", ".", "\"", "<", ">", "->")
    private val xmlSymbols = listOf("Tab", "<", "/>", "=\"\"", "android:", "@+id/", "@string/", "app:", ">", "\"")
    private val gradleSymbols = listOf("Tab", "implementation(\"\")", "(", ")", "{", "}", "=", "\"", ".", ":")
    private val tomlSymbols = listOf("Tab", "[", "]", "=", "\"", "{", "}", ",", ".")
    private val jsonSymbols = listOf("Tab", "{", "}", "[", "]", "\": \"", ",", "\"", "true", "false")
    private val markdownSymbols = listOf("Tab", "# ", "## ", "- ", "`", "```", "**", "[", "]", "(", ")")
    private val shellSymbols = listOf("Tab", "$", "\"", "|", "&&", "-", "/", "~", "{", "}", ";")
    private val plainSymbols = listOf("Tab", "{", "}", "(", ")", ":", "=", "\"", ".", "-", "/")

    fun symbolsFor(language: EditorLanguage): List<String> = when (language) {
        EditorLanguage.KOTLIN -> kotlinSymbols
        EditorLanguage.JAVA -> javaSymbols
        EditorLanguage.XML -> xmlSymbols
        EditorLanguage.GRADLE -> gradleSymbols
        EditorLanguage.TOML -> tomlSymbols
        EditorLanguage.JSON -> jsonSymbols
        EditorLanguage.MARKDOWN -> markdownSymbols
        EditorLanguage.SHELL -> shellSymbols
        EditorLanguage.PLAIN -> plainSymbols
    }
}
