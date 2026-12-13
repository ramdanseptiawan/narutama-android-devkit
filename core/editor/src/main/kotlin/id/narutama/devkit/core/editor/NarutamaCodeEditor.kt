package id.narutama.devkit.core.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

enum class EditorLanguage {
    KOTLIN,
    JAVA,
    XML,
    GRADLE,
    JSON,
    MARKDOWN,
    SHELL,
    PLAIN;

    companion object {
        fun fromPath(path: String): EditorLanguage {
            val lower = path.lowercase()
            return when {
                lower.endsWith(".gradle.kts") || lower.endsWith(".gradle") || lower.endsWith(".toml") -> GRADLE
                lower.endsWith(".kt") -> KOTLIN
                lower.endsWith(".java") -> JAVA
                lower.endsWith(".xml") -> XML
                lower.endsWith(".json") -> JSON
                lower.endsWith(".md") -> MARKDOWN
                lower.endsWith(".sh") || lower.endsWith("gradlew") -> SHELL
                else -> PLAIN
            }
        }
    }
}

data class SyntaxPalette(
    val keyword: Color,
    val annotation: Color,
    val stringLiteral: Color,
    val comment: Color,
    val number: Color,
    val typeName: Color
)

/**
 * Multi-language deterministic syntax highlighter for Kotlin, Java, XML, Gradle, JSON,
 * Markdown, and Shell (prd.md PRJ-04).
 */
object CodeSyntaxHighlighter {
    private val kotlinJavaKeywords = Regex(
        """\b(package|import|class|interface|object|fun|val|var|if|else|when|for|while|do|return|private|public|protected|internal|override|suspend|data|sealed|enum|companion|true|false|null|try|catch|finally|throw|is|in|as|by|void|static|final|new|extends|implements|plugins|dependencies|android)\b"""
    )
    private val annotationRegex = Regex("""@[A-Za-z_][A-Za-z0-9_]*""")
    private val typeRegex = Regex("""\b[A-Z][A-Za-z0-9_]*\b""")
    private val numberRegex = Regex("""\b\d+(\.\d+)?[fFL]?\b""")
    private val stringRegex = Regex(""""([^"\\]|\\.)*"""")
    private val lineCommentRegex = Regex("""(//.*$|#.*$)""", RegexOption.MULTILINE)
    private val blockCommentRegex = Regex("""(?s)(/\*.*?\*/|<!--.*?-->)""")
    private val xmlTagRegex = Regex("""</?[A-Za-z0-9_:-]+|/?>""")
    private val mdHeadingRegex = Regex("""^#{1,6}\s+.*$""", RegexOption.MULTILINE)

    fun highlight(text: String, language: EditorLanguage, palette: SyntaxPalette): AnnotatedString {
        if (language == EditorLanguage.PLAIN || text.length > 120_000) {
            return AnnotatedString(text)
        }
        return buildAnnotatedString {
            append(text)

            if (language == EditorLanguage.XML) {
                xmlTagRegex.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
                }
            } else if (language == EditorLanguage.MARKDOWN) {
                mdHeadingRegex.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Bold), m.range.first, m.range.last + 1)
                }
            } else {
                typeRegex.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = palette.typeName), m.range.first, m.range.last + 1)
                }
                kotlinJavaKeywords.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
                }
                annotationRegex.findAll(text).forEach { m ->
                    addStyle(SpanStyle(color = palette.annotation), m.range.first, m.range.last + 1)
                }
            }

            numberRegex.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = palette.number), m.range.first, m.range.last + 1)
            }
            stringRegex.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = palette.stringLiteral), m.range.first, m.range.last + 1)
            }
            lineCommentRegex.findAll(text).forEach { m ->
                if (language != EditorLanguage.MARKDOWN || !m.value.startsWith("#")) {
                    addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
                }
            }
            blockCommentRegex.findAll(text).forEach { m ->
                addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
            }
        }
    }
}

/**
 * Bounded Undo/Redo text history stack for mobile code editing (prd.md PRJ-04).
 */
class EditorUndoRedoController(initialText: String) {
    private val undoStack = ArrayDeque<String>().apply { addLast(initialText) }
    private val redoStack = ArrayDeque<String>()

    val canUndo: Boolean get() = undoStack.size > 1
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun recordEdit(newText: String) {
        if (undoStack.lastOrNull() == newText) return
        undoStack.addLast(newText)
        if (undoStack.size > 80) undoStack.removeFirst()
        redoStack.clear()
    }

    fun undo(): String? {
        if (!canUndo) return null
        val current = undoStack.removeLast()
        redoStack.addLast(current)
        return undoStack.last()
    }

    fun redo(): String? {
        if (!canRedo) return null
        val next = redoStack.removeLast()
        undoStack.addLast(next)
        return next
    }
}

