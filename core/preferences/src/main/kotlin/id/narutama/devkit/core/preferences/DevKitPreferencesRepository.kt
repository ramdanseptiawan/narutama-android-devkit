package id.narutama.devkit.core.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import id.narutama.devkit.core.model.BuildOptions
import id.narutama.devkit.core.model.RuntimeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.devKitDataStore by preferencesDataStore(name = "narutama_devkit_prefs")

enum class DevKitThemeMode(val label: String) {
    OBSIDIAN_DARK("Obsidian Forge (Dark IDE)"),
    STUDIO_LIGHT("Daylight Studio (Light)"),
    AMOLED_BLACK("AMOLED Midnight (True Black)")
}

data class DevKitPreferences(
    val themeMode: DevKitThemeMode = DevKitThemeMode.OBSIDIAN_DARK,
    val runtimeMode: RuntimeMode = RuntimeMode.SANDBOX_SIMULATION,
    val onboardingCompleted: Boolean = false,
    val editorFontSizeSp: Int = 13,
    val editorTabSpaces: Int = 4,
    val editorWordWrap: Boolean = false,
    val terminalFontSizeSp: Int = 12,
    val terminalScrollbackLines: Int = 10_000,
    val showTerminalAccessoryBar: Boolean = true,
    val gradleMaxHeapMiB: Int = 2048,
    val gradleMaxWorkers: Int = 2,
    val lowResourceMode: Boolean = false,
    val localAnalyticsOptIn: Boolean = false, // Privacy by default: OFF (prd.md §5)
    val maxAiAutoFixIterations: Int = 2,
    val extremeResourceMode: Boolean = false,
    val gradleJdkMajor: Int? = null,
    val buildOffline: Boolean = false,
    val useGradleDaemon: Boolean = false,
    val hapticsEnabled: Boolean = true
) {
    fun buildOptions(
        availableRamMiB: Long,
        offline: Boolean = false,
        processorCount: Int = Runtime.getRuntime().availableProcessors()
    ): BuildOptions {
        val cachedOnly = offline || buildOffline
        val offlineFirst = !cachedOnly
        if (lowResourceMode) return BuildOptions(1024, 1, cachedOnly, offlineFirst = offlineFirst, lowResourceProfile = true, jdkMajor = gradleJdkMajor, useGradleDaemon = false)
        if (!extremeResourceMode) return BuildOptions(gradleMaxHeapMiB, gradleMaxWorkers, cachedOnly, offlineFirst = offlineFirst, jdkMajor = gradleJdkMajor, useGradleDaemon = useGradleDaemon)

        val headroomMiB = maxOf(1024L, availableRamMiB / 6)
        val maxHeapMiB = (availableRamMiB - headroomMiB).coerceIn(512L, Int.MAX_VALUE.toLong()).toInt()
        return BuildOptions(maxHeapMiB, processorCount.coerceAtLeast(1), cachedOnly, offlineFirst = offlineFirst, parallelProjects = true, jdkMajor = gradleJdkMajor, useGradleDaemon = useGradleDaemon)
    }
}

