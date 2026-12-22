package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.AgentPackInstallState
import id.narutama.devkit.core.security.CompanionPackKeyVault
import id.narutama.devkit.core.security.CompanionToolingPackVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Downloads pinned ARM64 AI CLI binaries directly from upstream, verifies SHA-256 and
 * 16 KB ELF alignment, packages them into an aligned companion APK using the bundled `aapt2`,
 * and signs the APK locally using the device's Keystore-backed PKCS12 key via `apksigner.jar`.
 */
class OnDeviceAgentPackBuilder(
    private val keyVault: CompanionPackKeyVault,
    private val workCacheDir: File,
    private val stagedApkDir: File
) {
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    data class BuildResult(
        val agentId: AgentId,
        val packageName: String,
        val signedApkFile: File,
        val version: String
    )

    suspend fun downloadAndBuildApk(
        agentId: AgentId,
        cfg: StandaloneRuntimeConfig,
        onProgress: (AgentPackInstallState) -> Unit
    ): BuildResult = withContext(Dispatchers.IO) {
        val recipe = AgentPackCatalog.recipeFor(agentId)
            ?: error("No downloadable pack recipe for ${agentId.displayName}.")

        fun report(phase: String, progress: Float? = null, detail: String? = null) {
            onProgress(AgentPackInstallState(agentId, phase, progress, detail, error = null, isWorking = true))
        }

        val downloadCache = File(workCacheDir, "downloads").apply { mkdirs() }
        val scratchDir = File(workCacheDir, "build-${agentId.id}-${System.currentTimeMillis()}").apply { mkdirs() }

        try {
            // 1. Download primary artifact (and glibc if needed) directly from upstream.
            val primaryFile = fetchVerifiedArtifact(
                artifact = recipe.primaryArtifact,
                cacheDir = downloadCache,
                label = recipe.entry.displayName
            ) { read, total ->
                val frac = if (total > 0) (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) * 0.55f else null
                report("Downloading ${recipe.entry.displayName}", frac, formatBytesProgress(read, total))
            }

            val glibcFile = if (recipe.requiresGlibc) {
                fetchVerifiedArtifact(
                    artifact = AgentPackCatalog.GLIBC_ARTIFACT,
                    cacheDir = downloadCache,
                    label = "glibc 2.44"
                ) { read, total ->
                    val frac = if (total > 0) 0.55f + (read.toFloat() / total.toFloat()).coerceIn(0f, 1f) * 0.05f else null
                    report("Downloading glibc 2.44 loader", frac, formatBytesProgress(read, total))
                }
            } else {
                null
            }

            currentCoroutineContext().ensureActive()
            report("Extracting & verifying 16 KB ELFs", 0.62f, "Checking ARM64 LOAD segment alignment")

            // 2. Extract and verify native libraries.
            val nativeStaging = File(scratchDir, "libs").apply { mkdirs() }
            val apkLibEntries = mutableListOf<AlignedApkBuilder.EntrySource>()

            fun stageVerifiedLib(soName: String, sourceFile: File) {
                AgentArchiveExtractor.verifyArm64Elf16Kb(sourceFile)
                apkLibEntries += AlignedApkBuilder.EntrySource.FileRef(
                    entryPath = "lib/arm64-v8a/$soName",
                    file = sourceFile,
                    stored = true,
                    alignment = AlignedApkBuilder.ELF_ALIGNMENT
                )
            }

            when (agentId) {
                AgentId.CODEX -> {
                    val codexOut = File(nativeStaging, "libnarutama_agent_codex.so")
                    val hostOut = File(nativeStaging, "libnarutama_agent_codex_code_mode_host.so")
                    val wanted = setOf("bin/codex", "bin/codex-code-mode-host", "codex-package.json")
                    AgentArchiveExtractor.openTarGz(primaryFile).use { tar ->
                        AgentArchiveExtractor.extractTarEntries(tar, wanted) { path, stream, _ ->
                            when (path) {
                                "bin/codex" -> copyStreamToFile(stream, codexOut)
                                "bin/codex-code-mode-host" -> copyStreamToFile(stream, hostOut)
                                "codex-package.json" -> {
                                    val dest = cfg.toolchainRoot.resolve("agents/codex/codex-package.json")
                                    dest.parentFile?.mkdirs()
                                    copyStreamToFile(stream, dest)
                                }
                            }
                        }
                    }
                    check(codexOut.isFile && hostOut.isFile) { "Codex archive is missing expected ARM64 binaries." }
                    stageVerifiedLib(codexOut.name, codexOut)
                    stageVerifiedLib(hostOut.name, hostOut)
                }
                AgentId.CLAUDE_CODE -> {
                    val claudeOut = File(nativeStaging, "libnarutama_agent_claude_engine.so")
                    primaryFile.copyTo(claudeOut, overwrite = true)
                    stageVerifiedLib(claudeOut.name, claudeOut)
                }
                AgentId.ANTIGRAVITY -> {
                    val agyOut = File(nativeStaging, "libnarutama_agent_agy_engine.so")
                    AgentArchiveExtractor.openTarGz(primaryFile).use { tar ->
                        AgentArchiveExtractor.extractTarEntries(tar, setOf("agy.va39")) { _, stream, _ ->
                            copyStreamToFile(stream, agyOut)
                        }
                    }
                    check(agyOut.isFile) { "Antigravity archive is missing agy.va39." }
                    stageVerifiedLib(agyOut.name, agyOut)
                }
                else -> error("Unsupported on-device agent pack: ${agentId.id}")
            }

            if (glibcFile != null) {
                report("Patching glibc 2.44 resolver paths", 0.68f, "Redirecting resolv.conf & nsswitch.conf to FDs")
                val (memberName, dataTarBytes) = AgentArchiveExtractor.readArMember(glibcFile, "data.tar")
                val wantedGlibc = AgentPackCatalog.GLIBC_LIBRARIES
                    .associateBy { "${AgentPackCatalog.GLIBC_ARCHIVE_ROOT}/$it" }
                val extractedCount = mutableSetOf<String>()
                AgentArchiveExtractor.openCompressedTar(memberName, dataTarBytes).use { tar ->
                    AgentArchiveExtractor.extractTarEntries(tar, wantedGlibc.keys) { path, stream, _ ->
                        val libName = wantedGlibc.getValue(path)
                        val outFile = File(nativeStaging, "libnarutama_agent_glibc_$libName.so")
                        if (libName == "libc.so.6") {
                            val patched = AgentArchiveExtractor.patchGlibcLibc(stream.readBytes())
                            outFile.writeBytes(patched)
                        } else {
                            copyStreamToFile(stream, outFile)
                        }
                        extractedCount += libName
                        stageVerifiedLib(outFile.name, outFile)
                    }
                }
                check(extractedCount.size == AgentPackCatalog.GLIBC_LIBRARIES.size) {
                    "glibc archive missing libraries: ${AgentPackCatalog.GLIBC_LIBRARIES - extractedCount}"
                }
            }

            currentCoroutineContext().ensureActive()
            report("Compiling companion manifest", 0.72f, recipe.entry.packageName)

            // 3. Compile minimal AndroidManifest.xml with bundled aapt2.
            val baseEntries = compileMinimalManifestEntries(
                scratchDir = scratchDir,
                cfg = cfg,
                packageName = recipe.entry.packageName,
                label = "${recipe.entry.displayName} Pack",
                versionCode = recipe.versionCode,
                versionName = recipe.entry.version
            )

            // 4. Write 16 KB-aligned unsigned APK (streaming, low RAM).
            val unsignedApk = File(scratchDir, "${agentId.id}-unsigned.apk")
            AlignedApkBuilder.writeAlignedApk(unsignedApk, baseEntries + apkLibEntries) { written, total ->
                val frac = if (total > 0) 0.74f + (written.toFloat() / total.toFloat()).coerceIn(0f, 1f) * 0.14f else null
                report("Packaging 16 KB-aligned APK", frac, formatBytesProgress(written, total))
            }

            currentCoroutineContext().ensureActive()
            report("Signing companion APK locally", 0.90f, "Using device-local Keystore-backed key")

            // 5. Ensure device-local signing key exists and sign via bundled apksigner.jar.
            stagedApkDir.mkdirs()
            val signedApk = File(stagedApkDir, "narutama-pack-${agentId.id}.apk")
            signedApk.delete()
            val storedKey = getOrCreateLocalSigningKey(cfg)
            signWithApksigner(unsignedApk, signedApk, storedKey, cfg)

            // Free large downloaded primary archive now that APK is built (keep tiny glibc.deb cached).
            primaryFile.delete()

            report("Ready to install", 1.0f, "Tap Install in the Android system dialog")
            BuildResult(
                agentId = agentId,
                packageName = recipe.entry.packageName,
                signedApkFile = signedApk,
                version = recipe.entry.version
            )
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    private suspend fun fetchVerifiedArtifact(
        artifact: AgentPackCatalog.PinnedArtifact,
        cacheDir: File,
        label: String,
        onBytes: (read: Long, total: Long) -> Unit
    ): File {
        AgentPackCatalog.requireHttpsUrl(artifact.url)
        val cached = File(cacheDir, artifact.cacheFileName)
        if (cached.isFile && sha256File(cached).equals(artifact.sha256Hex, ignoreCase = true)) {
            onBytes(cached.length(), cached.length())
            return cached
        }

        val part = File(cacheDir, "${artifact.cacheFileName}.part")
        part.delete()
        try {
            var currentUrl = artifact.url
            var redirects = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                AgentPackCatalog.requireHttpsUrl(currentUrl)
                val request = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "Narutama-Android-DevKit/1.0")
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    if (code in 301..308) {
                        val location = response.header("Location") ?: error("Redirect without Location for $label.")
                        require(++redirects <= 10) { "Too many redirects downloading $label." }
                        currentUrl = java.net.URI(currentUrl).resolve(location).toString()
                    } else if (response.isSuccessful) {
                        val body = response.body ?: error("Empty HTTP response downloading $label.")
                        val total = body.contentLength()
                        val digest = MessageDigest.getInstance("SHA-256")
                        var readTotal = 0L
                        var lastReport = 0L
                        val buf = ByteArray(256 * 1024)
                        BufferedOutputStream(FileOutputStream(part), buf.size).use { out ->
                            body.byteStream().use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    digest.update(buf, 0, n)
                                    out.write(buf, 0, n)
                                    readTotal += n
                                    if (readTotal - lastReport >= 512 * 1024 || readTotal == total) {
                                        lastReport = readTotal
                                        onBytes(readTotal, total)
                                    }
                                }
                            }
                        }
                        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                        check(actualSha.equals(artifact.sha256Hex, ignoreCase = true)) {
                            "SHA-256 mismatch for $label (expected ${artifact.sha256Hex.take(12)}…, got ${actualSha.take(12)}…)."
                        }
                        check(part.renameTo(cached)) { "Failed to move verified download for $label." }
                        return cached
                    } else {
                        error("HTTP $code while downloading $label from upstream.")
                    }
                }
            }
        } finally {
            part.delete()
        }
    }

    private fun compileMinimalManifestEntries(
        scratchDir: File,
        cfg: StandaloneRuntimeConfig,
        packageName: String,
        label: String,
        versionCode: Int,
        versionName: String
    ): List<AlignedApkBuilder.EntrySource> {
        val aapt2 = listOf(
            cfg.nativeDir.resolve("libnarutama_aapt2.so"),
            cfg.toolchainRoot.resolve("bin/aapt2")
        ).firstOrNull { it.isFile } ?: error("Bundled aapt2 binary is missing.")

        val androidJar = findAndroidJar(cfg.sdkDir)
            ?: error("Bundled android.jar is missing in ${cfg.sdkDir.path}.")

        val manifestXml = File(scratchDir, "AndroidManifest.xml")
        val escapedLabel = label.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        manifestXml.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="$packageName"
                android:versionCode="$versionCode"
                android:versionName="$versionName">
                <uses-sdk android:minSdkVersion="31" android:targetSdkVersion="36" />
                <application
                    android:hasCode="false"
                    android:extractNativeLibs="true"
                    android:allowBackup="false"
                    android:label="$escapedLabel" />
            </manifest>
            """.trimIndent() + "\n"
        )

        val baseApk = File(scratchDir, "base.apk")
        val (rc, stdout, stderr) = StandaloneUtils.runCommand(
            listOf(
                aapt2.absolutePath, "link",
                "-o", baseApk.absolutePath,
                "--manifest", manifestXml.absolutePath,
                "-I", androidJar.absolutePath,
                "--min-sdk-version", "31",
                "--target-sdk-version", "36"
            ),
            scratchDir,
            cfg.env,
            60
        )
        check(rc == 0 && baseApk.isFile) {
            "aapt2 failed to compile companion manifest (rc=$rc): ${(stderr.ifBlank { stdout }).take(300)}"
        }

        val entries = mutableListOf<AlignedApkBuilder.EntrySource>()
        ZipFile(baseApk).use { zip ->
            for (e in zip.entries().asSequence()) {
                if (e.isDirectory) continue
                val bytes = zip.getInputStream(e).use { it.readBytes() }
                val isArsc = e.name == "resources.arsc"
                entries += AlignedApkBuilder.EntrySource.Bytes(
                    entryPath = e.name,
                    data = bytes,
                    stored = isArsc,
                    alignment = AlignedApkBuilder.DEFAULT_ALIGNMENT
                )
            }
        }
        return entries
    }

    private fun getOrCreateLocalSigningKey(cfg: StandaloneRuntimeConfig): CompanionPackKeyVault.StoredKey {
        keyVault.read()?.let { return it }

        val keytool = cfg.javaHomeDir.resolve("bin/keytool")
        check(keytool.isFile) { "Bundled keytool is missing at ${keytool.path}." }

        val randomBytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val password = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
        val alias = "narutama-pack"
        val tmpP12 = File.createTempFile("narutama-pack-ks-", ".p12", cfg.stateDir)
        tmpP12.delete() // keytool creates it fresh.
        try {
            val env = cfg.env.toMutableMap().apply {
                put("NARUTAMA_PACK_KS_PASS", password)
            }
            val (rc, stdout, stderr) = StandaloneUtils.runCommand(
                listOf(
                    keytool.absolutePath, "-genkeypair",
                    "-v",
                    "-keystore", tmpP12.absolutePath,
                    "-storetype", "PKCS12",
                    "-storepass:env", "NARUTAMA_PACK_KS_PASS",
                    "-keypass:env", "NARUTAMA_PACK_KS_PASS",
                    "-alias", alias,
                    "-keyalg", "RSA",
                    "-keysize", "2048",
                    "-validity", "10000",
                    "-dname", "CN=Narutama Local Pack, O=Narutama, C=ID"
                ),
                cfg.stateDir,
                env,
                60
            )
            check(rc == 0 && tmpP12.isFile) {
                "Failed to generate local companion signing key (rc=$rc): ${(stderr.ifBlank { stdout }).take(240)}"
            }
            val p12Bytes = tmpP12.readBytes()
            val certSha = extractCertSha256(p12Bytes, password, alias)
            val stored = CompanionPackKeyVault.StoredKey(
                keyStoreBase64 = Base64.getEncoder().encodeToString(p12Bytes),
                password = password,
                alias = alias,
                certSha256Hex = certSha
            )
            keyVault.store(stored)
            return stored
        } finally {
            tmpP12.delete()
        }
    }

    private fun extractCertSha256(p12Bytes: ByteArray, password: String, alias: String): String {
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(ByteArrayInputStream(p12Bytes), password.toCharArray())
        val cert = ks.getCertificate(alias) as? X509Certificate
            ?: error("Missing X509 certificate in generated companion keystore.")
        return CompanionToolingPackVerifier.sha256Hex(cert.encoded)
    }

    private fun signWithApksigner(
        unsignedApk: File,
        signedApk: File,
        key: CompanionPackKeyVault.StoredKey,
        cfg: StandaloneRuntimeConfig
    ) {
        val apksigner = findApksignerJar(cfg.sdkDir)
            ?: error("Bundled apksigner.jar is missing in ${cfg.sdkDir.path}/build-tools.")
        val javaBin = cfg.javaHomeDir.resolve("bin/java")
        check(javaBin.isFile) { "Bundled java binary is missing." }

        val tmpKs = File.createTempFile("narutama-pack-sign-", ".p12", cfg.stateDir)
        try {
            val raw = Base64.getDecoder().decode(key.keyStoreBase64)
            try {
                tmpKs.writeBytes(raw)
            } finally {
                raw.fill(0)
            }
            val env = cfg.env.toMutableMap().apply {
                put("NARUTAMA_PACK_KS_PASS", key.password)
            }
            val (rc, stdout, stderr) = StandaloneUtils.runCommand(
                listOf(
                    javaBin.absolutePath, "-Xmx512m",
                    "-cp", apksigner.absolutePath, "com.android.apksigner.ApkSignerTool",
                    "sign",
                    "--ks", tmpKs.absolutePath,
                    "--ks-type", "PKCS12",
                    "--ks-key-alias", key.alias,
                    "--ks-pass", "env:NARUTAMA_PACK_KS_PASS",
                    "--key-pass", "env:NARUTAMA_PACK_KS_PASS",
                    "--v4-signing-enabled", "false",
                    "--out", signedApk.absolutePath,
                    unsignedApk.absolutePath
                ),
                cfg.stateDir,
                env,
                240
            )
            check(rc == 0 && signedApk.isFile) {
                "apksigner failed (rc=$rc): ${(stderr.ifBlank { stdout }).take(240)}"
            }
        } finally {
            tmpKs.delete()
        }
    }

    private fun findApksignerJar(sdkDir: File): File? =
        File(sdkDir, "build-tools").listFiles().orEmpty()
            .filter { it.resolve("lib/apksigner.jar").isFile }
            .maxByOrNull { it.name }
            ?.resolve("lib/apksigner.jar")

    private fun findAndroidJar(sdkDir: File): File? =
        File(sdkDir, "platforms").listFiles().orEmpty()
            .filter { it.resolve("android.jar").isFile }
            .maxByOrNull { it.name }
            ?.resolve("android.jar")

    private fun copyStreamToFile(input: java.io.InputStream, dest: File) {
        dest.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(dest), 256 * 1024).use { out ->
            input.copyTo(out, 256 * 1024)
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun formatBytesProgress(read: Long, total: Long): String {
        val readMb = read / (1024 * 1024)
        return if (total > 0) "$readMb / ${total / (1024 * 1024)} MB" else "$readMb MB"
    }
}
