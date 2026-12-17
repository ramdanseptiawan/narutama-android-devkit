package id.narutama.devkit.core.security

import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class GitOAuthClientTest {
    @Test
    fun githubPollsUntilTheUserApproves() = runBlocking {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val client = client(calls, listOf(
            200 to """{"device_code":"device","user_code":"TEST-CODE","verification_uri":"https://github.com/login/device","expires_in":30,"interval":1}""",
            200 to """{"error":"authorization_pending"}""",
            200 to """{"access_token":"fixture-token","expires_in":3600,"refresh_token":"fixture-refresh"}"""
        ))
        val provider = GitOAuthProvider.GITHUB
        val device = client.startGitHub("client-id")
        val token = client.awaitToken(provider, "client-id", device)

        assertEquals("TEST-CODE", device.userCode)
        assertEquals("fixture-token", token.accessToken)
        assertEquals("fixture-refresh", token.refreshToken)
        assertTrue(token.expiresAt > System.currentTimeMillis())
        assertEquals("https://github.com/login/device/code", calls[0].first)
        assertEquals(mapOf("client_id" to "client-id", "scope" to "repo"), calls[0].second)
        assertEquals("https://github.com/login/oauth/access_token", calls[1].first)
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", calls[1].second["grant_type"])
        assertEquals("device", calls[1].second["device_code"])
        assertEquals(calls[1], calls[2])
    }

    @Test
    fun gitlabExchangesTheMatchingCallbackWithPkce() {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        val client = client(calls, listOf(
            200 to """{"access_token":"fixture-token","expires_in":7200,"refresh_token":"fixture-refresh"}""",
            200 to """{"access_token":"fixture-renewed","expires_in":7200}"""
        ))
        val authorization = client.startGitLab("client-id")
        val url = authorization.browserUrl.toHttpUrl()
        val callback = "$GITLAB_OAUTH_REDIRECT_URI?state=${authorization.state}&code=fixture-code"
        val code = authorization.codeFromCallback(callback)
        val token = client.exchangeGitLabCode("client-id", authorization, code)

        assertEquals("gitlab.com", url.host)
        assertEquals("/oauth/authorize", url.encodedPath)
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals("read_repository", url.queryParameter("scope"))
        assertEquals(authorization.state, url.queryParameter("state"))
        assertEquals(GITLAB_OAUTH_REDIRECT_URI, url.queryParameter("redirect_uri"))
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(authorization.verifier.toByteArray()))
        assertEquals(challenge, url.queryParameter("code_challenge"))
        assertEquals("https://gitlab.com/oauth/token", calls[0].first)
        assertEquals("fixture-code", calls[0].second["code"])
        assertEquals(authorization.verifier, calls[0].second["code_verifier"])
        assertEquals(GITLAB_OAUTH_REDIRECT_URI, calls[0].second["redirect_uri"])
        assertFalse(calls[0].second.containsKey("client_secret"))
        assertEquals("fixture-token", token.accessToken)
        val renewed = client.refresh(GitOAuthProvider.GITLAB, "client-id", "fixture-refresh")
        assertEquals(GITLAB_OAUTH_REDIRECT_URI, calls[1].second["redirect_uri"])
        assertEquals("fixture-renewed", renewed.accessToken)
    }

    @Test
    fun gitlabRejectsWrongStateAndUnexpectedCallbackTargets() {
        val auth = client(mutableListOf(), emptyList()).startGitLab("client-id")
        assertFalse(auth.acceptsCallback("$GITLAB_OAUTH_REDIRECT_URI?state=wrong&code=test"))
        assertFalse(auth.acceptsCallback("$GITLAB_OAUTH_REDIRECT_URI?state=${auth.state}&state=wrong&code=test"))
        assertFalse(auth.acceptsCallback("https://gitlab.com/oauth/gitlab?state=${auth.state}&code=test"))
        val denied = "$GITLAB_OAUTH_REDIRECT_URI?state=${auth.state}&error=access_denied"
        assertTrue(auth.acceptsCallback(denied))
        assertThrows(IllegalStateException::class.java) { auth.codeFromCallback(denied) }
    }

    @Test
    fun rejectsBrowserUrlsOnAnUnrelatedHost() {
        val client = client(mutableListOf(), listOf(
            200 to """{"device_code":"device","user_code":"CODE","verification_uri":"https://other.example/oauth/device","expires_in":30}"""
        ))
        assertThrows(IllegalStateException::class.java) {
            client.startGitHub("client-id")
        }
    }

    private fun client(
        calls: MutableList<Pair<String, Map<String, String>>>,
        replies: List<Pair<Int, String>>
    ): GitOAuthClient = GitOAuthClient(
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val form = request.body as FormBody
            val (status, body) = replies[calls.size]
            calls += request.url.toString() to (0 until form.size).associate { form.name(it) to form.value(it) }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Fixture")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
    )
}
