package id.narutama.devkit.core.security

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

enum class GitOAuthProvider(
    val label: String,
    internal val host: String,
    internal val tokenPath: String,
    internal val scope: String,
    internal val gitUsername: String
) {
    GITHUB("GitHub", "github.com", "/login/oauth/access_token", "repo", "x-access-token"),
    GITLAB("GitLab", "gitlab.com", "/oauth/token", "read_repository", "oauth2");

    companion object {
        fun forHost(host: String?): GitOAuthProvider? = entries.firstOrNull { it.host.equals(host, ignoreCase = true) }
    }
}

class GitDeviceAuthorization internal constructor(
    val userCode: String,
    val browserUrl: String,
    internal val deviceCode: String,
    internal val intervalSeconds: Int,
    internal val expiresInSeconds: Int
)

const val GITLAB_OAUTH_REDIRECT_URI = "id.narutama.devkit.standalone://git-oauth/gitlab"

class GitLabAuthorization internal constructor(
    val browserUrl: String,
    internal val state: String,
    internal val verifier: String,
    internal val expiresAtNanos: Long
) {
    fun acceptsCallback(url: String): Boolean = callbackParameters(url)?.get("state") == state

    internal fun codeFromCallback(url: String): String {
        val params = callbackParameters(url)?.takeIf { it["state"] == state }
            ?: error("GitLab returned an invalid sign-in response.")
        if (System.nanoTime() - expiresAtNanos >= 0) error("GitLab sign-in expired. Try cloning again.")
        if (params["error"] == "access_denied") error("GitLab sign-in was declined.")
        return params["code"]?.takeIf { it.isNotBlank() && "error" !in params }
            ?: error("GitLab could not complete sign-in.")
    }

    private fun callbackParameters(url: String): Map<String, String>? = runCatching {
        val uri = URI(url)
        require(uri.scheme == "id.narutama.devkit.standalone" && uri.rawAuthority == "git-oauth" &&
            uri.rawPath == "/gitlab" && uri.rawFragment == null)
        val params = linkedMapOf<String, String>()
        requireNotNull(uri.rawQuery).split('&').forEach { field ->
            val name = URLDecoder.decode(field.substringBefore('='), Charsets.UTF_8.name())
            val value = URLDecoder.decode(field.substringAfter('=', ""), Charsets.UTF_8.name())
            require(params.put(name, value) == null)
        }
        params
    }.getOrNull()
}

class GitBrowserAuth(context: Context, githubClientId: String, gitlabClientId: String) {
    private val clientIds = mapOf(GitOAuthProvider.GITHUB to githubClientId, GitOAuthProvider.GITLAB to gitlabClientId)
    private val vault = KeystorePairingVault(context, "narutama_git_oauth_aes256", "narutama_git_oauth")
    private val client = GitOAuthClient()

    fun isConfigured(provider: GitOAuthProvider): Boolean = !clientIds[provider].isNullOrBlank()

    fun beginGitLabAuthorization(): GitLabAuthorization? =
        clientIds[GitOAuthProvider.GITLAB]?.takeIf(String::isNotBlank)?.let(client::startGitLab)

    suspend fun completeGitLabAuthorization(authorization: GitLabAuthorization, callback: String) {
        val clientId = requireNotNull(clientIds[GitOAuthProvider.GITLAB]?.takeIf(String::isNotBlank))
        val code = authorization.codeFromCallback(callback)
        withContext(Dispatchers.IO) {
            val credential = client.exchangeGitLabCode(clientId, authorization, code)
            synchronized(this@GitBrowserAuth) { save(GitOAuthProvider.GITLAB, credential) }
        }
    }

    suspend fun authorizeGitHub(onCode: (GitDeviceAuthorization) -> Unit) {
        val provider = GitOAuthProvider.GITHUB
        val clientId = requireNotNull(clientIds[provider]?.takeIf(String::isNotBlank))
        val device = withContext(Dispatchers.IO) { client.startGitHub(clientId) }
        onCode(device)
        val token = client.awaitToken(provider, clientId, device)
        withContext(Dispatchers.IO) {
            synchronized(this@GitBrowserAuth) { save(provider, token) }
        }
    }

    fun hasSession(provider: GitOAuthProvider): Boolean = read(provider)?.let {
        it.expiresAt > System.currentTimeMillis() || it.refreshToken != null
    } == true

    @Synchronized
    fun disconnect(provider: GitOAuthProvider) {
        vault.revokeToken(provider.host)
    }

    @Synchronized
    internal fun accessToken(provider: GitOAuthProvider): String? {
        val clientId = clientIds[provider]?.takeIf(String::isNotBlank) ?: return null
        val current = read(provider) ?: return null
        if (current.expiresAt > System.currentTimeMillis() + 30_000) return current.accessToken
        val refreshToken = current.refreshToken ?: return null
        val response = client.refresh(provider, clientId, refreshToken)
        if (response.error in listOf("invalid_grant", "bad_refresh_token")) {
            disconnect(provider)
            return null
        }
        return response.credential(provider).also { save(provider, it) }.accessToken
    }

    private fun read(provider: GitOAuthProvider): GitOAuthCredential? =
        vault.readToken(provider.host)?.let { raw ->
            runCatching { Json.decodeFromString<GitOAuthCredential>(raw) }.getOrNull()
        }

