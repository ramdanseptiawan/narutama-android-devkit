package id.narutama.devkit

import android.app.Application
import id.narutama.devkit.core.database.NarutamaDatabase
import id.narutama.devkit.core.filesystem.WorkspaceExportAndInstaller
import id.narutama.devkit.core.model.RuntimeMode
import id.narutama.devkit.core.preferences.DevKitPreferencesRepository
import id.narutama.devkit.core.runtimeapi.RuntimeBackend
import id.narutama.devkit.core.runtimetermux.CompositeRuntimeBackend
import id.narutama.devkit.core.runtimetermux.SimulatedSandboxBackend
import id.narutama.devkit.core.runtimetermux.TermuxBridgeBackend
import id.narutama.devkit.core.runtimetermux.TermuxCompanionLauncher
import id.narutama.devkit.core.security.KeystorePairingVault

class DevKitAppContainer(application: Application) {
    val database = NarutamaDatabase(application)
    val preferencesRepository = DevKitPreferencesRepository(application)
    val pairingVault = KeystorePairingVault(application)
    val companionLauncher = TermuxCompanionLauncher(application)
    val exportAndInstaller = WorkspaceExportAndInstaller(application)
    internal val builds by lazy { BuildCoordinator(application, this) }
    internal val projectStorage by lazy { ProjectStorage(application, this) }
    internal val openAiAgentSettings by lazy { OpenAiAgentSettings(application) }

    private val companionSupport = if (BuildConfig.EMBEDDED_RUNTIME) null else SimulatedSandboxBackend(
        context = application,
        database = database,
        companionLauncher = companionLauncher
    )

    val termuxBridgeBackend = TermuxBridgeBackend(
        database = database,
        pairingVault = pairingVault,
        fallbackDelegate = companionSupport,
        embeddedRuntime = BuildConfig.EMBEDDED_RUNTIME
    )

    private val embeddedRuntime = if (BuildConfig.EMBEDDED_RUNTIME) EmbeddedRuntime(application) else null
    val usesEmbeddedRuntime: Boolean get() = embeddedRuntime != null

    val runtimeBackend: RuntimeBackend = if (usesEmbeddedRuntime) termuxBridgeBackend else CompositeRuntimeBackend(
        preferencesRepository = preferencesRepository,
        database = database,
        termuxBridgeBackend = termuxBridgeBackend,
        sandboxBackend = checkNotNull(companionSupport)
    )

    suspend fun prepareRuntime() {
        embeddedRuntime?.let {
            it.ensureStarted(termuxBridgeBackend)
            preferencesRepository.setRuntimeMode(RuntimeMode.STANDALONE_RND)
        }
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
