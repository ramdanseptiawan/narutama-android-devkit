package id.narutama.devkit

import android.app.Application
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.filesystem.WorkspaceExportAndInstaller
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.preferences.DevKitPreferencesRepository
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimetermux.DeviceTelemetryReader
import id.narutama.devkit.core.runtimetermux.standalone.StandaloneRuntimeBackend
import id.narutama.devkit.core.security.KeystorePairingVault

class DevKitAppContainer(application: Application) {
    val database = NarutamaDatabase(application)
    val preferencesRepository = DevKitPreferencesRepository(application)
    val pairingVault = KeystorePairingVault(application)
    val telemetryReader = DeviceTelemetryReader(application)
    val exportAndInstaller = WorkspaceExportAndInstaller(application)
    internal val builds by lazy { BuildCoordinator(application, this) }
    internal val projectStorage by lazy { ProjectStorage(application, this) }
    internal val openAiAgentSettings by lazy { OpenAiAgentSettings(application) }

    private val standaloneBackend = StandaloneRuntimeBackend(database = database)

    private val embeddedRuntime = EmbeddedRuntime(application)
    val runtimeBackend: RuntimeBackend = standaloneBackend

    suspend fun prepareRuntime() {
        if (!standaloneBackend.isInitialized()) {
            standaloneBackend.initialize(embeddedRuntime.prepareRuntimeConfig())
        }
        preferencesRepository.setRuntimeMode(RuntimeMode.STANDALONE_RND)
    }

    suspend fun clearAppSideCaches(): Long = embeddedRuntime.clearAppSideCaches()
}

class NarutamaApplication : Application() {
    lateinit var container: DevKitAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DevKitAppContainer(this)
    }
}
