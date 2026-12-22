package id.narutama.devkit

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import id.narutama.devkit.core.designsystem.NarutamaDevKitTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: DevKitMainViewModel by viewModels { DevKitMainViewModel.Factory }
    private var installingPackage: String? = null
    private var installAwaitingPermission: Intent? = null

    private val debugInstaller = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val packageName = installingPackage ?: return@registerForActivityResult
        installingPackage = null

        val isCompanionPack = packageName.startsWith("id.narutama.devkit.pack.")
        val message = when (result.resultCode) {
            Activity.RESULT_OK -> if (isCompanionPack) {
                "Companion agent pack installed."
            } else {
                runCatching {
                    if (Build.VERSION.SDK_INT >= 33) {
                        val launch = packageManager.getLaunchIntentSenderForPackage(packageName)
                        startIntentSender(launch, null, 0, 0, 0)
                    } else {
                        val launch = packageManager.getLaunchIntentForPackage(packageName)
                            ?: error("No launcher activity")
                        startActivity(launch)
                    }
                }.exceptionOrNull()?.let { "APK installed, but $packageName could not be opened." }
            }
            Activity.RESULT_CANCELED -> if (isCompanionPack) "Companion pack install cancelled." else "Debug install cancelled."
            else -> if (isCompanionPack) "Android could not install the companion pack." else "Android could not install the debug APK."
        }
        vm.finishDebugInstall(message)
    }

    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val installer = installAwaitingPermission ?: return@registerForActivityResult
        installAwaitingPermission = null
        if (packageManager.canRequestPackageInstalls()) {
            launchDebugInstaller(installer)
        } else {
            installingPackage = null
            vm.finishDebugInstall("Allow Narutama to install apps to run a debug APK.")
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        handleGitLabOAuthCallback(intent)
        installingPackage = savedInstanceState?.getString("installingPackage")
        installAwaitingPermission = if (Build.VERSION.SDK_INT >= 33) {
            savedInstanceState?.getParcelable("installAwaitingPermission", Intent::class.java)
        } else {
            savedInstanceState?.getParcelable("installAwaitingPermission")
        }
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.recoverBuildIfNeeded()
                vm.refreshCompanionPacksAndAgents()
                vm.debugApkInstall.collect { request ->
                    if (request != null && installingPackage == null) {
                        installingPackage = request.packageName
                        if (packageManager.canRequestPackageInstalls()) {
                            launchDebugInstaller(request.intent)
                        } else {
                            installAwaitingPermission = request.intent
                            val settings = Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.fromParts("package", packageName, null)
                            )
                            runCatching { installPermission.launch(settings) }.onFailure {
                                installAwaitingPermission = null
                                launchDebugInstaller(request.intent)
                            }
                        }
                    }
                }
            }
        }

        setContent {
            val uiState by vm.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(Unit) {
                vm.platformIntents.collect { intent ->
                    runCatching { startActivity(intent) }
                }
            }

            NarutamaDevKitTheme(
                themeMode = uiState.preferences.themeMode,
                hapticsEnabled = uiState.preferences.hapticsEnabled
            ) {
                NarutamaAdaptiveAppShell(
                    uiState = uiState,
                    vm = vm,
                    gitBrowserAuth = (application as NarutamaApplication).container.gitBrowserAuth
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleGitLabOAuthCallback(intent)
    }

    private fun handleGitLabOAuthCallback(intent: Intent) {
        if (intent.action != ACTION_GITLAB_OAUTH_CALLBACK) return
        val callback = intent.dataString ?: return
        intent.data = null
        vm.completeGitLabCloneSignIn(callback)
    }

    private fun launchDebugInstaller(installer: Intent) {
        runCatching { debugInstaller.launch(installer) }.onFailure {
            installingPackage = null
            vm.finishDebugInstall("Could not open Android's APK installer.")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("installingPackage", installingPackage)
        outState.putParcelable("installAwaitingPermission", installAwaitingPermission)
    }
}
