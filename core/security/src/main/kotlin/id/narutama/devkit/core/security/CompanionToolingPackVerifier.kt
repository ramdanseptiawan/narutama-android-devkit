package id.narutama.devkit.core.security

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

data class CompanionPackSpec(
    val packageName: String,
    val displayName: String,
    val description: String
)

data class CompanionPackInspection(
    val packageName: String,
    val displayName: String,
    val installed: Boolean,
    val signatureVerified: Boolean,
    val versionName: String? = null,
    val nativeLibraryDir: String? = null,
    val discoveredBinaries: List<String> = emptyList(),
    val rejectionReason: String? = null
)

/**
 * W^X-Compliant Signed Companion Tooling Pack Verifier (prd.md RT-08; architecture.md ADR-020 & §12).
 *
 * Discovers optional companion APKs (`id.narutama.devkit.pack.agents`, `id.narutama.devkit.pack.jdk21`)
 * and enforces an exact SHA-256 signing certificate match against Narutama's own APK before exposing
 * any executable inside the pack's read-only `nativeLibraryDir`.
 */
object CompanionToolingPackVerifier {
    const val AGENTS_PACK_PACKAGE = "id.narutama.devkit.pack.agents"
    const val JDK21_PACK_PACKAGE = "id.narutama.devkit.pack.jdk21"

    val KNOWN_PACKS: List<CompanionPackSpec> = listOf(
        CompanionPackSpec(
            packageName = AGENTS_PACK_PACKAGE,
            displayName = "Narutama AI Agents Pack",
            description = "Modular ARM64 16 KB-aligned AI CLIs (agy, claude, codex, opencode) updated independently."
        ),
        CompanionPackSpec(
            packageName = JDK21_PACK_PACKAGE,
            displayName = "Narutama OpenJDK 21 Pack",
            description = "Optional ARM64 JDK 21 runtime executed directly from verified read-only nativeLibraryDir."
        )
    )

    fun discoverVerifiedPacks(context: Context): List<CompanionPackInspection> {
        val pm = context.packageManager
        val ownDigests = readSigningCertSha256Set(pm, context.packageName)
        return KNOWN_PACKS.map { spec ->
            inspectPack(pm, spec, ownDigests)
        }
    }

    fun inspectPack(
        pm: PackageManager,
        spec: CompanionPackSpec,
        expectedOwnCertDigests: Set<String>
    ): CompanionPackInspection {
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(
                    spec.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(spec.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull() ?: return CompanionPackInspection(
            packageName = spec.packageName,
            displayName = spec.displayName,
            installed = false,
            signatureVerified = false
        )

        val packDigests = extractSigningDigests(pkgInfo)
        val verified = verifyMatchingCertificates(expectedOwnCertDigests, packDigests)
        if (!verified) {
            return CompanionPackInspection(
                packageName = spec.packageName,
                displayName = spec.displayName,
                installed = true,
                signatureVerified = false,
                versionName = pkgInfo.versionName,
                rejectionReason = "Signing certificate SHA-256 mismatch — rejected for W^X security."
            )
        }

        val nativeDir = pkgInfo.applicationInfo?.nativeLibraryDir
        val binaries = if (!nativeDir.isNullOrBlank()) {
            File(nativeDir)
                .listFiles()
                ?.filter { it.isFile && it.name.startsWith("libnarutama_") && it.name.endsWith(".so") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
        } else {
            emptyList()
        }

        return CompanionPackInspection(
            packageName = spec.packageName,
            displayName = spec.displayName,
            installed = true,
            signatureVerified = true,
            versionName = pkgInfo.versionName,
            nativeLibraryDir = nativeDir,
            discoveredBinaries = binaries
        )
    }

    /**
     * Pure certificate verification predicate: both sets must be non-empty and share an identical
     * SHA-256 signing certificate digest (and the pack must not carry unverified extra signers).
     */
    fun verifyMatchingCertificates(
        hostCertSha256s: Set<String>,
        packCertSha256s: Set<String>
    ): Boolean {
        if (hostCertSha256s.isEmpty() || packCertSha256s.isEmpty()) return false
        return packCertSha256s.all { it in hostCertSha256s }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun readSigningCertSha256Set(pm: PackageManager, packageName: String): Set<String> {
        val info = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        }.getOrNull() ?: return emptySet()
        return extractSigningDigests(info)
    }

    private fun extractSigningDigests(pkgInfo: PackageInfo): Set<String> {
        val signingInfo = pkgInfo.signingInfo ?: return emptySet()
        val signers = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory
        } ?: return emptySet()
        return signers.map { sha256Hex(it.toByteArray()) }.toSet()
    }
}
