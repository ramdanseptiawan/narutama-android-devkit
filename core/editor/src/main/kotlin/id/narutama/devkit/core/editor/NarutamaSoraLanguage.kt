package id.narutama.devkit.core.editor

import android.os.Bundle
import androidx.compose.ui.graphics.toArgb
import id.narutama.devkit.core.designsystem.ForgeSemanticColors
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.analysis.SimpleAnalyzeManager
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.format.Formatter
import io.github.rosemoe.sora.lang.smartEnter.NewlineHandler
import io.github.rosemoe.sora.lang.styling.CodeBlock
import io.github.rosemoe.sora.lang.styling.MappedSpans
import io.github.rosemoe.sora.lang.styling.SpanFactory
import io.github.rosemoe.sora.lang.styling.Styles
import io.github.rosemoe.sora.lang.styling.TextStyle
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.SymbolPairMatch
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * Creates a Sora [EditorColorScheme] mapped directly to Narutama Obsidian Forge v3 tokens.
 */
internal fun createNarutamaSoraColorScheme(
    forge: ForgeSemanticColors,
    onBackgroundArgb: Int
): EditorColorScheme = EditorColorScheme().apply {
    val bg = forge.canvasBg.toArgb()
    val gutterBg = forge.codeGutterBg.toArgb()
    val hairline = forge.hairlineBorder.toArgb()
    val muted = forge.mutedText.toArgb()
    val cyan = forge.cyanFocus.toArgb()
    val cyanBg = forge.cyanBg.toArgb()
    val amber = forge.amberWarning.toArgb()
    val emerald = forge.emeraldVerified.toArgb()
    val violet = forge.violetGit.toArgb()
    val codeType = forge.codeType.toArgb()

    setColor(EditorColorScheme.WHOLE_BACKGROUND, bg)
    setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, gutterBg)
    setColor(EditorColorScheme.LINE_NUMBER_PANEL, gutterBg)
    setColor(EditorColorScheme.LINE_DIVIDER, hairline)
    setColor(EditorColorScheme.LINE_NUMBER, muted)
    setColor(EditorColorScheme.LINE_NUMBER_CURRENT, cyan)
    setColor(EditorColorScheme.CURRENT_LINE, cyanBg)
    setColor(EditorColorScheme.SELECTION_INSERT, cyan)
    setColor(EditorColorScheme.SELECTION_HANDLE, cyan)
    setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, forge.cyanFocus.copy(alpha = 0.28f).toArgb())
    setColor(EditorColorScheme.MATCHED_TEXT_BACKGROUND, forge.amberWarning.copy(alpha = 0.30f).toArgb())
    setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BACKGROUND, forge.cyanFocus.copy(alpha = 0.22f).toArgb())
    setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_UNDERLINE, cyan)
    setColor(EditorColorScheme.BLOCK_LINE, hairline)
    setColor(EditorColorScheme.BLOCK_LINE_CURRENT, cyan)
    setColor(EditorColorScheme.TEXT_NORMAL, onBackgroundArgb)
    setColor(EditorColorScheme.KEYWORD, cyan)
    setColor(EditorColorScheme.ANNOTATION, amber)
    setColor(EditorColorScheme.LITERAL, emerald)
    setColor(EditorColorScheme.COMMENT, muted)
    setColor(EditorColorScheme.OPERATOR, violet)
    setColor(EditorColorScheme.IDENTIFIER_NAME, codeType)
    setColor(EditorColorScheme.FUNCTION_NAME, onBackgroundArgb)
    setColor(EditorColorScheme.HTML_TAG, cyan)
    setColor(EditorColorScheme.ATTRIBUTE_NAME, amber)
    setColor(EditorColorScheme.ATTRIBUTE_VALUE, emerald)
}

/**
 * Fast off-UI-thread incremental line analyzer + brace folding + bracket matching + smart auto-indent
 * for Sora Editor across Kotlin, Java, XML, Gradle KTS, TOML, JSON, Markdown, and Shell (prd.md IDE-01b).
 */
internal class NarutamaSoraLanguage(
    private val language: EditorLanguage,
    private val tabSpaces: Int
) : Language {

    private val analyzer = NarutamaAnalyzeManager(language)
    private val symbolPairs = SymbolPairMatch.DefaultSymbolPairs()

    override fun getAnalyzeManager(): AnalyzeManager = analyzer

    override fun getInterruptionLevel(): Int = Language.INTERRUPTION_LEVEL_STRONG

    override fun requireAutoComplete(
        content: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraArguments: Bundle
    ) {
        // Tier 1 symbol completion will plug in here in v2.0 (Task 5.1)
    }

    override fun getIndentAdvance(content: ContentReference, line: Int, column: Int): Int {
        val text = content.getLine(line).toString().take(column).trimEnd()
        return when {
            text.endsWith("{") || text.endsWith("(") || text.endsWith("[") -> tabSpaces
            language == EditorLanguage.XML && text.endsWith(">") && !text.endsWith("/>") && !text.startsWith("</") -> tabSpaces
            else -> 0
        }
    }

    override fun useTab(): Boolean = false

    override fun getFormatter(): Formatter = EmptyLanguage.EmptyFormatter.INSTANCE

    override fun getSymbolPairs(): SymbolPairMatch = symbolPairs

    override fun getNewlineHandlers(): Array<NewlineHandler> = emptyArray()

    override fun destroy() {
        analyzer.destroy()
    }
}

