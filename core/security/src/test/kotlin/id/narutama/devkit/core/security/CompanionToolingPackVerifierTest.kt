package id.narutama.devkit.core.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionToolingPackVerifierTest {

    @Test
    fun acceptsExactMatchingCertificateAndRejectsSpoofedOrEmpty() {
        val hostCert = CompanionToolingPackVerifier.sha256Hex("narutama-release-key".toByteArray())
        val spoofedCert = CompanionToolingPackVerifier.sha256Hex("attacker-key".toByteArray())

        assertTrue(
            CompanionToolingPackVerifier.verifyMatchingCertificates(
                hostCertSha256s = setOf(hostCert),
                packCertSha256s = setOf(hostCert)
            )
        )
        assertFalse(
            CompanionToolingPackVerifier.verifyMatchingCertificates(
                hostCertSha256s = setOf(hostCert),
                packCertSha256s = setOf(spoofedCert)
            )
        )
        assertFalse(
            CompanionToolingPackVerifier.verifyMatchingCertificates(
                hostCertSha256s = setOf(hostCert),
                packCertSha256s = setOf(hostCert, spoofedCert)
            )
        )
        assertFalse(
            CompanionToolingPackVerifier.verifyMatchingCertificates(
                hostCertSha256s = emptySet(),
                packCertSha256s = setOf(hostCert)
            )
        )
    }
}
