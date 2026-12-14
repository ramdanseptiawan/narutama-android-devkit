package id.narutama.devkit

import android.app.Application
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.filesystem.WorkspaceExportAndInstaller
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.preferences.DevKitPreferencesRepository
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimetermux.EmbeddedBridgeBackend
import id.narutama.devkit.core.runtimetermux.DeviceTelemetryReader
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

    private val embeddedBridgeBackend = EmbeddedBridgeBackend(
        database = database,
        pairingVault = pairingVault
    )

    private val embeddedRuntime = EmbeddedRuntime(application)
    val runtimeBackend: RuntimeBackend = embeddedBridgeBackend

    suspend fun prepareRuntime() {
        embeddedRuntime.ensureStarted(embeddedBridgeBackend)
        preferencesRepository.setRuntimeMode(RuntimeMode.STANDALONE_RND)
    }
}

class NarutamaApplication : Application() {
    lateinit var container: DevKitAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = DevKitAppContainer(this)
    }
}
