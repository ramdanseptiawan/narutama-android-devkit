package id.narutama.devkit.core.editor

import android.graphics.Typeface
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.narutama.devkit.core.designsystem.ForgeHapticType
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.LocalHapticsEnabled
import id.narutama.devkit.core.designsystem.NarutamaHaptics
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.designsystem.R as DesignR
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.PublishSearchResultEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import kotlin.math.ceil
import kotlin.math.floor

enum class EditorLanguage {
    KOTLIN,
    JAVA,
    XML,
    GRADLE,
    TOML,
    JSON,
    MARKDOWN,
    SHELL,
    PLAIN;

    companion object {
        fun fromPath(path: String): EditorLanguage {
            val lower = path.lowercase()
            return when {
                lower.endsWith(".toml") -> TOML
                lower.endsWith(".gradle.kts") || lower.endsWith(".gradle") -> GRADLE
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
 * Multi-language deterministic syntax highlighter retained for lightweight Compose previews
 * and unit tests (prd.md PRJ-04). Primary editing uses Sora's incremental Canvas analyzer.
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
 * Bounded Undo/Redo text history stack retained for compatibility.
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

@Composable
fun NarutamaCodeEditor(
    relativePath: String,
    content: String,
    isDirty: Boolean,
    isReadOnly: Boolean,
    conflictExternalRevision: String?,
    modifier: Modifier = Modifier,
    fontSizeSp: Int = 13,
    tabSpaces: Int = 4,
    wordWrap: Boolean = false,
    onContentChange: (String) -> Unit,
    onSaveClick: () -> Unit,
    onReloadFromDisk: () -> Unit,
    onReviewDisk: () -> Unit,
    jumpToLine: Int? = null,
    jumpToColumn: Int = 1,
    onJumpHandled: () -> Unit = {},
    gitDiffPatch: String? = null
) {
    val forge = LocalForgeColors.current
    val resources = LocalResources.current
    val view = LocalView.current
    val hapticsEnabled = LocalHapticsEnabled.current
    val onBackgroundArgb = MaterialTheme.colorScheme.onBackground.toArgb()

    val language = remember(relativePath) { EditorLanguage.fromPath(relativePath) }
    val contextualSymbols = remember(language) { ContextualSymbolBarProvider.symbolsFor(language) }
    val gutterDiffMarkers = remember(gitDiffPatch) { GitDiffGutterParser.parseLineMarkers(gitDiffPatch) }

    val monoTypeface = remember(resources) {
        runCatching { resources.getFont(DesignR.font.jetbrains_mono_regular) }.getOrNull()
            ?: Typeface.MONOSPACE
    }
    val colorScheme = remember(forge, onBackgroundArgb) {
        createNarutamaSoraColorScheme(forge, onBackgroundArgb)
    }

    var editorRef by remember { mutableStateOf<CodeEditor?>(null) }
    var currentText by remember(relativePath) { mutableStateOf(content) }
    var canUndo by remember(relativePath) { mutableStateOf(false) }
    var canRedo by remember(relativePath) { mutableStateOf(false) }
    var lineCount by remember(relativePath) { mutableIntStateOf(content.count { it == '\n' } + 1) }

    // Scroll telemetry for Sticky Scope Header & Git Diff Gutter overlay (MUX-05)
    var firstVisibleLine by remember(relativePath) { mutableIntStateOf(1) }
    var editorOffsetY by remember(relativePath) { mutableIntStateOf(0) }
    var editorRowHeight by remember(relativePath) { mutableIntStateOf(48) }

    // Find & Replace state
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var replaceQuery by remember { mutableStateOf("") }
    var searchCaseSensitive by remember { mutableStateOf(false) }
    var searchMatchCount by remember { mutableIntStateOf(0) }
    var searchMatchIndex by remember { mutableIntStateOf(0) }

    var showGoToLineDialog by remember { mutableStateOf(false) }
    var goToLineInput by remember { mutableStateOf("") }
    var outlineMenuOpen by remember { mutableStateOf(false) }
    var requestedLineJump by remember(relativePath) { mutableStateOf<Int?>(null) }

    val outlineSymbols = remember(currentText, language) {
        extractOutlineSymbols(currentText, language)
    }
    val stickyScope = remember(currentText, language, firstVisibleLine) {
        StickyScopeResolver.resolve(currentText, language, firstVisibleLine)
    }

    // Track programmatic text updates so ContentChangeEvent doesn't loop back into onContentChange
    val suppressChangeCallback = remember { BooleanArray(1) }
    val latestOnContentChange by rememberUpdatedState(onContentChange)
    val latestIsReadOnly by rememberUpdatedState(isReadOnly)

    // Sync external file switch or disk reload into Sora CodeEditor
    LaunchedEffect(editorRef, relativePath, content, isDirty) {
        val ed = editorRef ?: return@LaunchedEffect
        val edText = ed.text.toString()
        if (edText != content && (!isDirty || ed.tag != relativePath)) {
            suppressChangeCallback[0] = true
            try {
                ed.tag = relativePath
                ed.setText(content)
                currentText = content
                lineCount = ed.lineCount.coerceAtLeast(1)
                canUndo = ed.canUndo()
                canRedo = ed.canRedo()
                firstVisibleLine = 1
                editorOffsetY = 0
            } finally {
                suppressChangeCallback[0] = false
            }
        }
    }

    // Sync language & settings into Sora CodeEditor
    LaunchedEffect(editorRef, language, tabSpaces) {
        val ed = editorRef ?: return@LaunchedEffect
        ed.tabWidth = tabSpaces
        ed.setEditorLanguage(NarutamaSoraLanguage(language, tabSpaces))
    }
    LaunchedEffect(editorRef, colorScheme) {
        editorRef?.colorScheme = colorScheme
    }
    LaunchedEffect(editorRef, fontSizeSp) {
        editorRef?.setTextSize(fontSizeSp.toFloat())
    }
    LaunchedEffect(editorRef, wordWrap) {
        editorRef?.isWordwrap = wordWrap
    }
    LaunchedEffect(editorRef, isReadOnly) {
        editorRef?.isEditable = !isReadOnly
    }

    // Jump to line/column from external diagnostics or terminal click
    LaunchedEffect(editorRef, relativePath, jumpToLine, jumpToColumn) {
        val targetLine = jumpToLine ?: return@LaunchedEffect
        val ed = editorRef ?: return@LaunchedEffect
        val safeLine = (targetLine - 1).coerceIn(0, (ed.lineCount - 1).coerceAtLeast(0))
        val lineLen = ed.text.getColumnCount(safeLine)
        val safeCol = (jumpToColumn - 1).coerceIn(0, lineLen)
        ed.setSelection(safeLine, safeCol, true)
        ed.ensureSelectionVisible()
        onJumpHandled()
    }

    // Jump to line from Go to Line dialog, Outline menu, or Sticky Scope Header
    LaunchedEffect(editorRef, relativePath, requestedLineJump) {
        val targetLine = requestedLineJump ?: return@LaunchedEffect
        val ed = editorRef ?: return@LaunchedEffect
        val safeLine = (targetLine - 1).coerceIn(0, (ed.lineCount - 1).coerceAtLeast(0))
        ed.setSelection(safeLine, 0, true)
        ed.ensureSelectionVisible()
        requestedLineJump = null
    }

    // Sync Find & Replace search state with Sora EditorSearcher
    LaunchedEffect(editorRef, showSearchBar, searchQuery, searchCaseSensitive) {
        val ed = editorRef ?: return@LaunchedEffect
        if (!showSearchBar || searchQuery.isEmpty()) {
            ed.searcher.stopSearch()
            searchMatchCount = 0
            searchMatchIndex = 0
        } else {
            ed.searcher.search(
                searchQuery,
                EditorSearcher.SearchOptions(!searchCaseSensitive, false)
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            editorRef?.release()
            editorRef = null
        }
    }

    if (showGoToLineDialog) {
        AlertDialog(
            onDismissRequest = { showGoToLineDialog = false },
            title = { Text("Go to Line (1–$lineCount)") },
            text = {
                OutlinedTextField(
                    value = goToLineInput,
                    onValueChange = { goToLineInput = it.filter(Char::isDigit) },
                    label = { Text("Line number") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = goToLineInput.toIntOrNull() != null,
                    onClick = {
                        goToLineInput.toIntOrNull()?.let { requestedLineJump = it }
                        showGoToLineDialog = false
                    }
                ) { Text("Jump") }
            },
            dismissButton = {
                TextButton(onClick = { showGoToLineDialog = false }) { Text("Cancel") }
            }
        )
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(
                        onClick = {
                            editorRef?.let { ed ->
                                if (ed.canUndo()) {
                                    ed.undo()
                                    canUndo = ed.canUndo()
                                    canRedo = ed.canRedo()
                                }
                            }
                        },
                        enabled = !isReadOnly && canUndo,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(NarutamaIcons.Undo, contentDescription = "Undo edit", modifier = Modifier.size(17.dp))
                    }
                    IconButton(
                        onClick = {
                            editorRef?.let { ed ->
                                if (ed.canRedo()) {
                                    ed.redo()
                                    canUndo = ed.canUndo()
                                    canRedo = ed.canRedo()
                                }
                            }
                        },
                        enabled = !isReadOnly && canRedo,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(NarutamaIcons.Redo, contentDescription = "Redo edit", modifier = Modifier.size(17.dp))
                    }
                    if (outlineSymbols.isNotEmpty()) {
                        Box {
                            IconButton(
                                onClick = { outlineMenuOpen = true },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(NarutamaIcons.Outline, contentDescription = "Code outline", modifier = Modifier.size(17.dp))
                            }
                            DropdownMenu(expanded = outlineMenuOpen, onDismissRequest = { outlineMenuOpen = false }) {
                                outlineSymbols.take(40).forEach { sym ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "${sym.kind} ${sym.name} :${sym.line}",
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = NarutamaMonoFont)
                                            )
                                        },
                                        onClick = {
                                            outlineMenuOpen = false
                                            requestedLineJump = sym.line
                                        }
                                    )
                                }
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            goToLineInput = ""
                            showGoToLineDialog = true
                        },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(NarutamaIcons.GoToLine, contentDescription = "Go to line", modifier = Modifier.size(16.dp))
                    }
                    IconButton(
                        onClick = { showSearchBar = !showSearchBar },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            NarutamaIcons.SearchCommand,
                            contentDescription = "Find and replace in file",
                            tint = if (showSearchBar) forge.cyanFocus else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    FilledTonalButton(
                        onClick = onSaveClick,
                        enabled = isDirty && !isReadOnly,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Icon(NarutamaIcons.Save, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (isDirty) "Save ●" else "Save", style = MaterialTheme.typography.labelMedium)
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
                    Icon(NarutamaIcons.AlertTriangle, contentDescription = null, tint = forge.amberWarning, modifier = Modifier.size(18.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "External Edit Detected (HTTP 412 Revision $conflictExternalRevision)",
                            style = MaterialTheme.typography.labelLarge,
                            color = forge.amberWarning
                        )
                        Text(
                            text = "The file on disk differs from the draft. Review it before saving over those changes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    OutlinedButton(onClick = onReloadFromDisk) {
                        Text("Discard draft")
                    }
                    Button(
                        onClick = onReviewDisk,
                        colors = ButtonDefaults.buttonColors(containerColor = forge.amberWarning, contentColor = Color.Black)
                    ) {
                        Text("Review disk")
                    }
                }
            }
        }

        // Find & Replace Bar (Next/Prev, Match Counter, Case Sensitive, Replace & Replace All)
        if (showSearchBar) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            label = { Text("Find") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (searchQuery.isEmpty()) "" else if (searchMatchCount == 0) "0" else "${searchMatchIndex + 1}/$searchMatchCount",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            color = forge.mutedText
                        )
                        FilterChip(
                            selected = searchCaseSensitive,
                            onClick = { searchCaseSensitive = !searchCaseSensitive },
                            label = { Text("Aa", style = MaterialTheme.typography.labelSmall) }
                        )
                        IconButton(
                            enabled = searchMatchCount > 0,
                            onClick = {
                                editorRef?.searcher?.let { s ->
                                    s.gotoPrevious()
                                    searchMatchIndex = s.currentMatchedPositionIndex.coerceAtLeast(0)
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(NarutamaIcons.ChevronUp, contentDescription = "Previous match", modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            enabled = searchMatchCount > 0,
                            onClick = {
                                editorRef?.searcher?.let { s ->
                                    s.gotoNext()
                                    searchMatchIndex = s.currentMatchedPositionIndex.coerceAtLeast(0)
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(NarutamaIcons.ChevronDown, contentDescription = "Next match", modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = { showSearchBar = false }, modifier = Modifier.size(32.dp)) {
                            Icon(NarutamaIcons.Close, contentDescription = "Close find bar", modifier = Modifier.size(16.dp))
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = replaceQuery,
                            onValueChange = { replaceQuery = it },
                            label = { Text("Replace") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            enabled = searchMatchCount > 0 && !isReadOnly,
                            onClick = { editorRef?.searcher?.replaceCurrentMatch(replaceQuery) }
                        ) {
                            Text("Replace")
                        }
                        FilledTonalButton(
                            enabled = searchMatchCount > 0 && !isReadOnly,
                            onClick = { editorRef?.searcher?.replaceAll(replaceQuery) }
                        ) {
                            Text("All")
                        }
                    }
                }
            }
        }

        // Sticky Breadcrumb Scope Header (prd.md MUX-05)
        if (stickyScope.isNotEmpty()) {
            Surface(
                color = forge.codeGutterBg,
                border = BorderStroke(0.5.dp, forge.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    stickyScope.forEachIndexed { index, entry ->
                        if (index > 0) {
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.labelSmall,
                                color = forge.mutedText
                            )
                        }
                        Text(
                            text = "${entry.kind} ${entry.name}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                            color = if (index == stickyScope.lastIndex) forge.cyanFocus else forge.mutedText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable {
                                requestedLineJump = entry.line
                            }
                        )
                    }
                }
            }
        }

        // Virtualized Canvas CodeEditor (sora-editor) + Synchronized 2.dp Git Diff Gutter Strip
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            AndroidView(
                factory = { ctx ->
                    CodeEditor(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        typefaceText = monoTypeface
                        typefaceLineNumber = monoTypeface
                        this.colorScheme = colorScheme
                        setTextSize(fontSizeSp.toFloat())
                        setScaleTextSizes(9f, 24f)
                        isScalable = true
                        isLineNumberEnabled = true
                        isHighlightBracketPair = true
                        isWordwrap = wordWrap
                        isEditable = !isReadOnly
                        tabWidth = tabSpaces
                        setEditorLanguage(NarutamaSoraLanguage(language, tabSpaces))

                        suppressChangeCallback[0] = true
                        tag = relativePath
                        setText(content)
                        suppressChangeCallback[0] = false

                        subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                            if (!suppressChangeCallback[0] && !latestIsReadOnly) {
                                val updated = text.toString()
                                currentText = updated
                                lineCount = this.lineCount.coerceAtLeast(1)
                                canUndo = canUndo()
                                canRedo = canRedo()
                                latestOnContentChange(updated)
                            }
                        }

                        subscribeEvent(ScrollEvent::class.java) { _, _ ->
                            val rowH = rowHeight.coerceAtLeast(1)
                            editorRowHeight = rowH
                            editorOffsetY = offsetY
                            firstVisibleLine = (this.firstVisibleLine + 1).coerceAtLeast(1)
                        }

                        subscribeEvent(PublishSearchResultEvent::class.java) { _, _ ->
                            val s = searcher
                            searchMatchCount = if (s.hasQuery()) s.matchedPositionCount else 0
                            searchMatchIndex = if (searchMatchCount > 0) s.currentMatchedPositionIndex.coerceAtLeast(0) else 0
                        }

                        editorRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // 2.dp Inline Git Diff Gutter Indicators (emerald = added, cyan = modified, coral = deleted)
            if (gutterDiffMarkers.isNotEmpty() && editorRowHeight > 0) {
                Canvas(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .width(3.dp)
                        .fillMaxHeight()
                ) {
                    val rowH = editorRowHeight.toFloat()
                    val firstLine = floor(editorOffsetY / rowH).toInt().coerceAtLeast(0) + 1
                    val visibleRows = ceil(size.height / rowH).toInt() + 2
                    val lastLine = firstLine + visibleRows
                    val barWidth = 2.dp.toPx()

                    for (lineNum in firstLine..lastLine) {
                        val kind = gutterDiffMarkers[lineNum] ?: continue
                        val topY = (lineNum - 1) * rowH - editorOffsetY
                        if (topY + rowH < 0f || topY > size.height) continue
                        when (kind) {
                            GutterDiffKind.ADDED -> drawRect(
                                color = forge.emeraldVerified,
                                topLeft = Offset(0f, topY),
                                size = Size(barWidth, rowH)
                            )
                            GutterDiffKind.MODIFIED -> drawRect(
                                color = forge.cyanFocus,
                                topLeft = Offset(0f, topY),
                                size = Size(barWidth, rowH)
                            )
                            GutterDiffKind.DELETED -> drawRect(
                                color = forge.coralError,
                                topLeft = Offset(0f, topY),
                                size = Size(barWidth * 1.4f, 3.dp.toPx())
                            )
                        }
                    }
                }
            }
        }

        // Context-Aware Mobile Quick-Symbol Accessory Strip (prd.md MUX-07)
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
                    items(contextualSymbols) { sym ->
                        Surface(
                            onClick = {
                                val ed = editorRef ?: return@Surface
                                val insert = if (sym == "Tab") " ".repeat(tabSpaces) else sym
                                val cursorBackOffset = when (sym) {
                                    "implementation(\"\")" -> 2
                                    "=\"\"" -> 1
                                    else -> 0
                                }
                                ed.insertText(insert, insert.length - cursorBackOffset)
                                NarutamaHaptics.perform(view, hapticsEnabled, ForgeHapticType.TICK)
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

private data class CodeOutlineSymbol(val kind: String, val name: String, val line: Int)

private val KotlinJavaSymbolRegex = Regex("""^\s*(?:(?:public|private|protected|internal|open|abstract|sealed|data|override|suspend|inline|final|static)\s+)*(class|interface|object|enum\s+class|fun)\s+([A-Za-z_][A-Za-z0-9_]*)""")
private val XmlComponentRegex = Regex("""<(activity|service|receiver|provider|application)\b[^>]*android:name="([^"]+)"""")

private fun extractOutlineSymbols(text: String, language: EditorLanguage): List<CodeOutlineSymbol> {
    if (text.length > 250_000) return emptyList()
    val results = mutableListOf<CodeOutlineSymbol>()
    text.lineSequence().forEachIndexed { idx, line ->
        when (language) {
            EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.GRADLE -> {
                KotlinJavaSymbolRegex.find(line)?.let { m ->
                    results.add(CodeOutlineSymbol(m.groupValues[1], m.groupValues[2], idx + 1))
                }
            }
            EditorLanguage.XML -> {
                XmlComponentRegex.find(line)?.let { m ->
                    results.add(CodeOutlineSymbol(m.groupValues[1], m.groupValues[2], idx + 1))
                }
            }
            else -> Unit
        }
    }
    return results
}
