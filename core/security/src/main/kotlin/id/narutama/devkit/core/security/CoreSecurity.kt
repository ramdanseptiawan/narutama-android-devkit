package id.narutama.devkit.core.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import id.narutama.devkit.core.common.SafePathValidator
import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.model.DevKitException
import id.narutama.devkit.core.model.StandaloneGateCheck
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.net.URI
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Hardware/Keystore-backed AES-256-GCM vault for local bridge pairing tokens.
 * Plaintext secrets are never persisted in SQLite, DataStore, or logs (NFR-07).
 */
class KeystorePairingVault(
    context: Context,
    private val keyAlias: String = "narutama_bridge_token_aes256",
    storeName: String = "narutama_pairing_vault"
) {
    private val prefs = context.applicationContext.getSharedPreferences(
        storeName,
        Context.MODE_PRIVATE
    )

    @Synchronized
    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun storeToken(connectionId: String, rawToken: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(rawToken.toByteArray(Charsets.UTF_8))
        val combined = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit { putString("token_$connectionId", combined) }
    }

    fun readToken(connectionId: String): String? {
        val stored = prefs.getString("token_$connectionId", null) ?: return null
        val parts = stored.split(':')
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ciphertext = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    fun revokeToken(connectionId: String) {
        prefs.edit { remove("token_$connectionId") }
    }

    fun revokeAll() {
        prefs.edit { clear() }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * Keystore-backed Git HTTPS Personal Access Token (PAT) & Ed25519 SSH key manager (IDE-06).
 * Tokens are stored encrypted via Android Keystore AES-256-GCM and supplied to `git`
 * through repository-scoped HTTPS configuration in the Git process environment.
 */
class GitCredentialVault(private val context: Context, private val browserAuth: GitBrowserAuth? = null) {
    private val patVault = KeystorePairingVault(
        context = context,
        keyAlias = "narutama_git_pat_aes256",
        storeName = "narutama_git_credentials"
    )

    val sshDir: File
        get() = File(context.filesDir, "narutama-ssh").apply { mkdirs() }

    val sshPrivateKeyFile: File get() = File(sshDir, "id_ed25519")
    val sshPublicKeyFile: File get() = File(sshDir, "id_ed25519.pub")

    fun normalizeHost(urlOrHost: String): String {
        val trimmed = urlOrHost.trim()
        if (trimmed.isEmpty()) return "default"
        if (trimmed.startsWith("git@")) {
            return trimmed.removePrefix("git@").substringBefore(':').lowercase()
        }
        return runCatching {
            java.net.URI(trimmed).host?.lowercase()
        }.getOrNull() ?: trimmed.substringBefore('/').lowercase()
    }

    fun storePatForUrl(urlOrHost: String, token: String) {
        val host = normalizeHost(urlOrHost)
        val clean = token.trim()
        if (clean.isEmpty()) return
        patVault.storeToken("pat_$host", clean)
    }

    private fun readPatForUrl(url: String): String? = patVault.readToken("pat_${normalizeHost(url)}")

    fun revokePatForHost(urlOrHost: String) {
        patVault.revokeToken("pat_${normalizeHost(urlOrHost)}")
    }

    fun readSshPublicKey(): String? =
        sshPublicKeyFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()?.takeIf { it.isNotEmpty() }

    fun buildGitAuthEnv(
        remoteUrl: String?,
        explicitToken: String?,
        sshBinaryPath: String?,
        forPush: Boolean = false
    ): Map<String, String> {
        val env = linkedMapOf<String, String>()
        env["GIT_TERMINAL_PROMPT"] = "0"
        val httpsRemote = remoteUrl?.let(::gitHttpsAuthUri)
        if (httpsRemote != null) {
            val enteredPat = explicitToken?.trim()?.takeIf(String::isNotEmpty)
            val provider = GitOAuthProvider.forHost(httpsRemote.host)
                ?.takeIf { httpsRemote.port == -1 || httpsRemote.port == 443 }
            val canUseOAuth = provider != null && !(forPush && provider == GitOAuthProvider.GITLAB)
            val oauthToken = if (enteredPat == null && canUseOAuth && provider != null) {
                browserAuth?.accessToken(provider)
            } else null
            val token = enteredPat ?: oauthToken ?: readPatForUrl(httpsRemote.host)
            if (token == null && forPush && provider == GitOAuthProvider.GITLAB && browserAuth?.hasSession(provider) == true) {
                error("GitLab browser sign-in grants read access. Enter a PAT with write_repository to push.")
            }
            val username = if (oauthToken != null && provider != null) provider.gitUsername else "oauth2"
            env.putAll(gitHttpsAuthConfig(httpsRemote, token, username))
        }
        if (sshPrivateKeyFile.isFile) {
            val sshBin = sshBinaryPath?.takeIf { File(it).isFile } ?: "ssh"
            val knownHosts = File(sshDir, "known_hosts").absolutePath
            env["GIT_SSH_COMMAND"] =
                "${shellSingleQuote(sshBin)} -i ${shellSingleQuote(sshPrivateKeyFile.absolutePath)} -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile=${shellSingleQuote(knownHosts)}"
        }
        return env
    }

    private fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\"'\"'") + "'"
}

internal fun gitHttpsAuthUri(url: String): URI? =
    runCatching { URI(url) }.getOrNull()?.takeIf {
        it.scheme.equals("https", ignoreCase = true) &&
            it.host != null && it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null
    }

internal fun gitHttpsAuthConfig(remote: URI, token: String?, username: String = "oauth2"): Map<String, String> {
    if (token.isNullOrBlank()) return emptyMap()
    return mapOf(
        "GIT_CONFIG_COUNT" to "1",
        "GIT_CONFIG_KEY_0" to "http.${remote.toASCIIString().trimEnd('/')}.extraHeader",
        "GIT_CONFIG_VALUE_0" to "Authorization: ${Credentials.basic(username, token, Charsets.UTF_8)}",
        "GIT_TRACE_REDACT" to "1"
    )
}

/**
 * Builds a loopback-only OkHttpClient that enforces strict SHA-256 certificate fingerprint
 * pinning for `127.0.0.1` without weakening global TLS verification (architecture.md §7.1).
 */
object PinnedLoopbackTls {
    fun normalizeFingerprint(fingerprint: String): String =
        fingerprint.trim().lowercase().replace(":", "").replace("sha256/", "")

    fun validateLoopbackEndpoint(endpoint: String): Pair<String, Int> {
        val cleaned = endpoint.trim().removePrefix("https://")
        val host = cleaned.substringBefore(':')
        val port = cleaned.substringAfter(':', "").substringBefore('/').toIntOrNull()
        if (host != "127.0.0.1" || port == null || port !in 1024..65535) {
            throw DevKitException.SecurityViolationException(
                "Bridge endpoint must bind strictly to 127.0.0.1:<1024..65535>, got '$endpoint'."
            )
        }
        return host to port
    }

    fun trustManager(expectedCertSha256Hex: String): X509TrustManager {
        val normalizedExpected = normalizeFingerprint(expectedCertSha256Hex)
        require(normalizedExpected.matches(Regex("[0-9a-f]{64}"))) {
            "Expected 64-char hex SHA-256 certificate fingerprint."
        }

        @SuppressLint("CustomX509TrustManager")
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client authentication is not supported by client trust manager.")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                if (chain.isNullOrEmpty()) {
                    throw CertificateException("Empty loopback server certificate chain.")
                }
                val leaf = chain[0]
                leaf.checkValidity()
                val actualHex = Sha256Hasher.sha256Hex(leaf.encoded)
                if (!actualHex.equals(normalizedExpected, ignoreCase = true)) {
                    throw CertificateException(
                        "Pinned TLS fingerprint mismatch! Expected $normalizedExpected, observed $actualHex."
                    )
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    fun buildPinnedClient(expectedCertSha256Hex: String): OkHttpClient {
        val trustManager = trustManager(expectedCertSha256Hex)
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf(trustManager), SecureRandom())

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { hostname, _ -> hostname == "127.0.0.1" }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * Guards SAF ZIP extraction against Zip-Slip traversal, duplicate collisions,
 * entry count bombs, and decompression ratio bombs (prd.md PRJ-02; architecture.md §8).
 */
object ArchiveSecurityValidator {
    const val DEFAULT_MAX_ENTRIES = 20_000
    const val DEFAULT_MAX_UNCOMPRESSED_BYTES = 1024L * 1024L * 1024L // 1 GiB
    const val MAX_COMPRESSION_RATIO = 100L
    private const val RATIO_THRESHOLD_BYTES = 1024L * 1024L // 1 MiB

    data class ExtractedArchiveSummary(
        val fileCount: Int,
        val totalBytes: Long
    )

    fun extractValidatedZip(
        zipInput: InputStream,
        stagingDir: File,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        maxUncompressedBytes: Long = DEFAULT_MAX_UNCOMPRESSED_BYTES
    ): ExtractedArchiveSummary {
        stagingDir.mkdirs()
        val canonicalRoot = stagingDir.canonicalFile
        val seenPaths = hashSetOf<String>()
        var entryCount = 0
        var totalUncompressed = 0L
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(zipInput).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > maxEntries) {
                    throw DevKitException.SecurityViolationException(
                        "Archive rejected: exceeds $maxEntries entries cap."
                    )
                }

                val normalizedRel = SafePathValidator.normalizeRelativePath(entry.name)
                if (normalizedRel.isEmpty()) {
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }

                val collisionKey = normalizedRel.lowercase()
                if (!entry.isDirectory && !seenPaths.add(collisionKey)) {
                    throw DevKitException.SecurityViolationException(
                        "Archive rejected: colliding/duplicate entry '$normalizedRel'."
                    )
                }

                val destFile = File(canonicalRoot, normalizedRel).canonicalFile
                if (!destFile.path.startsWith(canonicalRoot.path + File.separator) && destFile != canonicalRoot) {
                    throw DevKitException.SecurityViolationException(
                        "Zip-Slip traversal blocked for entry '${entry.name}'."
                    )
                }

                if (entry.isDirectory) {
                    destFile.mkdirs()
                } else {
                    destFile.parentFile?.mkdirs()
                    var entryBytes = 0L
                    destFile.outputStream().use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            entryBytes += read
                            totalUncompressed += read
                            if (totalUncompressed > maxUncompressedBytes) {
                                throw DevKitException.SecurityViolationException(
                                    "Archive bomb blocked: uncompressed bytes exceeded ${maxUncompressedBytes / (1024 * 1024)} MiB."
                                )
                            }
                            val compressedSize = entry.compressedSize
                            if (compressedSize > 0 && entryBytes > RATIO_THRESHOLD_BYTES) {
                                val ratio = entryBytes / compressedSize
                                if (ratio > MAX_COMPRESSION_RATIO) {
                                    throw DevKitException.SecurityViolationException(
                                        "Archive bomb blocked: suspicious compression ratio (${ratio}:1) on '$normalizedRel'."
                                    )
                                }
                            }
                            out.write(buffer, 0, read)
                        }
                    }
                }

                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return ExtractedArchiveSummary(fileCount = seenPaths.size, totalBytes = totalUncompressed)
    }
}

/**
 * Evaluates V1.0 Standalone Runtime R&D gates truthfully against modern Android OS
 * restrictions, licensing, and distribution policy (prd.md §6 V1.0; architecture.md §19).
 */
object StandaloneRuntimeEvaluator {
    fun evaluateCurrentHost(context: Context): List<StandaloneGateCheck> {
        val targetSdk = context.applicationInfo.targetSdkVersion
        val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
        val arm64 = Build.SUPPORTED_64_BIT_ABIS.any { it == "arm64-v8a" }

        return listOf(
            StandaloneGateCheck(
                id = "RND-01",
                title = "ARM64 Host ABI Compatibility",
                passed = arm64,
                statusBadge = if (arm64) "PASS (arm64-v8a)" else "UNSUPPORTED ABI",
                technicalFinding = if (arm64) {
                    "64-bit ARMv8 ABI confirmed (${Build.SUPPORTED_ABIS.joinToString()})."
                } else {
                    "Host lacks arm64-v8a support; ARM64 AAPT2 and native CLI ports cannot run natively."
                }
            ),
            StandaloneGateCheck(
                id = "RND-02",
                title = "Modern Target SDK W^X Exec Policy (API 29+)",
                passed = false,
                statusBadge = "OS BLOCKED (targetSdk=$targetSdk)",
                technicalFinding = "Android 10+ SELinux denies execve() on downloaded binaries in writable filesDir for targetSdk >= 29. Lowering targetSdk is forbidden by ADR-010; Companion Termux remains the compliant V1.0 execution path."
            ),
            StandaloneGateCheck(
                id = "RND-03",
                title = "Install-Time Native Library Packaging (${nativeLibDir.name})",
                passed = true,
                statusBadge = "FEASIBLE FOR BRIDGE/JNI",
                technicalFinding = "APK-packaged read-only .so binaries under nativeLibraryDir are executable, suitable for future embedded terminal JNI, but cannot dynamically install JDK/SDK/AI CLI updates."
            ),
            StandaloneGateCheck(
                id = "RND-04",
                title = "GPLv3 & Third-Party CLI Redistribution Gate",
                passed = false,
                statusBadge = "COMPANION RETAINED",
                technicalFinding = "Termux GPLv3 and proprietary AI CLI binaries (Codex/Claude/Antigravity) prohibit unauthorized binary bundling. Independent Companion APK + user-directed Termux runtime passes V1.0 compliance."
            )
        )
    }
}
