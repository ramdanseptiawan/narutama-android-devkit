package id.narutama.devkit

import android.app.Application
import android.content.ComponentCallbacks2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.filesystem.WorkspaceExportAndInstaller
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.preferences.DevKitPreferencesRepository
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimetermux.DeviceTelemetryReader
import id.narutama.devkit.core.runtimetermux.adb.LocalWirelessAdbManager
import id.narutama.devkit.core.runtimetermux.standalone.StandaloneRuntimeBackend
import id.narutama.devkit.core.security.GitCredentialVault
import id.narutama.devkit.core.security.GitBrowserAuth
import id.narutama.devkit.core.security.KeystorePairingVault

class DevKitAppContainer(application: Application) {
    val database = NarutamaDatabase(application)
    val preferencesRepository = DevKitPreferencesRepository(application)
    val pairingVault = KeystorePairingVault(application)
    val gitBrowserAuth = GitBrowserAuth(application, BuildConfig.GITHUB_OAUTH_CLIENT_ID, BuildConfig.GITLAB_OAUTH_CLIENT_ID)
    val gitCredentialVault = GitCredentialVault(application, gitBrowserAuth)
    val telemetryReader = DeviceTelemetryReader(application)
    val exportAndInstaller = WorkspaceExportAndInstaller(application)
    internal val builds by lazy { BuildCoordinator(application, this) }
    internal val projectStorage by lazy { ProjectStorage(application, this) }
    internal val openAiAgentSettings by lazy { OpenAiAgentSettings(application) }

    internal val standaloneBackend = StandaloneRuntimeBackend(
        database = database,
        gitCredentialVault = gitCredentialVault
    )

    private val embeddedRuntime = EmbeddedRuntime(application)
    val runtimeBackend: RuntimeBackend = standaloneBackend
    val wirelessAdbManager = LocalWirelessAdbManager(application, embeddedRuntime::bundledAdbBinary)

    internal suspend fun prepareRuntime(onProgress: (RuntimeStartupProgress) -> Unit = {}) {
        if (!standaloneBackend.isInitialized()) {
            standaloneBackend.initialize(embeddedRuntime.prepareRuntimeConfig(onProgress))
        }
        preferencesRepository.setRuntimeMode(RuntimeMode.STANDALONE_RND)
    }

    suspend fun clearAppSideCaches(): Long = embeddedRuntime.clearAppSideCaches()
}

class NarutamaApplication : Application() {
    lateinit var container: DevKitAppContainer
        private set
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = DevKitAppContainer(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && ::container.isInitialized) {
            appScope.launch {
                container.standaloneBackend.stopIdleGradleDaemons()
            }
        }
    }
}
