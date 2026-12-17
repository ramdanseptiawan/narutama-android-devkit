package id.narutama.devkit.core.security

import id.narutama.devkit.core.common.SecretRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GitHttpsAuthTest {
    @Test
    fun patUsesRepositoryScopedGitConfiguration() {
        val remote = requireNotNull(gitHttpsAuthUri("https://gitlab.com/group/repo.git/"))
        val token = "glpat-synthetic-test-token"
        val env = gitHttpsAuthConfig(remote, token)

        assertEquals("1", env["GIT_CONFIG_COUNT"])
        assertEquals("http.https://gitlab.com/group/repo.git.extraHeader", env["GIT_CONFIG_KEY_0"])
        assertFalse(env.containsKey("GIT_ASKPASS"))
        val header = requireNotNull(env["GIT_CONFIG_VALUE_0"])
        val encoded = header.removePrefix("Authorization: Basic ")
        assertEquals("oauth2:$token", String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
        assertEquals("Authorization: Basic [REDACTED_BASIC]", SecretRedactor.redact(header))
    }

    @Test
    fun credentialsRequireAnHttpsRemoteAndAToken() {
        assertNull(gitHttpsAuthUri("http://gitlab.com/group/repo.git"))
        assertNull(gitHttpsAuthUri("git@gitlab.com:group/repo.git"))
        assertNull(gitHttpsAuthUri("https://user@gitlab.com/group/repo.git"))
        val remote = requireNotNull(gitHttpsAuthUri("https://gitlab.com/group/repo.git"))
        assertTrue(gitHttpsAuthConfig(remote, null).isEmpty())
    }
}
