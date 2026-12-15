package id.narutama.devkit.feature.settings

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import id.narutama.devkit.core.designsystem.ForgeCard
import id.narutama.devkit.core.designsystem.LocalForgeColors
import id.narutama.devkit.core.designsystem.R as DesignR
import id.narutama.devkit.core.preferences.DevKitPreferences
import id.narutama.devkit.core.preferences.DevKitThemeMode

@Composable
fun SettingsScreen(
    preferences: DevKitPreferences,
    availableRamMiB: Long,
    buildJdkVersions: List<Int>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onSelectTheme: (DevKitThemeMode) -> Unit,
    onUpdateEditor: (fontSizeSp: Int, tabSpaces: Int, wordWrap: Boolean) -> Unit,
    onUpdateTerminal: (fontSizeSp: Int, scrollback: Int, showAccessoryBar: Boolean) -> Unit,
    onUpdateResourceBudget: (lowResource: Boolean, maxHeapMiB: Int, workers: Int) -> Unit,
    onSetLowResourceMode: (Boolean) -> Unit,
    onSelectExtreme: () -> Unit,
    onSelectGradleJdk: (Int?) -> Unit,
    onSetBuildOffline: (Boolean) -> Unit,
    onSetUseGradleDaemon: (Boolean) -> Unit = {},
    onSetHapticsEnabled: (Boolean) -> Unit = {},
    onSetLocalAnalyticsOptIn: (Boolean) -> Unit,
    onExportDiagnostics: () -> Unit = {},
    onClearAllCaches: () -> Unit = {}
) {
    val forge = LocalForgeColors.current
    var showClearCacheConfirm by remember { mutableStateOf(false) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 330.dp),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("IDE Settings, Resource Budget & Privacy", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Local-first configuration • Zero default telemetry • Accessible typography & Samsung DeX ergonomics",
                    style = MaterialTheme.typography.bodyMedium,
                    color = forge.mutedText
                )
            }
        }

        // Appearance & Theme (Visual Swatch Cards) + Per-App Language (EN / ID)
        item {
            val context = LocalContext.current
            ForgeCard {
                Text("IDE Theme & Contrast", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DevKitThemeMode.entries.forEach { mode ->
                        val selected = preferences.themeMode == mode
                        val (swatchBg, swatchFg, shortLabel) = when (mode) {
                            DevKitThemeMode.OBSIDIAN_DARK -> Triple(Color(0xFF0A0D12), Color(0xFF38BDF8), "Obsidian")
                            DevKitThemeMode.AMOLED_BLACK -> Triple(Color(0xFF000000), Color(0xFFE8EEF8), "AMOLED")
                            DevKitThemeMode.STUDIO_LIGHT -> Triple(Color(0xFFF4F6FA), Color(0xFF0F172A), "Daylight")
                        }
                        Surface(
                            onClick = { onSelectTheme(mode) },
                            shape = RoundedCornerShape(10.dp),
                            color = swatchBg,
                            border = BorderStroke(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) forge.cyanFocus else forge.hairlineBorder
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(
                                modifier = Modifier.padding(vertical = 12.dp, horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = shortLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = swatchFg,
                                    maxLines = 1
                                )
                                Text(
                                    text = if (selected) "Active" else "Select",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) forge.cyanFocus else forge.mutedText
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(stringResource(DesignR.string.settings_language_title), style = MaterialTheme.typography.labelLarge)
                Text(
                    stringResource(DesignR.string.settings_language_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val currentTag = if (Build.VERSION.SDK_INT >= 33) {
                        val lm = context.getSystemService(LocaleManager::class.java)
                        lm?.applicationLocales?.toLanguageTags().orEmpty()
                    } else ""
                    listOf(
                        "" to "System",
                        "en" to "English",
                        "id" to "Bahasa Indonesia"
                    ).forEach { (tag, label) ->
                        val isSelected = if (tag.isEmpty()) currentTag.isBlank() else currentTag.startsWith(tag)
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (Build.VERSION.SDK_INT >= 33) {
                                    val lm = context.getSystemService(LocaleManager::class.java)
                                    lm?.applicationLocales = if (tag.isEmpty()) {
                                        LocaleList.getEmptyLocaleList()
                                    } else {
                                        LocaleList.forLanguageTags(tag)
                                    }
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        // Gradle & Device Resource Budget
        item {
            ForgeCard {
                val budget = preferences.buildOptions(availableRamMiB)
                val extreme = preferences.extremeResourceMode && !preferences.lowResourceMode
                Text("Gradle resources", style = MaterialTheme.typography.titleMedium)
                if (buildJdkVersions.isNotEmpty()) {
                    Text("Gradle JDK", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = preferences.gradleJdkMajor == null,
                            onClick = { onSelectGradleJdk(null) },
                            label = { Text("Automatic") }
                        )
                        buildJdkVersions.forEach { major ->
                            FilterChip(
                                selected = preferences.gradleJdkMajor == major,
                                onClick = { onSelectGradleJdk(major) },
                                label = { Text("JDK $major") }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Strict offline mode (cached only)", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Default is Offline-First: builds from local cache first and auto-downloads only missing libraries.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Switch(checked = preferences.buildOffline, onCheckedChange = onSetBuildOffline)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Warm Gradle Daemon (Faster Repeat Builds)", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Recommended on 8+ GB RAM devices. Automatically disabled in Low-Resource Mode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Switch(
                        checked = preferences.useGradleDaemon && !preferences.lowResourceMode,
                        enabled = !preferences.lowResourceMode,
                        onCheckedChange = onSetUseGradleDaemon
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Low-Resource Mode (1 GiB / 1 Worker)", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Recommended on 6 GB RAM phones or during high thermal load.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Switch(
                        checked = preferences.lowResourceMode,
                        onCheckedChange = onSetLowResourceMode
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "${budget.maxHeapMiB} MiB heap · ${budget.workers} workers",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.cyanFocus
                )
                if (extreme) {
                    Text("Heap adjusts to available RAM when each build starts.", style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !preferences.lowResourceMode && !extreme && budget.workers == 2 && budget.maxHeapMiB == 2048,
                        onClick = { onUpdateResourceBudget(false, 2048, 2) },
                        label = { Text("Balanced") }
                    )
                    FilterChip(
                        selected = !preferences.lowResourceMode && !extreme && budget.workers == 4 && budget.maxHeapMiB == 2560,
                        onClick = { onUpdateResourceBudget(false, 2560, 4) },
                        label = { Text("Performance") }
                    )
                    FilterChip(selected = extreme, onClick = onSelectExtreme, label = { Text("Extreme") })
                }
            }
        }

        // Code Editor Settings
        item {
            ForgeCard {
                Text("Code Editor Typography & Indentation", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text("Font Size: ${preferences.editorFontSizeSp} sp", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = preferences.editorFontSizeSp.toFloat(),
                    onValueChange = {
                        onUpdateEditor(it.toInt(), preferences.editorTabSpaces, preferences.editorWordWrap)
                    },
                    valueRange = 11f..22f
                )
                Text("Tab Indentation: ${preferences.editorTabSpaces} spaces", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2, 4).forEach { spaces ->
                        FilterChip(
                            selected = preferences.editorTabSpaces == spaces,
                            onClick = { onUpdateEditor(preferences.editorFontSizeSp, spaces, preferences.editorWordWrap) },
                            label = { Text("$spaces spaces") }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Soft Word Wrap", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = preferences.editorWordWrap,
                        onCheckedChange = { wrap ->
                            onUpdateEditor(preferences.editorFontSizeSp, preferences.editorTabSpaces, wrap)
                        }
                    )
                }
            }
        }

        // Embedded PTY Terminal Settings
        item {
            ForgeCard {
                Text("Embedded VT/ANSI Terminal", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text("Terminal Font Size: ${preferences.terminalFontSizeSp} sp", style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = preferences.terminalFontSizeSp.toFloat(),
                    onValueChange = {
                        onUpdateTerminal(it.toInt(), preferences.terminalScrollbackLines, preferences.showTerminalAccessoryBar)
                    },
                    valueRange = 10f..20f
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show ESC/CTRL/Arrow Accessory Bar", style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = preferences.showTerminalAccessoryBar,
                        onCheckedChange = { show ->
                            onUpdateTerminal(preferences.terminalFontSizeSp, preferences.terminalScrollbackLines, show)
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Tactile Haptic Feedback", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Subtle ticks on modifier keys, cursor scrub, and split-pane detents.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Switch(
                        checked = preferences.hapticsEnabled,
                        onCheckedChange = onSetHapticsEnabled
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Scrollback Cap: ${preferences.terminalScrollbackLines} lines • OSC 52 Clipboard Writes Blocked",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2_000, 10_000, 25_000).forEach { cap ->
                        FilterChip(
                            selected = preferences.terminalScrollbackLines == cap,
                            onClick = { onUpdateTerminal(preferences.terminalFontSizeSp, cap, preferences.showTerminalAccessoryBar) },
                            label = { Text("${cap / 1000}k") }
                        )
                    }
                }
            }
        }

        // Storage & Build Caches
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard {
                Text("Storage & Build Caches", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Clear downloaded Gradle dependencies, cached wrappers, local Maven cache, temporary build files, and old toolchain versions to free device storage. Your projects and Git repositories are untouched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { showClearCacheConfirm = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = forge.amberWarning),
                    border = BorderStroke(1.dp, forge.amberWarning.copy(alpha = 0.55f))
                ) {
                    Text("Clear All Build Caches")
                }
            }
        }

        // Privacy, Security & Open-Source Licensing
        item(span = { GridItemSpan(maxLineSpan) }) {
            ForgeCard {
                Text("Privacy, Credentials & Licensing", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local-Only Performance Metrics (Zero Cloud Upload)", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "Off by default. Narutama never uploads source code, prompts, repository URLs, or provider tokens.",
                            style = MaterialTheme.typography.bodySmall,
                            color = forge.mutedText
                        )
                    }
                    Switch(
                        checked = preferences.localAnalyticsOptIn,
                        onCheckedChange = onSetLocalAnalyticsOptIn
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Narutama, AndroidX, Material 3, OkHttp, and Kotlin stdlib use Apache 2.0. OpenJDK uses GPLv2 with Classpath Exception. Bundled CLI agents remain subject to their respective provider licenses.",
                    style = MaterialTheme.typography.bodySmall,
                    color = forge.mutedText
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onExportDiagnostics) {
                    Text("Export Sanitized Diagnostics")
                }
            }
        }
    }

    if (showClearCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearCacheConfirm = false },
            title = { Text("Clear all build caches?") },
            text = {
                Text(
                    "This deletes Gradle dependency/wrapper caches, local Maven cache, temporary build files, and unused older toolchain versions. Your projects and source code will not be affected, and Offline-First mode will automatically re-cache needed libraries on the next online build."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheConfirm = false
                        onClearAllCaches()
                    }
                ) {
                    Text("Clear Cache", color = forge.amberWarning)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
