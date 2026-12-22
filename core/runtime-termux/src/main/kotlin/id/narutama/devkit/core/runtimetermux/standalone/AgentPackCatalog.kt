package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.model.AgentPackCatalogEntry
import id.narutama.devkit.core.security.CompanionToolingPackVerifier
import java.net.URI

/**
 * Pinned upstream ARM64 artifacts matching `runtime/standalone/bundle_agent_clis.py`.
 * Downloaded directly from upstream on-device, verified by SHA-256, and packaged locally
 * into a 16 KB-aligned companion APK so Narutama never redistributes third-party binaries.
 */
object AgentPackCatalog {
    data class PinnedArtifact(
        val cacheFileName: String,
        val url: String,
        val sha256Hex: String
    )

    data class PackRecipe(
        val entry: AgentPackCatalogEntry,
        val versionCode: Int,
        val primaryArtifact: PinnedArtifact,
        val requiresGlibc: Boolean
    )

    val GLIBC_ARTIFACT = PinnedArtifact(
        cacheFileName = "glibc_2.44_aarch64.deb",
        url = "https://packages-cf.termux.dev/apt/termux-glibc/pool/stable/g/glibc/glibc_2.44_aarch64.deb",
        sha256Hex = "5392d254e84c436e96783bcb6ffffe429d6b24c7ad00490f23f06f66c4769fb6"
    )

    val GLIBC_LIBRARIES: List<String> = listOf(
        "ld-linux-aarch64.so.1",
        "libc.so.6",
        "libdl.so.2",
        "libm.so.6",
        "libpthread.so.0",
        "libresolv.so.2",
        "librt.so.1"
    )

    const val GLIBC_ARCHIVE_ROOT = "data/data/com.termux/files/usr/glibc/lib"

    val RECIPES: Map<AgentId, PackRecipe> = linkedMapOf(
        AgentId.CODEX to PackRecipe(
            entry = AgentPackCatalogEntry(
                agentId = AgentId.CODEX,
                packageName = CompanionToolingPackVerifier.CODEX_PACK_PACKAGE,
                displayName = "OpenAI Codex CLI",
                version = "0.177.3",
                approxDownloadSize = "~160 MB",
                approxInstalledSize = "~600 MB",
                upstreamLabel = "github.com/wallentx/codex-termux",
                upstreamUrl = "https://github.com/wallentx/codex-termux/releases/tag/rust-v0.177.3-termux",
                licenseNote = "Downloaded directly from upstream under OpenAI Codex license & terms (not covered by Apache-2.0)."
            ),
            versionCode = 17703,
            primaryArtifact = PinnedArtifact(
                cacheFileName = "codex-0.177.3.tar.gz",
                url = "https://github.com/wallentx/codex-termux/releases/download/rust-v0.177.3-termux/codex-aarch64-linux-android.tar.gz",
                sha256Hex = "450bbef834b6f196f9bd720b2335976e2b59173dbc1b92f53b1401ec9b524f0d"
            ),
            requiresGlibc = false
        ),
        AgentId.CLAUDE_CODE to PackRecipe(
            entry = AgentPackCatalogEntry(
                agentId = AgentId.CLAUDE_CODE,
                packageName = CompanionToolingPackVerifier.CLAUDE_PACK_PACKAGE,
                displayName = "Anthropic Claude Code",
                version = "2.1.346",
                approxDownloadSize = "~330 MB",
                approxInstalledSize = "~335 MB",
                upstreamLabel = "downloads.claude.ai + termux-glibc",
                upstreamUrl = "https://github.com/ferrumclaudepilgrim/claude-code-android/tree/v2.9.5",
                licenseNote = "Proprietary Anthropic binary downloaded directly from downloads.claude.ai, plus LGPLv2.1+ glibc 2.44 from Termux (not covered by Apache-2.0)."
            ),
            versionCode = 201346,
            primaryArtifact = PinnedArtifact(
                cacheFileName = "claude-2.1.346",
                url = "https://downloads.claude.ai/claude-code-releases/2.1.346/linux-arm64/claude",
                sha256Hex = "da5e5a2b886c5d1322ceaeb7f187007f7fb43bed5420e570d8de7f136d2f9efb"
            ),
            requiresGlibc = true
        ),
        AgentId.ANTIGRAVITY to PackRecipe(
            entry = AgentPackCatalogEntry(
                agentId = AgentId.ANTIGRAVITY,
                packageName = CompanionToolingPackVerifier.AGY_PACK_PACKAGE,
                displayName = "Google Antigravity CLI",
                version = "1.5.29",
                approxDownloadSize = "~125 MB",
                approxInstalledSize = "~325 MB",
                upstreamLabel = "github.com/wallentx/antigravity-cli-termux + termux-glibc",
                upstreamUrl = "https://github.com/wallentx/antigravity-cli-termux/releases/tag/v1.5.29",
                licenseNote = "Downloaded directly from upstream under Google terms of service, plus LGPLv2.1+ glibc 2.44 from Termux (not covered by Apache-2.0).",
                hardwareNote = "Requires an ARM64 CPU with ARMv8.1 LSE atomics (HWCAP_ATOMICS)."
            ),
            versionCode = 10529,
            primaryArtifact = PinnedArtifact(
                cacheFileName = "agy-1.5.29.tar.gz",
                url = "https://github.com/wallentx/antigravity-cli-termux/releases/download/v1.5.29/antigravity-termux-standalone.tar.gz",
                sha256Hex = "350dc84a72654bf22cf3c1448fb1c365c12017e0d127b008bb8cfd308c98b84c"
            ),
            requiresGlibc = true
        )
    )

    val UI_ENTRIES: Map<AgentId, AgentPackCatalogEntry> =
        RECIPES.mapValues { (_, recipe) -> recipe.entry }

    fun recipeFor(agentId: AgentId): PackRecipe? = RECIPES[agentId]

    fun packageNameFor(agentId: AgentId): String? = RECIPES[agentId]?.entry?.packageName

    fun requireHttpsUrl(rawUrl: String) {
        val uri = URI(rawUrl)
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() && uri.userInfo == null) {
            "Agent downloads require HTTPS URLs without embedded credentials: $rawUrl"
        }
    }
}