private class NarutamaAnalyzeManager(
    private val language: EditorLanguage
) : SimpleAnalyzeManager<Unit>() {

    override fun analyze(content: StringBuilder, delegate: Delegate<Unit>): Styles {
        val styles = Styles()
        val spans = MappedSpans.Builder()
        val text = content.toString()
        val lines = text.split('\n')

        val normalStyle = TextStyle.makeStyle(EditorColorScheme.TEXT_NORMAL)
        val keywordStyle = TextStyle.makeStyle(EditorColorScheme.KEYWORD, 0, true, false, false)
        val annotationStyle = TextStyle.makeStyle(EditorColorScheme.ANNOTATION)
        val stringStyle = TextStyle.makeStyle(EditorColorScheme.LITERAL)
        val commentStyle = TextStyle.makeStyle(EditorColorScheme.COMMENT, 0, false, true, false)
        val numberStyle = TextStyle.makeStyle(EditorColorScheme.OPERATOR)
        val typeStyle = TextStyle.makeStyle(EditorColorScheme.IDENTIFIER_NAME)

        val braceStack = ArrayDeque<Pair<Int, Int>>()
        var inBlockComment = false

        for (lineIdx in lines.indices) {
            if (delegate.isCancelled) break
            val line = lines[lineIdx]
            if (line.isEmpty() || language == EditorLanguage.PLAIN) {
                spans.addNormalIfNull()
                spans.determine(lineIdx)
                continue
            }

            // Track folding code blocks for brace-delimited languages
            if (language == EditorLanguage.KOTLIN || language == EditorLanguage.JAVA ||
                language == EditorLanguage.GRADLE || language == EditorLanguage.JSON
            ) {
                var inStr = false
                var esc = false
                for (c in line.indices) {
                    val ch = line[c]
                    if (esc) {
                        esc = false
                        continue
                    }
                    if (ch == '\\' && inStr) {
                        esc = true
                        continue
                    }
                    if (ch == '"') {
                        inStr = !inStr
                        continue
                    }
                    if (inStr) continue
                    if (ch == '{') {
                        braceStack.addLast(lineIdx to c)
                    } else if (ch == '}' && braceStack.isNotEmpty()) {
                        val (startLine, startCol) = braceStack.removeLast()
                        if (lineIdx > startLine) {
                            val block = CodeBlock().apply {
                                this.startLine = startLine
                                this.startColumn = startCol
                                this.endLine = lineIdx
                                this.endColumn = c
                            }
                            styles.addCodeBlock(block)
                        }
                    }
                }
            }

            // Per-line token style array (O(lineLength) — fast even on 10,000+ line files)
            val lineStyles = LongArray(line.length) { normalStyle }
            if (inBlockComment) {
                val closeIdx = line.indexOf(if (language == EditorLanguage.XML) "-->" else "*/")
                if (closeIdx < 0) {
                    lineStyles.fill(commentStyle)
                    emitLineSpans(spans, lineIdx, lineStyles)
                    continue
                } else {
                    val endLen = if (language == EditorLanguage.XML) 3 else 2
                    for (i in 0 until (closeIdx + endLen).coerceAtMost(line.length)) {
                        lineStyles[i] = commentStyle
                    }
                    inBlockComment = false
                }
            }

            when (language) {
                EditorLanguage.XML -> {
                    XML_TAG_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, keywordStyle) }
                    XML_ATTR_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, annotationStyle) }
                    STRING_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, stringStyle) }
                    val openComment = line.indexOf("<!--")
                    if (openComment >= 0) {
                        val closeComment = line.indexOf("-->", openComment + 4)
                        if (closeComment >= 0) {
                            fillStyle(lineStyles, openComment..(closeComment + 2), commentStyle)
                        } else {
                            fillStyle(lineStyles, openComment until line.length, commentStyle)
                            inBlockComment = true
                        }
                    }
                }
                EditorLanguage.MARKDOWN -> {
                    if (MD_HEADING_REGEX.containsMatchIn(line)) {
                        lineStyles.fill(keywordStyle)
                    } else {
                        MD_CODE_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, stringStyle) }
                    }
                }
                EditorLanguage.TOML -> {
                    TOML_SECTION_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, keywordStyle) }
                    TOML_KEY_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, annotationStyle) }
                    NUMBER_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, numberStyle) }
                    STRING_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, stringStyle) }
                    val hash = findUnquotedComment(line, "#")
                    if (hash >= 0) fillStyle(lineStyles, hash until line.length, commentStyle)
                }
                EditorLanguage.JSON -> {
                    JSON_KEY_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, annotationStyle) }
                    JSON_BOOL_NULL_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, keywordStyle) }
                    NUMBER_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, numberStyle) }
                    STRING_REGEX.findAll(line).forEach { m ->
                        if (lineStyles[m.range.first] == normalStyle) {
                            fillStyle(lineStyles, m.range, stringStyle)
                        }
                    }
                }
                EditorLanguage.SHELL -> {
                    SHELL_KEYWORD_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, keywordStyle) }
                    SHELL_VAR_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, annotationStyle) }
                    STRING_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, stringStyle) }
                    val hash = findUnquotedComment(line, "#")
                    if (hash >= 0) fillStyle(lineStyles, hash until line.length, commentStyle)
                }
                else -> {
                    // Kotlin, Java, Gradle KTS
                    TYPE_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, typeStyle) }
                    KOTLIN_JAVA_KEYWORD_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, keywordStyle) }
                    ANNOTATION_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, annotationStyle) }
                    NUMBER_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, numberStyle) }
                    STRING_REGEX.findAll(line).forEach { fillStyle(lineStyles, it.range, stringStyle) }
                    val slashSlash = findUnquotedComment(line, "//")
                    if (slashSlash >= 0) fillStyle(lineStyles, slashSlash until line.length, commentStyle)
                    val blockStart = findUnquotedComment(line, "/*")
                    if (blockStart >= 0 && (slashSlash < 0 || blockStart < slashSlash)) {
                        val blockEnd = line.indexOf("*/", blockStart + 2)
                        if (blockEnd >= 0) {
                            fillStyle(lineStyles, blockStart..(blockEnd + 1), commentStyle)
                        } else {
                            fillStyle(lineStyles, blockStart until line.length, commentStyle)
                            inBlockComment = true
                        }
                    }
                }
            }

            emitLineSpans(spans, lineIdx, lineStyles)
        }

        styles.spans = spans.build()
        return styles
    }

    private fun emitLineSpans(spans: MappedSpans.Builder, lineIdx: Int, lineStyles: LongArray) {
        if (lineStyles.isEmpty()) {
            spans.addNormalIfNull()
            spans.determine(lineIdx)
            return
        }
        var runStart = 0
        var runStyle = lineStyles[0]
        spans.add(lineIdx, SpanFactory.obtain(0, runStyle))
        for (col in 1 until lineStyles.size) {
            val st = lineStyles[col]
            if (st != runStyle) {
                runStart = col
                runStyle = st
                spans.add(lineIdx, SpanFactory.obtain(runStart, runStyle))
            }
        }
        spans.determine(lineIdx)
    }

    private fun fillStyle(arr: LongArray, range: IntRange, style: Long) {
        val start = range.first.coerceIn(0, arr.lastIndex)
        val end = range.last.coerceIn(start, arr.lastIndex)
        for (i in start..end) arr[i] = style
    }

    private fun findUnquotedComment(line: String, marker: String): Int {
        var inQuotes = false
        var escaped = false
        var i = 0
        while (i <= line.length - marker.length) {
            val ch = line[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && inQuotes) {
                escaped = true
                i++
                continue
            }
            if (ch == '"') {
                inQuotes = !inQuotes
                i++
                continue
            }
            if (!inQuotes && line.regionMatches(i, marker, 0, marker.length)) {
                return i
            }
            i++
        }
        return -1
    }

    companion object {
        private val KOTLIN_JAVA_KEYWORD_REGEX = Regex(
            """\b(package|import|class|interface|object|fun|val|var|if|else|when|for|while|do|return|private|public|protected|internal|override|suspend|data|sealed|enum|companion|true|false|null|try|catch|finally|throw|is|in|as|by|void|static|final|new|extends|implements|plugins|dependencies|android|implementation|api|testImplementation)\b"""
        )
        private val ANNOTATION_REGEX = Regex("""@[A-Za-z_][A-Za-z0-9_]*""")
        private val TYPE_REGEX = Regex("""\b[A-Z][A-Za-z0-9_]*\b""")
        private val NUMBER_REGEX = Regex("""\b\d+(\.\d+)?[fFL]?\b""")
        private val STRING_REGEX = Regex(""""([^"\\]|\\.)*"""")
        private val XML_TAG_REGEX = Regex("""</?[A-Za-z0-9_:-]+|/?>""")
        private val XML_ATTR_REGEX = Regex("""\b[A-Za-z0-9_:-]+(?==)""")
        private val MD_HEADING_REGEX = Regex("""^#{1,6}\s+.*$""")
        private val MD_CODE_REGEX = Regex("""`[^`]+`""")
        private val TOML_SECTION_REGEX = Regex("""^\s*\[[^\]]+\]""")
        private val TOML_KEY_REGEX = Regex("""^\s*[A-Za-z0-9_.-]+(?=\s*=)""")
        private val JSON_KEY_REGEX = Regex(""""([^"\\]|\\.)*"(?=\s*:)""")
        private val JSON_BOOL_NULL_REGEX = Regex("""\b(true|false|null)\b""")
        private val SHELL_KEYWORD_REGEX = Regex("""\b(if|then|else|elif|fi|for|in|do|done|while|case|esac|function|export|local|return|exit|set|echo)\b""")
        private val SHELL_VAR_REGEX = Regex("""\$\{?[A-Za-z_][A-Za-z0-9_]*\}?""")
    }
}
