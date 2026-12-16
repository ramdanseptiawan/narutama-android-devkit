package id.narutama.devkit.core.runtimetermux.standalone

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

object BundledJdk {
    private val tools = listOf("java", "javac", "javadoc", "jar", "jarsigner", "javap", "jdeps", "keytool", "jlink", "jmod")
    private val version = Regex("""(?m)^(?:openjdk|java) version "(\d+)[."]""")

    fun launcher(nativeDir: File): File =
        nativeDir.resolve("libnarutama_jvm_launcher.so").takeIf { it.isFile && it.canExecute() }
            ?: nativeDir.resolve("libnarutama_jvm_runner.so")

    internal fun homes(root: File): List<File> = buildList {
        add(root.resolve("jdk"))
        val extra = root.resolve("jdks")
        if (!Files.isSymbolicLink(extra.toPath())) {
            addAll(extra.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name })
        }
    }.filterNot { Files.isSymbolicLink(it.toPath()) }

    fun repairLinks(root: File, nativeDir: File) {
        val launcher = launcher(nativeDir)
        if (!launcher.isFile || !launcher.canExecute()) return
        for (home in homes(root)) {
            if (!home.resolve("lib/server/libjvm.so").isFile) continue
            val bin = home.resolve("bin")
            if (Files.isSymbolicLink(bin.toPath())) continue
            bin.mkdirs()
            for (tool in tools) {
                val path = bin.resolve(tool).toPath()
                if (Files.isSymbolicLink(path) && Files.readSymbolicLink(path) == launcher.toPath()) continue
                // Replace atomically so another Gradle process never sees a missing executable.
                val tmp = bin.resolve(".$tool-${UUID.randomUUID()}").toPath()
                Files.createSymbolicLink(tmp, launcher.toPath())
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(tmp)
                }
            }
        }
    }

    internal fun environment(cfg: StandaloneRuntimeConfig, home: File) = cfg.env.toMutableMap().apply {
        put("JAVA_HOME", home.path)
        fun prepend(key: String, vararg paths: String) {
            val entries = paths.toList() + get(key).orEmpty().split(':')
            put(key, entries.filter(String::isNotBlank).distinct().joinToString(":"))
        }
        prepend("PATH", home.resolve("bin").path)
        prepend("LD_LIBRARY_PATH", home.resolve("lib").path, home.resolve("lib/server").path)
    }

    internal fun verified(cfg: StandaloneRuntimeConfig, notices: MutableList<String>): Map<Int, File> {
        repairLinks(cfg.toolchainRoot, cfg.nativeDir)
        return StandaloneUtils.bundledBuildJdks(cfg).filter { (major, home) ->
            val java = home.resolve("bin/java")
            val (ok, output) = StandaloneUtils.probeCommand(listOf(java.path, "-version"), environment(cfg, home))
            val actual = version.find(output)?.groupValues?.get(1)?.toIntOrNull()
            val valid = ok && actual == major
            if (!valid) notices += "JDK $major failed validation at $java ($output)."
            valid
        }
    }
}