class DevKitPreferencesRepository(private val context: Context) {
    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val RUNTIME_MODE = stringPreferencesKey("runtime_mode")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        val EDITOR_FONT_SP = intPreferencesKey("editor_font_sp")
        val EDITOR_TAB_SPACES = intPreferencesKey("editor_tab_spaces")
        val EDITOR_WORD_WRAP = booleanPreferencesKey("editor_word_wrap")
        val TERMINAL_FONT_SP = intPreferencesKey("terminal_font_sp")
        val TERMINAL_SCROLLBACK = intPreferencesKey("terminal_scrollback_lines")
        val SHOW_ACCESSORY_BAR = booleanPreferencesKey("show_terminal_accessory_bar")
        val GRADLE_HEAP_MIB = intPreferencesKey("gradle_heap_mib")
        val GRADLE_WORKERS = intPreferencesKey("gradle_workers")
        val LOW_RESOURCE_MODE = booleanPreferencesKey("low_resource_mode")
        val EXTREME_RESOURCE_MODE = booleanPreferencesKey("extreme_resource_mode")
        val GRADLE_JDK_MAJOR = intPreferencesKey("gradle_jdk_major")
        val BUILD_OFFLINE = booleanPreferencesKey("build_offline")
        val USE_GRADLE_DAEMON = booleanPreferencesKey("use_gradle_daemon")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val LOCAL_ANALYTICS_OPT_IN = booleanPreferencesKey("local_analytics_opt_in")
    }

    val preferencesFlow: Flow<DevKitPreferences> = context.devKitDataStore.data.map { prefs ->
        val lowRes = prefs[Keys.LOW_RESOURCE_MODE] ?: false
        DevKitPreferences(
            themeMode = prefs[Keys.THEME]?.let {
                runCatching { DevKitThemeMode.valueOf(it) }.getOrNull()
            } ?: DevKitThemeMode.OBSIDIAN_DARK,
            runtimeMode = prefs[Keys.RUNTIME_MODE]?.let {
                runCatching { RuntimeMode.valueOf(it) }.getOrNull()
            } ?: RuntimeMode.SANDBOX_SIMULATION,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            editorFontSizeSp = prefs[Keys.EDITOR_FONT_SP] ?: 13,
            editorTabSpaces = prefs[Keys.EDITOR_TAB_SPACES] ?: 4,
            editorWordWrap = prefs[Keys.EDITOR_WORD_WRAP] ?: false,
            terminalFontSizeSp = prefs[Keys.TERMINAL_FONT_SP] ?: 12,
            terminalScrollbackLines = prefs[Keys.TERMINAL_SCROLLBACK] ?: 10_000,
            showTerminalAccessoryBar = prefs[Keys.SHOW_ACCESSORY_BAR] ?: true,
            gradleMaxHeapMiB = if (lowRes) 1024 else prefs[Keys.GRADLE_HEAP_MIB] ?: 2048,
            gradleMaxWorkers = if (lowRes) 1 else prefs[Keys.GRADLE_WORKERS] ?: 2,
            lowResourceMode = lowRes,
            extremeResourceMode = prefs[Keys.EXTREME_RESOURCE_MODE] ?: false,
            gradleJdkMajor = prefs[Keys.GRADLE_JDK_MAJOR],
            buildOffline = prefs[Keys.BUILD_OFFLINE] ?: false,
            useGradleDaemon = prefs[Keys.USE_GRADLE_DAEMON] ?: false,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            localAnalyticsOptIn = prefs[Keys.LOCAL_ANALYTICS_OPT_IN] ?: false
        )
    }

    suspend fun setThemeMode(mode: DevKitThemeMode) {
        context.devKitDataStore.edit { it[Keys.THEME] = mode.name }
    }

    suspend fun setRuntimeMode(mode: RuntimeMode) {
        context.devKitDataStore.edit { it[Keys.RUNTIME_MODE] = mode.name }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.devKitDataStore.edit { it[Keys.ONBOARDING_DONE] = completed }
    }

    suspend fun updateEditorSettings(fontSizeSp: Int, tabSpaces: Int, wordWrap: Boolean) {
        context.devKitDataStore.edit {
            it[Keys.EDITOR_FONT_SP] = fontSizeSp.coerceIn(10, 24)
            it[Keys.EDITOR_TAB_SPACES] = tabSpaces.coerceIn(2, 8)
            it[Keys.EDITOR_WORD_WRAP] = wordWrap
        }
    }

    suspend fun updateTerminalSettings(fontSizeSp: Int, scrollback: Int, showAccessoryBar: Boolean) {
        context.devKitDataStore.edit {
            it[Keys.TERMINAL_FONT_SP] = fontSizeSp.coerceIn(9, 22)
            it[Keys.TERMINAL_SCROLLBACK] = scrollback.coerceIn(1_000, 50_000)
            it[Keys.SHOW_ACCESSORY_BAR] = showAccessoryBar
        }
    }

    suspend fun updateResourceBudget(lowResource: Boolean, maxHeapMiB: Int, workers: Int) {
        context.devKitDataStore.edit {
            it[Keys.LOW_RESOURCE_MODE] = lowResource
            it[Keys.EXTREME_RESOURCE_MODE] = false
            it[Keys.GRADLE_HEAP_MIB] = maxHeapMiB.coerceIn(1024, 4096)
            it[Keys.GRADLE_WORKERS] = workers.coerceIn(1, 4)
        }
    }

    suspend fun setLowResourceMode(enabled: Boolean) {
        context.devKitDataStore.edit { it[Keys.LOW_RESOURCE_MODE] = enabled }
    }

    suspend fun selectGradleJdk(major: Int?) {
        context.devKitDataStore.edit { prefs ->
            if (major == null) prefs.remove(Keys.GRADLE_JDK_MAJOR) else prefs[Keys.GRADLE_JDK_MAJOR] = major
        }
    }

    suspend fun setBuildOffline(enabled: Boolean) {
        context.devKitDataStore.edit { it[Keys.BUILD_OFFLINE] = enabled }
    }

    suspend fun setUseGradleDaemon(enabled: Boolean) {
        context.devKitDataStore.edit { it[Keys.USE_GRADLE_DAEMON] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.devKitDataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    suspend fun selectExtremeResourceMode() {
        context.devKitDataStore.edit {
            it[Keys.EXTREME_RESOURCE_MODE] = true
            it[Keys.LOW_RESOURCE_MODE] = false
        }
    }

    suspend fun setLocalAnalyticsOptIn(enabled: Boolean) {
        context.devKitDataStore.edit { it[Keys.LOCAL_ANALYTICS_OPT_IN] = enabled }
    }
}
