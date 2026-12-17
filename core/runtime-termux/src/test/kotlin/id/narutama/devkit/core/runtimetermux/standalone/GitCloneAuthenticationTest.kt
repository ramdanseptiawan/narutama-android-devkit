package id.narutama.devkit.core.runtimetermux.standalone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitCloneAuthenticationTest {
    @Test
    fun gitPromptsForBrowserSignInOnlyAfterAuthenticationFailure() {
        assertTrue(StandaloneUtils.gitAuthenticationRequired(
            "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled"
        ))
        assertTrue(StandaloneUtils.gitAuthenticationRequired(
            "remote: HTTP Basic: Access denied\nfatal: Authentication failed for 'https://gitlab.com/group/repo.git/'"
        ))
        assertFalse(StandaloneUtils.gitAuthenticationRequired(
            "fatal: unable to access 'https://gitlab.com/group/repo.git/': Failed to connect to gitlab.com port 443"
        ))
        assertFalse(StandaloneUtils.gitAuthenticationRequired(
            "fatal: Remote branch missing not found in upstream origin"
        ))
    }
}
