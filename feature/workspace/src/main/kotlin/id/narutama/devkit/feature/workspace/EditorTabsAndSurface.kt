package id.narutama.devkit.feature.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.common.BuildLogLocation
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.copyPlainText
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont
import id.narutama.devkit.core.editor.NarutamaCodeEditor
import id.narutama.devkit.core.editor.VisualPreviewInspectorPane
import id.narutama.devkit.core.editor.VisualPreviewKind
import id.narutama.devkit.core.model.Project

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EditorTabsAndSurface(
    openTabs: List<OpenEditorTab>,
    activeTab: OpenEditorTab?,
    showBreadcrumbs: Boolean = false,
    fontSizeSp: Int,
    tabSpaces: Int,
    wordWrap: Boolean,
    isProjectReadOnly: Boolean,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onContentChange: (String, String) -> Unit,
    onSaveClick: () -> Unit,
    onReloadFromDisk: (String) -> Unit,
    onReviewDisk: (String) -> Unit,
    sourceJump: BuildLogLocation?,
    onSourceJumpHandled: () -> Unit,
    gitDiffPatch: String? = null
) {
    val forge = LocalForgeColors.current
    val clipboard = LocalClipboard.current.nativeClipboard
    var tabContextMenuPath by remember { mutableStateOf<String?>(null) }
    Column(modifier = Modifier.fillMaxSize()) {
        if (openTabs.isNotEmpty()) {
            Surface(
                color = forge.panelBg,
                border = BorderStroke(1.dp, forge.hairlineBorder)
            ) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(openTabs, key = { it.relativePath }) { tab ->
                        val isActive = tab.relativePath == activeTab?.relativePath
                        val shortName = tab.relativePath.substringAfterLast('/')
                        Box {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = if (isActive) forge.cyanBg else forge.elevatedCardBg,
                                border = BorderStroke(1.dp, if (isActive) forge.cyanFocus else forge.hairlineBorder),
                                modifier = Modifier
                                    .pointerInput(tab.relativePath) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (event.buttons.isSecondaryPressed) {
                                                    tabContextMenuPath = tab.relativePath
                                                }
                                            }
                                        }
                                    }
                                    .combinedClickable(
                                        onClick = { onSelectTab(tab.relativePath) },
                                        onLongClick = { tabContextMenuPath = tab.relativePath }
                                    )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (tab.isDirty) "● $shortName" else shortName,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = NarutamaMonoFont),
                                        color = if (tab.isDirty) forge.amberWarning
                                        else if (isActive) forge.cyanFocus
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        NarutamaIcons.Close,
                                        contentDescription = "Close $shortName",
                                        modifier = Modifier
                                            .size(13.dp)
                                            .clickable { onCloseTab(tab.relativePath) },
                                        tint = forge.mutedText
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = tabContextMenuPath == tab.relativePath,
                                onDismissRequest = { tabContextMenuPath = null }
                            ) {
                                if (isActive && tab.isDirty) {
                                    DropdownMenuItem(
                                        text = { Text("Save") },
                                        onClick = {
                                            tabContextMenuPath = null
                                            onSaveClick()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Copy Relative Path") },
                                    onClick = {
                                        tabContextMenuPath = null
                                        clipboard.copyPlainText(tab.relativePath)
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Close Tab") },
                                    onClick = {
                                        tabContextMenuPath = null
                                        onCloseTab(tab.relativePath)
                                    }
                                )
                                if (openTabs.size > 1) {
                                    DropdownMenuItem(
                                        text = { Text("Close Other Tabs") },
                                        onClick = {
                                            tabContextMenuPath = null
                                            openTabs.filter { it.relativePath != tab.relativePath }
                                                .forEach { onCloseTab(it.relativePath) }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Close All Tabs") },
                                        onClick = {
                                            tabContextMenuPath = null
                                            openTabs.forEach { onCloseTab(it.relativePath) }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showBreadcrumbs && activeTab != null) {
            Surface(
                color = forge.codeGutterBg,
                border = BorderStroke(1.dp, forge.hairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeTab.relativePath.replace("/", " > "),
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.mutedText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "$tabSpaces spaces · UTF-8",
                        style = MaterialTheme.typography.labelSmall,
                        color = forge.mutedText.copy(alpha = 0.75f)
                    )
                }
            }
        }

        if (activeTab == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Open a file from the Project Tree or press Ctrl+K.", color = forge.mutedText)
            }
        } else {
            val previewKind = remember(activeTab.relativePath, activeTab.content) {
                VisualPreviewKind.detect(activeTab.relativePath, activeTab.content)
            }
            var previewMode by remember(activeTab.relativePath) { mutableStateOf("CODE") }
            var previewJumpLine by remember(activeTab.relativePath) { mutableStateOf<Int?>(null) }

            if (previewKind != VisualPreviewKind.NONE) {
                Surface(
                    color = forge.codeGutterBg,
                    border = BorderStroke(1.dp, forge.hairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${previewKind.label} Inspector",
                            style = MaterialTheme.typography.labelSmall,
                            color = forge.cyanFocus
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("CODE" to "Code", "SPLIT" to "Split", "PREVIEW" to "Preview").forEach { (id, label) ->
                                val selected = previewMode == id
                                Surface(
                                    onClick = { previewMode = id },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (selected) forge.cyanBg else forge.elevatedCardBg,
                                    border = BorderStroke(1.dp, if (selected) forge.cyanFocus else forge.hairlineBorder)
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) forge.cyanFocus else forge.mutedText,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val effectiveJumpLine = previewJumpLine ?: sourceJump?.line
            val codePane: @Composable (Modifier) -> Unit = { mod ->
                NarutamaCodeEditor(
                    relativePath = activeTab.relativePath,
                    content = activeTab.content,
                    isDirty = activeTab.isDirty,
                    isReadOnly = activeTab.isReadOnly || isProjectReadOnly,
                    conflictExternalRevision = activeTab.conflictExternalRevision,
                    fontSizeSp = fontSizeSp,
                    tabSpaces = tabSpaces,
                    wordWrap = wordWrap,
                    onContentChange = { next -> onContentChange(activeTab.relativePath, next) },
                    onSaveClick = onSaveClick,
                    onReloadFromDisk = { onReloadFromDisk(activeTab.relativePath) },
                    onReviewDisk = { onReviewDisk(activeTab.relativePath) },
                    jumpToLine = effectiveJumpLine,
                    jumpToColumn = sourceJump?.column ?: 1,
                    onJumpHandled = {
                        previewJumpLine = null
                        onSourceJumpHandled()
                    },
                    gitDiffPatch = gitDiffPatch,
                    modifier = mod
                )
            }

            when {
                previewKind != VisualPreviewKind.NONE && previewMode == "PREVIEW" -> {
                    VisualPreviewInspectorPane(
                        relativePath = activeTab.relativePath,
                        content = activeTab.content,
                        onJumpToLine = { line ->
                            previewJumpLine = line
                            previewMode = "CODE"
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                previewKind != VisualPreviewKind.NONE && previewMode == "SPLIT" -> {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        codePane(Modifier.weight(0.55f).fillMaxHeight())
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(forge.hairlineBorder)
                        )
                        VisualPreviewInspectorPane(
                            relativePath = activeTab.relativePath,
                            content = activeTab.content,
                            onJumpToLine = { line -> previewJumpLine = line },
                            modifier = Modifier.weight(0.45f).fillMaxHeight()
                        )
                    }
                }
                else -> codePane(Modifier.weight(1f))
            }
        }
    }
}
