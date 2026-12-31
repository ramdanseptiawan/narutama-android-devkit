package id.narutama.devkit

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.File
import java.io.IOException

class EmulatorPreviewActivity : Activity() {
    companion object {
        const val APK_NAME = "stagedApkName"
        private const val ORIGIN = "https://preview.narutama.invalid/"
        private val types = mapOf(
            "index.html" to "text/html",
            "preview.js" to "text/javascript",
            "device.js" to "text/javascript",
            "packs.json" to "application/json",
            "emudroid.wasm" to "application/wasm",
            "system.pack" to "application/octet-stream",
            "extra.pack" to "application/octet-stream",
            "preview.apk" to "application/vnd.android.package-archive"
        )
    }

    private var nativePreview: NativePreview? = null
    private var browser: WebView? = null
    private var staged: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val name = intent.getStringExtra(APK_NAME).orEmpty()
        if (!name.matches(Regex("install-[0-9]+[.]apk"))) return finish()
        val apk = File(cacheDir, "staged_apks/$name")
        staged = apk
        if (!apk.isFile) return finish()
        val executable = File(applicationInfo.nativeLibraryDir, "libemudroid_preview.so")
        if (executable.canExecute()) {
            android.app.AlertDialog.Builder(this)
                .setTitle("Preview in Emulator")
                .setMessage("Native runs the APK with network access on this phone. Use trusted APKs only.")
                .setPositiveButton("Native · Online") { _, _ ->
                    nativePreview = NativePreview(this, executable, apk) { showWeb(apk) }
                }
                .setNegativeButton("Web · Offline") { _, _ -> showWeb(apk) }
                .setOnCancelListener { finish() }
                .show()
        } else {
            showWeb(apk)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showWeb(apk: File) {
        nativePreview?.close()
        nativePreview = null
        if (WebView.getCurrentWebViewPackage() == null) {
            Toast.makeText(this, "Preview needs the staged APK and Android System WebView.", Toast.LENGTH_LONG).show()
            return finish()
        }
        val view = WebView(this)
        browser = view
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.toString() != ORIGIN + "index.html"

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val url = request.url.toString()
                if (request.method != "GET" || !url.startsWith(ORIGIN)) return denied()
                val path = url.removePrefix(ORIGIN)
                val mime = types[path] ?: return denied()
                return try {
                    val data = if (path == "preview.apk") apk.inputStream() else assets.open("emudroidlite/$path")
                    WebResourceResponse(mime, null, 200, "OK", mapOf("Cache-Control" to "no-store"), data)
                } catch (_: IOException) {
                    denied()
                }
            }

            private fun denied() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), null)
        }
        val frame = android.widget.FrameLayout(this).apply { addView(view) }
        frame.setOnApplyWindowInsetsListener { v, insets ->
            val edges = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            v.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        setContentView(frame)
        view.loadUrl(ORIGIN + "index.html")
    }

    override fun onDestroy() {
        nativePreview?.close()
        browser?.destroy()
        if (isFinishing) staged?.delete()
        super.onDestroy()
    }
}
