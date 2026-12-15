package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.DevKitException
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StagedApkTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun onlyVerifiedApkWithOriginalContentCanBeInstalled() {
        val content = ByteArray(130_000) { it.toByte() }
        val staged = folder.newFile("debug.apk").apply { writeBytes(content) }
        val artifact = Artifact(
            "a", "job", "project", "debug", "APK", staged.name, staged.name,
            staged.length(), Sha256Hasher.sha256Hex(content), true, false, 0
        )
        verifyStagedApk(staged, artifact)
        assertThrows(DevKitException.SecurityViolationException::class.java) {
            verifyStagedApk(staged, artifact.copy(type = "AAB"))
        }
        assertThrows(DevKitException.SecurityViolationException::class.java) {
            verifyStagedApk(staged, artifact.copy(signatureVerified = false))
        }
        content[content.lastIndex] = 0
        staged.writeBytes(content)
        assertThrows(DevKitException.SecurityViolationException::class.java) {
            verifyStagedApk(staged, artifact)
        }
    }
}
