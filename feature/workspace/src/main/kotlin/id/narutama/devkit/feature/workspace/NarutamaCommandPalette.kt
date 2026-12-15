package id.narutama.devkit.feature.workspace

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.NarutamaIcons
import id.narutama.devkit.core.designsystem.NarutamaMonoFont

enum class CommandPaletteCategory(val label: String, val badge: String) {
    ALL("All", "ALL"),
    FILE("Files", "FILE"),
    SYMBOL("Symbols", "SYM"),
    BUILD("Gradle", "BUILD"),
    GIT("Git", "GIT"),
    AGENT("AI Agents", "AI"),
    THEME("Theme & View", "VIEW")
}

data class CommandPaletteEntry(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val category: CommandPaletteCategory,
    val shortcut: String? = null,
    val keywords: String = "",
    val onExecute: () -> Unit
)

object CommandPaletteFuzzyMatcher {
    /**
     * Scores how well [query] fuzzy-matches [target]. Higher is better; returns null if no match.
     * Supports exact prefix, word-boundary/camelCase initials, contiguous substring, and ordered subsequence.
     */
    fun score(query: String, target: String): Int? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return 0
        val t = target.lowercase()
        if (t == q) return 10_000
        if (t.startsWith(q)) return 8_000 - (t.length - q.length).coerceAtMost(500)

        val substringIdx = t.indexOf(q)
        if (substringIdx >= 0) {
            val boundaryBonus = if (substringIdx == 0 || isBoundary(target[substringIdx - 1])) 1_500 else 0
            return 5_000 + boundaryBonus - substringIdx * 8 - (t.length - q.length).coerceAtMost(300)
        }

        // Ordered subsequence match with consecutive & boundary bonuses
        var qi = 0
        var score = 1_000
        var prevMatchIdx = -2
        for (ti in t.indices) {
            if (qi < q.length && t[ti] == q[qi]) {
                if (ti == prevMatchIdx + 1) {
                    score += 180
                }
                if (ti == 0 || isBoundary(target[ti - 1]) || target[ti].isUpperCase()) {
                    score += 140
                }
                score -= ti * 2
                prevMatchIdx = ti
                qi++
            }
        }
        return if (qi == q.length) score.coerceAtLeast(1) else null
    }

    fun filterAndRank(
        entries: List<CommandPaletteEntry>,
        query: String,
        category: CommandPaletteCategory
    ): List<CommandPaletteEntry> {
        val scoped = if (category == CommandPaletteCategory.ALL) {
            entries
        } else {
            entries.filter { it.category == category }
        }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return scoped.take(80)

        return scoped.mapNotNull { entry ->
            val titleScore = score(trimmed, entry.title)?.let { it + 500 }
            val subScore = if (entry.subtitle.isNotBlank()) score(trimmed, entry.subtitle) else null
            val kwScore = if (entry.keywords.isNotBlank()) score(trimmed, entry.keywords)?.minus(200) else null
            val best = listOfNotNull(titleScore, subScore, kwScore).maxOrNull() ?: return@mapNotNull null
            entry to best
        }
            .sortedByDescending { it.second }
            .take(80)
            .map { it.first }
    }

    private fun isBoundary(ch: Char): Boolean =
        ch == '/' || ch == '.' || ch == '_' || ch == '-' || ch == ' ' || ch == ':'
}

@Composable
fun NarutamaCommandPaletteDialog(
    entries: List<CommandPaletteEntry>,
    initialCategory: CommandPaletteCategory = CommandPaletteCategory.ALL,
    onDismiss: () -> Unit
) {
    val forge = LocalForgeColors.current
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember(initialCategory) { mutableStateOf(initialCategory) }
    var highlightedIndex by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val filtered = remember(entries, query, selectedCategory) {
        CommandPaletteFuzzyMatcher.filterAndRank(entries, query, selectedCategory)
    }

    LaunchedEffect(filtered.size) {
        highlightedIndex = 0
        if (filtered.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    val executeSelected: () -> Unit = {
        val item = filtered.getOrNull(highlightedIndex) ?: filtered.firstOrNull()
        if (item != null) {
            onDismiss()
            item.onExecute()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = forge.panelBg,
            border = BorderStroke(1.dp, forge.cyanFocus.copy(alpha = 0.45f)),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 24.dp)
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.Escape -> {
                            onDismiss()
                            true
                        }
                        Key.DirectionDown -> {
                            if (filtered.isNotEmpty()) {
                                highlightedIndex = (highlightedIndex + 1) % filtered.size
                            }
                            true
                        }
                        Key.DirectionUp -> {
                            if (filtered.isNotEmpty()) {
                                highlightedIndex = (highlightedIndex - 1 + filtered.size) % filtered.size
                            }
                            true
                        }
                        Key.Enter -> {
                            executeSelected()
                            true
                        }
                        else -> false
                    }
                }
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LaunchedEffect(Unit) { focusRequester.requestFocus() }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = NarutamaIcons.SearchCommand,
                            contentDescription = null,
                            tint = forge.cyanFocus,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Command Palette",
                            style = MaterialTheme.typography.titleSmall
                        )
                    }
                    Text(
                        text = "Ctrl+K  ·  Esc",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                        color = forge.mutedText
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            "Type a file, symbol, Gradle task, Git action, agent, or theme…",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { executeSelected() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(CommandPaletteCategory.entries) { cat ->
                        val active = selectedCategory == cat
                        Surface(
                            onClick = { selectedCategory = cat },
                            shape = RoundedCornerShape(7.dp),
                            color = if (active) forge.cyanBg else forge.elevatedCardBg,
                            border = BorderStroke(
                                1.dp,
                                if (active) forge.cyanFocus.copy(alpha = 0.6f) else forge.hairlineBorder
                            )
                        ) {
                            Text(
                                text = cat.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) forge.cyanFocus else forge.mutedText,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No matching commands or files for \"$query\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        itemsIndexed(filtered, key = { _, item -> item.id }) { idx, item ->
                            val isSelected = idx == highlightedIndex
                            val badgeColor = when (item.category) {
                                CommandPaletteCategory.FILE -> forge.cyanFocus
                                CommandPaletteCategory.SYMBOL -> forge.codeType
                                CommandPaletteCategory.BUILD -> forge.emeraldVerified
                                CommandPaletteCategory.GIT -> forge.violetGit
                                CommandPaletteCategory.AGENT -> forge.amberWarning
                                CommandPaletteCategory.THEME, CommandPaletteCategory.ALL -> forge.mutedText
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        color = if (isSelected) forge.cyanBg else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable {
                                        onDismiss()
                                        item.onExecute()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(5.dp),
                                    color = badgeColor.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f))
                                ) {
                                    Text(
                                        text = item.category.badge,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                                        color = badgeColor,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isSelected) forge.cyanFocus else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.subtitle.isNotBlank()) {
                                        Text(
                                            text = item.subtitle,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                                            color = forge.mutedText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                item.shortcut?.let { sc ->
                                    Surface(
                                        shape = RoundedCornerShape(5.dp),
                                        color = forge.codeGutterBg,
                                        border = BorderStroke(1.dp, forge.hairlineBorder)
                                    ) {
                                        Text(
                                            text = sc,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NarutamaMonoFont),
                                            color = forge.mutedText,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
