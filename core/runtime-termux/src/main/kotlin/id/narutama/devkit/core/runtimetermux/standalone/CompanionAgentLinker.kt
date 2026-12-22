package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.AgentId
import id.narutama.devkit.core.security.CompanionPackInspection
import id.narutama.devkit.core.security.CompanionToolingPackVerifier
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Atomically symlinks verified companion agent pack native libraries into `toolchainRoot`
 * (and prunes dangling symlinks after a user uninstalls a pack), following the same
 * W^X-compliant symlink pattern as [BundledJdk].
 */
object CompanionAgentLinker {
    private const val SOURCES_FILE = "agents/companion-sources.json"
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class LinkedAgentMeta(
        val packageName: String,
        val displayName: String,
        val version: String
    )

    fun launcher(nativeDir: File): File? =
        nativeDir.resolve("libnarutama_cli_launcher.so").takeIf { it.isFile }
            ?: nativeDir.resolve("libnarutama_agent_launcher.so").takeIf { it.isFile }

    fun syncLinks(
        toolchainRoot: File,
        nativeDir: File,
        inspectedPacks: List<CompanionPackInspection>
    ): Map<String, LinkedAgentMeta> {
        val previouslyLinked = readLinkedMeta(toolchainRoot)
        // Remove broken symlinks (e.g. after uninstalling a companion APK).
        pruneDanglingSymlinks(toolchainRoot.resolve("bin"))
        pruneDanglingSymlinks(toolchainRoot.resolve("agents"))

        val cliLauncher = launcher(nativeDir)
        val verifiedPacks = inspectedPacks.filter { it.installed && it.signatureVerified && !it.nativeLibraryDir.isNullOrBlank() }
        val linked = linkedMapOf<String, LinkedAgentMeta>()

        if (cliLauncher != null) {
            for (pack in verifiedPacks) {
                val packNativeDir = File(pack.nativeLibraryDir!!)
                if (!packNativeDir.isDirectory) continue
                val meta = LinkedAgentMeta(
                    packageName = pack.packageName,
                    displayName = pack.displayName,
                    version = pack.versionName ?: "installed"
                )
                when (pack.packageName) {
                    CompanionToolingPackVerifier.CODEX_PACK_PACKAGE -> {
                        if (linkCodex(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.CODEX.id] = meta
                    }
                    CompanionToolingPackVerifier.CLAUDE_PACK_PACKAGE -> {
                        if (linkClaude(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.CLAUDE_CODE.id] = meta
                    }
                    CompanionToolingPackVerifier.AGY_PACK_PACKAGE -> {
                        if (linkAgy(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.ANTIGRAVITY.id] = meta
                    }
                    CompanionToolingPackVerifier.AGENTS_PACK_PACKAGE -> {
                        if (linkCodex(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.CODEX.id] = meta
                        if (linkClaude(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.CLAUDE_CODE.id] = meta
                        if (linkAgy(toolchainRoot, packNativeDir, cliLauncher)) linked[AgentId.ANTIGRAVITY.id] = meta
                    }
                }
            }
        }

        // Remove `bin/<cli>` launcher symlinks for companion packs that were uninstalled.
        for (removedId in previouslyLinked.keys - linked.keys) {
            val agent = AgentId.entries.firstOrNull { it.id == removedId } ?: continue
            val engineExists = when (agent) {
                AgentId.CODEX -> toolchainRoot.resolve("agents/codex/bin/codex").exists()
                AgentId.CLAUDE_CODE -> toolchainRoot.resolve("agents/claude/claude").exists()
                AgentId.ANTIGRAVITY -> toolchainRoot.resolve("agents/antigravity/agy.va39").exists()
                else -> true
            }
            if (!engineExists) {
                runCatching { Files.deleteIfExists(toolchainRoot.resolve("bin/${agent.cliBinary}").toPath()) }
            }
        }

        // Persist metadata so StandaloneRuntimeBackend.listAgents() can distinguish companion packs.
        val metaFile = toolchainRoot.resolve(SOURCES_FILE)
        metaFile.parentFile?.mkdirs()
        metaFile.writeText(json.encodeToString(linked))
        return linked
    }

    fun readLinkedMeta(toolchainRoot: File): Map<String, LinkedAgentMeta> {
        val metaFile = toolchainRoot.resolve(SOURCES_FILE)
        if (!metaFile.isFile) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, LinkedAgentMeta>>(metaFile.readText())
        }.getOrDefault(emptyMap())
    }

    private fun linkCodex(root: File, packNativeDir: File, launcher: File): Boolean {
        val codexBin = packNativeDir.resolve("libnarutama_agent_codex.so")
        val modeHost = packNativeDir.resolve("libnarutama_agent_codex_code_mode_host.so")
        if (!codexBin.isFile || !modeHost.isFile) return false
        atomicSymlink(codexBin.toPath(), root.resolve("agents/codex/bin/codex").toPath())
        atomicSymlink(modeHost.toPath(), root.resolve("agents/codex/bin/codex-code-mode-host").toPath())
        atomicSymlink(modeHost.toPath(), root.resolve("bin/codex-code-mode-host").toPath())
        atomicSymlink(launcher.toPath(), root.resolve("bin/codex").toPath())
        root.resolve("agents/codex/codex-resources").mkdirs()
        root.resolve("agents/codex/codex-path").mkdirs()
        return true
    }

    private fun linkClaude(root: File, packNativeDir: File, launcher: File): Boolean {
        val engine = packNativeDir.resolve("libnarutama_agent_claude_engine.so")
        if (!engine.isFile || !linkGlibcIfPresent(root, packNativeDir)) return false
        atomicSymlink(engine.toPath(), root.resolve("agents/claude/claude").toPath())
        atomicSymlink(launcher.toPath(), root.resolve("bin/claude").toPath())
        return true
    }

    private fun linkAgy(root: File, packNativeDir: File, launcher: File): Boolean {
        val engine = packNativeDir.resolve("libnarutama_agent_agy_engine.so")
        if (!engine.isFile || !linkGlibcIfPresent(root, packNativeDir)) return false
        atomicSymlink(engine.toPath(), root.resolve("agents/antigravity/agy.va39").toPath())
        atomicSymlink(launcher.toPath(), root.resolve("bin/agy").toPath())
        return true
    }

    private fun linkGlibcIfPresent(root: File, packNativeDir: File): Boolean {
        val glibcDir = root.resolve("agents/glibc")
        val allPresentInPack = AgentPackCatalog.GLIBC_LIBRARIES.all { lib ->
            packNativeDir.resolve("libnarutama_agent_glibc_$lib.so").isFile
        }
        val alreadyLinked = AgentPackCatalog.GLIBC_LIBRARIES.all { lib ->
            glibcDir.resolve(lib).exists()
        }
        if (allPresentInPack && !alreadyLinked) {
            for (lib in AgentPackCatalog.GLIBC_LIBRARIES) {
                val src = packNativeDir.resolve("libnarutama_agent_glibc_$lib.so")
                atomicSymlink(src.toPath(), glibcDir.resolve(lib).toPath())
            }
        } else if (!alreadyLinked && !allPresentInPack) {
            return false
        }
        val nsswitch = glibcDir.resolve("nsswitch.conf")
        if (!nsswitch.isFile) {
            glibcDir.mkdirs()
            nsswitch.writeText("hosts: files dns\n")
        }
        return true
    }

    private fun atomicSymlink(target: Path, link: Path) {
        link.parent?.let { Files.createDirectories(it) }
        if (Files.isSymbolicLink(link) && Files.readSymbolicLink(link) == target) return
        val tmp = link.resolveSibling(".${link.fileName}-${UUID.randomUUID()}")
        Files.createSymbolicLink(tmp, target)
        try {
            Files.move(tmp, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun pruneDanglingSymlinks(dir: File) {
        if (!dir.isDirectory) return
        dir.walkTopDown().forEach { file ->
            val p = file.toPath()
            if (Files.isSymbolicLink(p) && !Files.exists(p)) {
                runCatching { Files.deleteIfExists(p) }
            }
        }
    }
}