    private fun save(provider: GitOAuthProvider, credential: GitOAuthCredential) {
        vault.storeToken(provider.host, Json.encodeToString(credential))
    }
}

@Serializable
internal class GitOAuthCredential(val accessToken: String, val refreshToken: String?, val expiresAt: Long)

internal class GitOAuthClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    fun startGitLab(clientId: String): GitLabAuthorization {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val state = encoder.encodeToString(ByteArray(32).also(secureRandom::nextBytes))
        val verifier = encoder.encodeToString(ByteArray(32).also(secureRandom::nextBytes))
        val challenge = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val url = "https://gitlab.com/oauth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", GITLAB_OAUTH_REDIRECT_URI)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", GitOAuthProvider.GITLAB.scope)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", challenge)
            .addQueryParameter("code_challenge_method", "S256")
            .build()
        return GitLabAuthorization(url.toString(), state, verifier, System.nanoTime() + TimeUnit.MINUTES.toNanos(10))
    }

    fun exchangeGitLabCode(clientId: String, authorization: GitLabAuthorization, code: String): GitOAuthCredential {
        val provider = GitOAuthProvider.GITLAB
        return post(
            provider, provider.tokenPath, "client_id" to clientId, "code" to code,
            "grant_type" to "authorization_code", "redirect_uri" to GITLAB_OAUTH_REDIRECT_URI,
            "code_verifier" to authorization.verifier
        ).credential(provider)
    }

    fun startGitHub(clientId: String): GitDeviceAuthorization {
        val provider = GitOAuthProvider.GITHUB
        val response = post(provider, "/login/device/code", "client_id" to clientId, "scope" to provider.scope)
        val rawUrl = response.verificationUrl?.toHttpUrlOrNull()
        if (rawUrl == null || !rawUrl.isHttps || rawUrl.host != provider.host || rawUrl.port != 443 ||
            rawUrl.username.isNotEmpty() || rawUrl.password.isNotEmpty() ||
            response.deviceCode.isNullOrBlank() || response.userCode.isNullOrBlank() ||
            response.expiresIn !in 1..3600
        ) {
            throw response.failure(provider)
        }
        return GitDeviceAuthorization(
            response.userCode,
            rawUrl.toString(),
            response.deviceCode,
            response.interval.coerceIn(1, 3600),
            response.expiresIn
        )
    }

    suspend fun awaitToken(
        provider: GitOAuthProvider,
        clientId: String,
        device: GitDeviceAuthorization
    ): GitOAuthCredential = withTimeoutOrNull(device.expiresInSeconds * 1_000L) {
        var interval = device.intervalSeconds
        var credential: GitOAuthCredential? = null
        while (credential == null) {
            delay(interval * 1_000L)
            val response = withContext(Dispatchers.IO) {
                post(
                    provider, provider.tokenPath, "client_id" to clientId,
                    "device_code" to device.deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"
                )
            }
            coroutineContext.ensureActive()
            when (response.error) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                else -> credential = response.credential(provider)
            }
        }
        credential
    } ?: error("The ${provider.label} sign-in code expired. Start sign-in again.")

    fun refresh(provider: GitOAuthProvider, clientId: String, refreshToken: String): GitOAuthResponse {
        val fields = mutableListOf(
            "client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refreshToken
        )
        if (provider == GitOAuthProvider.GITLAB) fields += "redirect_uri" to GITLAB_OAUTH_REDIRECT_URI
        return post(
            provider, provider.tokenPath, *fields.toTypedArray()
        )
    }

    private fun post(provider: GitOAuthProvider, path: String, vararg fields: Pair<String, String>): GitOAuthResponse {
        val body = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val request = Request.Builder()
            .url("https://${provider.host}$path")
            .header("Accept", "application/json")
            .post(body)
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val parsed = json.decodeFromString<GitOAuthResponse>(response.body?.string().orEmpty())
                if (!response.isSuccessful && parsed.error == null) throw parsed.failure(provider)
                parsed
            }
        } catch (_: IOException) {
            error("Could not connect to ${provider.label}. Check your connection and try again.")
        } catch (_: SerializationException) {
            error("${provider.label} returned an unexpected sign-in response.")
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val secureRandom = SecureRandom()
    }
}

@Serializable
internal class GitOAuthResponse(
    @SerialName("device_code") val deviceCode: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUrl: String? = null,
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Int = 0,
    val interval: Int = 5,
    val error: String? = null
) {
    fun credential(provider: GitOAuthProvider): GitOAuthCredential {
        if (error != null || accessToken.isNullOrBlank()) throw failure(provider)
        val expiry = if (expiresIn > 0) System.currentTimeMillis() + expiresIn * 1_000L else Long.MAX_VALUE
        return GitOAuthCredential(accessToken, refreshToken?.takeIf(String::isNotBlank), expiry)
    }

    fun failure(provider: GitOAuthProvider): IllegalStateException = IllegalStateException(
        when (error) {
            "access_denied" -> "${provider.label} sign-in was declined."
            "expired_token" -> "The ${provider.label} sign-in code expired. Start sign-in again."
            "incorrect_client_credentials", "invalid_client", "unauthorized_client", "device_flow_disabled", "invalid_scope" ->
                "${provider.label} sign-in is unavailable. Check the OAuth application settings."
            else -> "${provider.label} could not complete sign-in."
        }
    )
}