private val MobileCodingSymbols = listOf("Tab", "{", "}", "(", ")", ":", "=", "->", "\"", ".", "<", ">", ";")

@Composable
fun NarutamaCodeEditor(
    relativePath: String,
    content: String,
    isDirty: Boolean,
    isReadOnly: Boolean,
    conflictExternalRevision: String?,
    fontSizeSp: Int = 13,
    tabSpaces: Int = 4,
    wordWrap: Boolean = false,
    onContentChange: (String) -> Unit,
    onSaveClick: () -> Unit,
    onReloadFromDisk: () -> Unit,
    onForceOverwrite: () -> Unit,
    modifier: Modifier = Modifier,
    jumpToLine: Int? = null,
    jumpToColumn: Int = 1,
    onJumpHandled: () -> Unit = {}
) {
    val forge = LocalForgeColors.current
    val language = remember(relativePath) { EditorLanguage.fromPath(relativePath) }
    val history = remember(relativePath) { EditorUndoRedoController(content) }

    var tfValue by remember(relativePath) {
        mutableStateOf(TextFieldValue(text = content, selection = TextRange(0)))
    }
    var sourceHighlight by remember(relativePath) { mutableStateOf<TextRange?>(null) }
    // Sync external reloads (when content changes outside user typing)
    if (tfValue.text != content && !isDirty) {
        tfValue = TextFieldValue(text = content, selection = TextRange(0))
        sourceHighlight = null
    }

    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }

    val palette = SyntaxPalette(
        keyword = forge.cyanFocus,
        annotation = forge.amberWarning,
        stringLiteral = forge.emeraldVerified,
        comment = forge.mutedText,
        number = forge.violetGit,
        typeName = Color(0xFF7DD3FC)
    )

    val sourceHighlightColor = forge.coralError.copy(alpha = 0.25f)
    val visualTransformation = remember(language, palette, sourceHighlight, sourceHighlightColor) {
        VisualTransformation { annotated ->
            val syntax = CodeSyntaxHighlighter.highlight(annotated.text, language, palette)
            val range = sourceHighlight
            val highlighted = if (range != null && range.end <= annotated.length) {
                buildAnnotatedString {
                    append(syntax)
                    addStyle(SpanStyle(background = sourceHighlightColor), range.start, range.end)
                }
            } else {
                syntax
            }
            TransformedText(highlighted, OffsetMapping.Identity)
        }
    }

    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    val lineCount = remember(tfValue.text) { tfValue.text.count { it == '\n' } + 1 }
    var textLayout by remember(relativePath) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(relativePath, jumpToLine, jumpToColumn) {
        if (jumpToLine == null) return@LaunchedEffect
        val text = tfValue.text
        val layout = snapshotFlow { textLayout }
            .filterNotNull()
            .first { it.layoutInput.text.text == text }
        // A file may have changed since the build. Keep the cursor inside its current bounds.
        val line = jumpToLine.coerceIn(1, lineCount)
        var lineStart = 0
        repeat(line - 1) { lineStart = text.indexOf('\n', lineStart) + 1 }
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val offset = lineStart + (jumpToColumn - 1).coerceIn(0, lineEnd - lineStart)
        val cursor = layout.getCursorRect(offset)
        sourceHighlight = TextRange(lineStart, lineEnd)
        tfValue = tfValue.copy(selection = TextRange(offset), composition = null)
        verticalScroll.scrollTo(cursor.top.toInt().coerceIn(0, verticalScroll.maxValue))
        if (!wordWrap) {
            val viewportEnd = horizontalScroll.value + horizontalScroll.viewportSize
            if (cursor.left < horizontalScroll.value || cursor.right > viewportEnd) {
                horizontalScroll.scrollTo(cursor.left.toInt().coerceIn(0, horizontalScroll.maxValue))
            }
        }
        onJumpHandled()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(forge.canvasBg)
    ) {
        // Editor Header Toolbar
        Surface(
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.hairlineBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val fileBaseName = relativePath.substringAfterLast('/')
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isDirty) "● $fileBaseName" else fileBaseName,
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = NarutamaMonoFont),
                        color = if (isDirty) forge.amberWarning else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = "• ${language.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.mutedText,
                        maxLines = 1
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            history.undo()?.let { prev ->
                                sourceHighlight = null
                                tfValue = TextFieldValue(prev, TextRange(prev.length.coerceAtMost(tfValue.selection.start)))
                                onContentChange(prev)
                            }
                        },
                        enabled = !isReadOnly && history.canUndo
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Undo edit")
                    }
                    IconButton(
                        onClick = {
                            history.redo()?.let { next ->
                                sourceHighlight = null
                                tfValue = TextFieldValue(next, TextRange(next.length.coerceAtMost(tfValue.selection.start)))
                                onContentChange(next)
                            }
                        },
                        enabled = !isReadOnly && history.canRedo
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Redo edit")
                    }
                    IconButton(onClick = { showSearchBar = !showSearchBar }) {
                        Icon(Icons.Default.Search, contentDescription = "Find and replace in file")
                    }
                    FilledTonalButton(
                        onClick = onSaveClick,
                        enabled = isDirty && !isReadOnly,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save")
                    }
                }
            }
        }

        // 412 External Modification Conflict Banner (prd.md PRJ-05; architecture.md §8)
        if (conflictExternalRevision != null) {
            Surface(
                color = forge.amberBg,
                border = BorderStroke(1.dp, forge.amberWarning),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = forge.amberWarning)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "External Edit Detected (HTTP 412 Revision $conflictExternalRevision)",
                            style = MaterialTheme.typography.labelLarge,
                            color = forge.amberWarning
                        )
                        Text(
                            text = "An AI agent or shell modified this file on disk. Unsaved draft was preserved safely.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    OutlinedButton(onClick = onReloadFromDisk) {
                        Text("Reload Disk")
                    }
                    Button(
                        onClick = onForceOverwrite,
                        colors = ButtonDefaults.buttonColors(containerColor = forge.amberWarning, contentColor = Color.Black)
                    ) {
                        Text("Overwrite")
                    }
                }
            }
        }

        // Find & Replace Bar (PRJ-07)
        if (showSearchBar) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Find") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = replaceQuery,
                        onValueChange = { replaceQuery = it },
                        label = { Text("Replace") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        enabled = searchQuery.isNotEmpty() && !isReadOnly,
                        onClick = {
                            if (searchQuery.isNotEmpty() && tfValue.text.contains(searchQuery)) {
                                val updated = tfValue.text.replace(searchQuery, replaceQuery)
                                history.recordEdit(updated)
                                sourceHighlight = null
                                tfValue = TextFieldValue(updated, TextRange(0))
                                onContentChange(updated)
                            }
                        }
                    ) {
                        Text("Replace All")
                    }
                }
            }
        }

        // Main Code Area with Synchronized Line Number Gutter
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val codeLineHeight = (fontSizeSp + 7).sp
            Column(
                modifier = Modifier
                    .width(50.dp)
                    .fillMaxHeight()
                    .background(forge.codeGutterBg)
                    .verticalScroll(verticalScroll)
                    .padding(vertical = 12.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.End
            ) {
                val numbersText = remember(lineCount) {
                    (1..lineCount).joinToString("\n")
                }
                Text(
                    text = numbersText,
                    style = TextStyle(
                        fontFamily = NarutamaMonoFont,
                        fontSize = fontSizeSp.sp,
                        lineHeight = codeLineHeight,
                        color = forge.mutedText,
                        textAlign = TextAlign.End
                    )
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(forge.hairlineBorder)
            )

            val editorScrollMod = if (wordWrap) {
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(verticalScroll)
                    .padding(12.dp)
            } else {
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(verticalScroll)
                    .horizontalScroll(horizontalScroll)
                    .padding(12.dp)
            }

            BasicTextField(
                value = tfValue,
                onTextLayout = { textLayout = it },
                onValueChange = { newVal ->
                    if (!isReadOnly) {
                        if (newVal.text != tfValue.text) sourceHighlight = null
                        tfValue = newVal
                        history.recordEdit(newVal.text)
                        onContentChange(newVal.text)
                    }
                },
                readOnly = isReadOnly,
                textStyle = TextStyle(
                    fontFamily = NarutamaMonoFont,
                    fontSize = fontSizeSp.sp,
                    lineHeight = codeLineHeight,
                    color = MaterialTheme.colorScheme.onBackground
                ),
                cursorBrush = SolidColor(forge.cyanFocus),
                visualTransformation = visualTransformation,
                modifier = editorScrollMod
            )
        }

        // Mobile Quick-Symbol Accessory Strip
        if (!isReadOnly) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(MobileCodingSymbols) { sym ->
                        Surface(
                            onClick = {
                                val insert = if (sym == "Tab") " ".repeat(tabSpaces) else sym
                                val sel = tfValue.selection
                                val start = minOf(sel.start, sel.end).coerceIn(0, tfValue.text.length)
                                val end = maxOf(sel.start, sel.end).coerceIn(0, tfValue.text.length)
                                val updated = tfValue.text.replaceRange(start, end, insert)
                                val newCursor = start + insert.length
                                history.recordEdit(updated)
                                sourceHighlight = null
                                tfValue = TextFieldValue(updated, TextRange(newCursor))
                                onContentChange(updated)
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = forge.elevatedCardBg,
                            border = BorderStroke(1.dp, forge.hairlineBorder)
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = sym,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
