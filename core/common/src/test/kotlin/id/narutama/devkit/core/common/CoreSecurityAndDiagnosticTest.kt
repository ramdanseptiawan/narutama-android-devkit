package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.BuildErrorCategory
import id.narutama.devkit.core.model.DevKitException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreSecurityAndDiagnosticTest {

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `rejects parent directory traversal in relative workspace path`() {
        SafePathValidator.normalizeRelativePath("app/src/../../../../data/data/com.termux/files/home/.ssh/id_ed25519")
    }

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `rejects NUL byte injection in path`() {
        SafePathValidator.normalizeRelativePath("app/MainActivity.kt\u0000.txt")
    }

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `rejects absolute unix path`() {
        SafePathValidator.normalizeRelativePath("/etc/hosts")
    }

    @Test(expected = DevKitException.SecurityViolationException::class)
    fun `rejects command injection in gradle module selector`() {
        SafePathValidator.validateGradleModule(":app; whoami")
    }

    @Test
    fun `validates android package names and blocks reserved java keywords`() {
        assertTrue(SafePathValidator.validatePackageName("id.narutama.devkit.sample").isSuccess)
        assertTrue(SafePathValidator.validatePackageName("com.class.broken").isFailure)
        assertTrue(SafePathValidator.validatePackageName("SingleSegment").isFailure)
    }

    @Test
    fun `enforces https git url policy and blocks ext remote helpers and embedded secrets`() {
        assertTrue(SafePathValidator.validateHttpsGitUrl("https://github.com/android/nowinandroid.git").isSuccess)
        assertTrue(SafePathValidator.validateHttpsGitUrl("ext::sh -c touch% /tmp/pwn").isFailure)
        assertTrue(SafePathValidator.validateHttpsGitUrl("file:///data/data/com.termux").isFailure)
        assertTrue(SafePathValidator.validateHttpsGitUrl("https://user:ghp_secret123456@github.com/org/repo.git").isFailure)
    }

    @Test
    fun `validates git clone urls and branch names against option injection`() {
        assertTrue(SafePathValidator.validateGitCloneUrl("https://github.com/org/repo.git").isSuccess)
        assertTrue(SafePathValidator.validateGitCloneUrl("git@github.com:org/repo.git").isSuccess)
        assertTrue(SafePathValidator.validateGitCloneUrl("ssh://git@gitlab.com:2222/org/repo.git").isSuccess)

        assertTrue(SafePathValidator.validateGitCloneUrl("git@-oProxyCommand=evil.com:org/repo.git").isFailure)
        assertTrue(SafePathValidator.validateGitCloneUrl("ssh://user:password@github.com/org/repo.git").isFailure)
        assertTrue(SafePathValidator.validateGitCloneUrl("--upload-pack=evil").isFailure)
        assertTrue(SafePathValidator.validateGitCloneUrl("git@github.com:../escape.git").isFailure)

        assertTrue(SafePathValidator.validateGitBranchName("main").isSuccess)
        assertTrue(SafePathValidator.validateGitBranchName("feature/java-home-fix").isSuccess)
        assertTrue(SafePathValidator.validateGitBranchName("--upload-pack=/bin/sh").isFailure)
        assertTrue(SafePathValidator.validateGitBranchName("refs/../evil").isFailure)
        assertTrue(SafePathValidator.validateGitBranchName("branch.lock").isFailure)
    }

    @Test
    fun `classifies gradle invalid javaHome errors as jdk mismatch`() {
        val diags = BuildDiagnosticClassifier.classify(
            listOf(
                "org.gradle.internal.jvm.JavaHomeException: The supplied javaHome seems to be invalid. I cannot find the java executable. Tried location: /Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/java"
            )
        )
        assertEquals(listOf(BuildErrorCategory.JDK_MISMATCH), diags.map { it.category })
    }

    @Test
    fun `redacts api keys bearer tokens keystore passwords and url credentials`() {
        val raw = """
            Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.secretpayload
            OPENAI_KEY=sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz123456
            ANTHROPIC=sk-ant-api03-99887766554433221100
            GOOGLE=AIzaSyD-1234567890abcdefghijklmnopqr
            Origin https://ramda:mySuperSecretToken@github.com/private/repo.git
            storePassword="productionKeystorePassword123"
        """.trimIndent()

        val sanitized = SecretRedactor.redact(raw)
        assertFalse(sanitized.contains("secretpayload"))
        assertFalse(sanitized.contains("AbCdEfGhIjKlMnOpQrStUvWxYz123456"))
        assertFalse(sanitized.contains("99887766554433221100"))
        assertFalse(sanitized.contains("1234567890abcdefghijklmnopqr"))
        assertFalse(sanitized.contains("mySuperSecretToken"))
        assertFalse(sanitized.contains("productionKeystorePassword123"))
    }

    @Test
    fun `classifies arm64 aapt2 oom jdk mismatch and kotlin compile errors`() {
        val logs = listOf(
            "/root/.gradle/caches/aapt2-8.7.3-linux/aapt2: cannot execute binary file: Exec format error",
            "Unsupported class file major version 65",
            "java.lang.OutOfMemoryError: Java heap space",
            "No space left on device",
            "e: file:///workspace/app/MainActivity.kt:18:9 Unresolved reference: FooBar"
        )
        val categories = BuildDiagnosticClassifier.classify(logs).map { it.category }.toSet()
        assertEquals(
            setOf(
                BuildErrorCategory.AAPT2_ABI,
                BuildErrorCategory.JDK_MISMATCH,
                BuildErrorCategory.OUT_OF_MEMORY,
                BuildErrorCategory.STORAGE_FULL,
                BuildErrorCategory.KOTLIN_COMPILE
            ),
            categories
        )
    }
}
