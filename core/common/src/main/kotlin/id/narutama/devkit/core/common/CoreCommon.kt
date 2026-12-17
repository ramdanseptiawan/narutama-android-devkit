package id.narutama.devkit.core.common

import id.narutama.devkit.core.model.Artifact
import id.narutama.devkit.core.model.BuildDiagnostic
import id.narutama.devkit.core.model.BuildErrorCategory
import id.narutama.devkit.core.model.DevKitException
import java.io.File
import java.security.MessageDigest

object Sha256Hasher {
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.forEachBlock(64 * 1024) { bytes, count -> digest.update(bytes, 0, count) }
        return digest.digest().toHexString()
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
}

fun verifyStagedApk(file: File, artifact: Artifact) {
    if (!artifact.isDirectlyInstallable || !artifact.signatureVerified) {
        throw DevKitException.SecurityViolationException("Only signature-verified APKs can be installed.")
    }
    if (file.length() != artifact.sizeBytes || !Sha256Hasher.sha256Hex(file).equals(artifact.sha256, ignoreCase = true)) {
        throw DevKitException.SecurityViolationException("The APK changed after verification. Build it again.")
    }
}

/**
 * Best-effort secret redaction for logs, AI error forwarding, and diagnostic support bundles
 * (prd.md SEC-02, NFR-07; architecture.md §17).
 */
object SecretRedactor {
    private val patterns: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)(Authorization\s*:\s*Bearer\s+)[A-Za-z0-9._~+/-]+=*""") to "$1[REDACTED_BEARER]",
        Regex("""(?i)(Authorization\s*:\s*Basic\s+)[A-Za-z0-9+/]+=*""") to "$1[REDACTED_BASIC]",
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9._~+/-]{16,}=*""") to "$1[REDACTED_TOKEN]",
        Regex("""\bsk-ant-[A-Za-z0-9_-]{12,}\b""") to "[REDACTED_ANTHROPIC_KEY]",
        Regex("""\bsk-(?:proj-)?[A-Za-z0-9_-]{16,}\b""") to "[REDACTED_OPENAI_KEY]",
        Regex("""\bAIza[0-9A-Za-z_-]{20,}\b""") to "[REDACTED_GOOGLE_API_KEY]",
        Regex("""\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{20,}\b""") to "[REDACTED_GITHUB_TOKEN]",
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}\b""") to "[REDACTED_GITHUB_PAT]",
        Regex("""\bglpat-[A-Za-z0-9_.-]{16,}\b""") to "[REDACTED_GITLAB_PAT]",
        Regex("""(https?://)([^/\s:@]+):([^/\s@]+)@""") to "$1[REDACTED_USER]:[REDACTED_SECRET]@",
        Regex("""(?i)((?:storePassword|keyPassword|api[_-]?key|token|secret|password)\s*[=:]\s*)([^\s"']+|"[^"]*"|'[^']*')""") to "$1\"[REDACTED]\"",
        Regex("""(?s)-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----.*?-----END [A-Z0-9 ]*PRIVATE KEY-----""") to "[REDACTED_PEM_PRIVATE_KEY]"
    )

    fun redact(input: String): String {
        var sanitized = input
        for ((regex, replacement) in patterns) {
            sanitized = regex.replace(sanitized, replacement)
        }
        return sanitized
    }
}

/**
 * Enforces canonical workspace path safety, package validation, module validation,
 * and HTTPS Git URL security (architecture.md §8 & §12).
 */
object SafePathValidator {
    private val packageRegex = Regex("""^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$""")
    private val moduleRegex = Regex("""^:[a-zA-Z0-9_-]+(:[a-zA-Z0-9_-]+)*$""")
    private val sshHostRegex = Regex("""^[A-Za-z0-9][A-Za-z0-9.-]*\.[A-Za-z]{2,}$""")
    private val sshUserRegex = Regex("""^[A-Za-z0-9._-]+$""")
    private val reservedJavaKeywords = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
        "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
        "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
        "interface", "long", "native", "new", "package", "private", "protected", "public",
        "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null"
    )

    fun normalizeRelativePath(rawPath: String): String {
        if (rawPath.contains('\u0000')) {
            throw DevKitException.SecurityViolationException("NUL byte rejected in workspace path.")
        }
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || trimmed == ".") return ""

        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || Regex("""^[A-Za-z]:""").containsMatchIn(trimmed)) {
            throw DevKitException.SecurityViolationException("Absolute path rejected: '$rawPath'.")
        }
        if (trimmed.contains('\\')) {
            throw DevKitException.SecurityViolationException("Backslash path separator rejected: '$rawPath'.")
        }

        val segments = trimmed.split('/')
        val cleanSegments = mutableListOf<String>()
        for (seg in segments) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                throw DevKitException.SecurityViolationException("Parent directory traversal ('..') rejected in '$rawPath'.")
            }
            cleanSegments += seg
        }
        return cleanSegments.joinToString("/")
    }

    fun isExcludedSecretOrKeystorePath(relativePath: String): Boolean {
        val lower = relativePath.lowercase()
        val fileName = lower.substringAfterLast('/')
        return lower.endsWith(".jks") ||
            lower.endsWith(".keystore") ||
            lower.endsWith(".pem") ||
            lower.endsWith(".key") ||
            fileName == ".env" ||
            fileName.startsWith(".env.") ||
            fileName == "local.properties" ||
            lower.startsWith(".gradle/") ||
            lower.contains("/build/")
    }

    fun touchesTrustSensitiveBuildFiles(relativePath: String): Boolean {
        val norm = relativePath.lowercase()
        return norm.endsWith("build.gradle") ||
            norm.endsWith("build.gradle.kts") ||
            norm.endsWith("settings.gradle") ||
            norm.endsWith("settings.gradle.kts") ||
            norm == "gradlew" ||
            norm == "gradlew.bat" ||
            norm.startsWith("gradle/wrapper/") ||
            norm.endsWith("libs.versions.toml")
    }

    fun validatePackageName(packageName: String): Result<String> {
        val candidate = packageName.trim()
        if (!packageRegex.matches(candidate)) {
            return Result.failure(
                IllegalArgumentException("Package name must have at least two lowercase dot-separated segments (e.g. id.narutama.sample).")
            )
        }
        val segments = candidate.split('.')
        val keywordHit = segments.firstOrNull { it in reservedJavaKeywords }
        if (keywordHit != null) {
            return Result.failure(
                IllegalArgumentException("Package segment '$keywordHit' is a reserved Java/Kotlin keyword.")
            )
        }
        return Result.success(candidate)
    }

    fun validateGradleModule(moduleName: String): String {
        val candidate = moduleName.trim()
        if (!moduleRegex.matches(candidate)) {
            throw DevKitException.SecurityViolationException("Invalid Gradle module selector: '$moduleName'.")
        }
        return candidate
    }

    fun validateHttpsGitUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.contains('\u0000') || trimmed.contains(' ') || trimmed.startsWith("-")) {
            return Result.failure(IllegalArgumentException("Malformed Git repository URL."))
        }
        if (trimmed.startsWith("ext::", ignoreCase = true) ||
            trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.startsWith("ssh://", ignoreCase = true) ||
            trimmed.startsWith("git@", ignoreCase = true)
        ) {
            return Result.failure(IllegalArgumentException("Managed clone requires HTTPS URLs; unsafe helpers (ext::/file://) and SSH are disabled in P0."))
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("Repository URL must begin with https://"))
        }
        val withoutScheme = trimmed.removePrefix("https://").removePrefix("HTTPS://")
        val authority = withoutScheme.substringBefore('/')
        if (authority.isBlank() || !authority.contains('.')) {
            return Result.failure(IllegalArgumentException("Repository URL must contain a valid remote hostname."))
        }
        if (authority.contains('@')) {
            return Result.failure(IllegalArgumentException("Do not embed credentials in Git clone URLs."))
        }
        return Result.success(trimmed)
    }

    fun validateGitCloneUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("-") || trimmed.any { it.isWhitespace() || it.code < 0x20 }) {
            return Result.failure(IllegalArgumentException("Malformed Git repository URL."))
        }
        if (trimmed.startsWith("git@")) {
            val remainder = trimmed.removePrefix("git@")
            val colonIdx = remainder.indexOf(':')
            if (colonIdx <= 0 || colonIdx == remainder.lastIndex) {
                return Result.failure(IllegalArgumentException("Enter a valid SSH URL (e.g. git@github.com:org/repo.git)."))
            }
            val host = remainder.substring(0, colonIdx)
            val repoPath = remainder.substring(colonIdx + 1).trimStart('/')
            if (!sshHostRegex.matches(host) || repoPath.isEmpty() || repoPath.startsWith("-") || ".." in repoPath) {
                return Result.failure(IllegalArgumentException("Enter a valid SSH hostname and repository path."))
            }
            return Result.success(trimmed)
        }
        if (trimmed.startsWith("ssh://")) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Malformed SSH repository URL."))
            val host = uri.host
            val userInfo = uri.userInfo
            val path = uri.rawPath?.trimStart('/').orEmpty()
            if (host.isNullOrBlank() || !sshHostRegex.matches(host)) {
                return Result.failure(IllegalArgumentException("SSH URL must specify a valid remote hostname."))
            }
            if (userInfo != null && (':' in userInfo || !sshUserRegex.matches(userInfo))) {
                return Result.failure(IllegalArgumentException("Do not embed passwords or unsafe characters in SSH URLs."))
            }
            if (uri.port != -1 && uri.port !in 1..65535) {
                return Result.failure(IllegalArgumentException("Invalid SSH port in repository URL."))
            }
            if (path.isEmpty() || path.startsWith("-") || ".." in path) {
                return Result.failure(IllegalArgumentException("SSH URL must include a valid repository path."))
            }
            return Result.success(trimmed)
        }
        return validateHttpsGitUrl(trimmed)
    }

    fun validateGitBranchName(rawBranch: String): Result<String> {
        val branch = rawBranch.trim()
        if (branch.isEmpty()) {
            return Result.failure(IllegalArgumentException("Branch name cannot be empty."))
        }
        if (branch.length > 120 ||
            branch.startsWith("-") ||
            branch.startsWith("/") ||
            branch.endsWith("/") ||
            branch.endsWith(".") ||
            branch.endsWith(".lock") ||
            ".." in branch ||
            "///" in branch ||
            "//" in branch ||
            "@{" in branch ||
            branch == "@" ||
            branch.any { ch -> ch.isWhitespace() || ch.code < 0x20 || ch in "~^:?*[\\" }
        ) {
            return Result.failure(IllegalArgumentException("Invalid Git branch name: '$rawBranch'."))
        }
        return Result.success(branch)
    }
}

/**
 * Classifies Gradle/AGP build failures into actionable ARM64 mobile diagnostics
 * without modifying project files destructively (prd.md BLD-05; architecture.md §9.4).
 */
object BuildDiagnosticClassifier {
    private const val MISSING_SDK_PACKAGE =
        "Failed to find target with hash string 'android-[^']+'|failed to find Build Tools revision"
    private val missingSdkPackage = Regex(MISSING_SDK_PACKAGE, RegexOption.IGNORE_CASE)

    fun isMissingSdkPackage(line: String): Boolean = missingSdkPackage.containsMatchIn(line)

    private data class Rule(
        val category: BuildErrorCategory,
        val regex: Regex,
        val summary: String,
        val confidence: Float,
        val guidance: String
    )

    private val rules = listOf(
        Rule(
            category = BuildErrorCategory.AAPT2_ABI,
            regex = Regex("""(?i)(aapt2.*(?:Exec format error|Syntax error:.*\(|not executable: 64-bit|x86_64|cannot execute binary file))"""),
            summary = "x86_64 Maven AAPT2 binary cannot execute on Android ARM64 host.",
            confidence = 0.98f,
            guidance = "Enable Narutama ARM64 AAPT2 override (`android.aapt2FromMavenOverride`) via the certified `agp87-api35-arm64` profile and verify AAPT2 in Environment Doctor."
        ),
        Rule(
            category = BuildErrorCategory.AAPT2_LINK,
            regex = Regex("""(?i)(Android resource linking failed|AAPT:\s*error:)"""),
            summary = "Android XML resource or theme linking failed during AAPT2 compilation.",
            confidence = 0.94f,
            guidance = "Check XML resource references, missing `@style` or `@drawable` attributes, and verify `compileSdk` matches your Material library version."
        ),
        Rule(
            category = BuildErrorCategory.JDK_MISMATCH,
            regex = Regex("""(?i)(supplied javaHome seems to be invalid|Supplied javaHome must be a valid directory|JavaHomeException|Java home supplied.*invalid|Cannot find a Java installation|Unsupported class file major version|Android Gradle plugin requires Java|JvmTarget|Inconsistent JVM-target compatibility)"""),
            summary = "Gradle Java Home or JDK toolchain version mismatch.",
            confidence = 0.96f,
            guidance = "Remove hardcoded desktop `org.gradle.java.home` paths from `gradle.properties`, or set Gradle JDK to Automatic / JDK 17 / JDK 21 in Narutama Settings."
        ),
        Rule(
            category = BuildErrorCategory.SDK_MISSING,
            regex = Regex("""(?i)($MISSING_SDK_PACKAGE|SDK location not found|platforms/android-[\w.\-]+/android\.jar|failed to install the following Android SDK packages)"""),
            summary = "Required Android SDK platform or Build-Tools revision is not installed.",
            confidence = 0.96f,
            guidance = "Run with Strict Offline disabled to let Gradle fetch required SDK packages. If the online build fails, check the SDK installation details in the Gradle log."
        ),
        Rule(
            category = BuildErrorCategory.OUT_OF_MEMORY,
            regex = Regex("""(?i)(java\.lang\.OutOfMemoryError|GC overhead limit exceeded|Expiring Daemon because JVM heap space is exhausted|Gradle build daemon disappeared unexpectedly)"""),
            summary = "Gradle or Kotlin compiler ran out of JVM heap or was killed by Android LMK.",
            confidence = 0.93f,
            guidance = "Close background apps, switch Resource Budget to Low-Resource Mode (1 GiB heap / 1 worker / `--no-daemon`), or keep Kotlin in-process execution enabled."
        ),
        Rule(
            category = BuildErrorCategory.STORAGE_FULL,
            regex = Regex("""(?i)(No space left on device|ENOSPC|not enough space on the disk)"""),
            summary = "Device storage exhausted while writing Gradle cache or build outputs.",
            confidence = 0.99f,
            guidance = "Run `Clean Build Outputs`, prune unused Gradle caches in Settings, and keep at least 3-5 GiB free storage."
        ),
        Rule(
            category = BuildErrorCategory.DEPENDENCY_NETWORK,
            regex = Regex("""(?i)(Could not resolve all (?:files|dependencies|artifacts)|UnknownHostException|ConnectException|Offline mode.*No cached version)"""),
            summary = "Gradle could not download or resolve Maven dependencies.",
            confidence = 0.91f,
            guidance = "Verify network connectivity or disable `--offline` mode for the initial dependency provisioning build."
        ),
        Rule(
            category = BuildErrorCategory.GRADLE_NATIVE,
            regex = Regex("""(?i)(Failed to load native library 'libnative-platform|net\.rubygrapefruit\.platform)"""),
            summary = "Gradle native-platform library failed to initialize under Bionic libc.",
            confidence = 0.95f,
            guidance = "Use the Termux-compatible Gradle distribution in the verified toolchain profile rather than an unpatched glibc native wrapper binary."
        ),
        Rule(
            category = BuildErrorCategory.MANIFEST_MERGE,
            regex = Regex("""(?i)(Manifest merger failed|processDebugMainManifest FAILED)"""),
            summary = "AndroidManifest.xml merger encountered conflicting attributes or missing `android:exported`.",
            confidence = 0.92f,
            guidance = "Ensure every Activity/Service/Receiver with an `<intent-filter>` declares `android:exported=\"true|false\"` for API 31+."
        ),
        Rule(
            category = BuildErrorCategory.SIGNING,
            regex = Regex("""(?i)(Keystore was tampered with, or password was incorrect|Failed to read key .* from store|validateSigningRelease FAILED)"""),
            summary = "APK/AAB cryptographic signing failed.",
            confidence = 0.94f,
            guidance = "Verify keystore path, key alias, and credentials in an isolated trusted signing session."
        ),
        Rule(
            category = BuildErrorCategory.KOTLIN_COMPILE,
            regex = Regex("""(?i)(^e:\s*file://|compileDebugKotlin FAILED|Compilation error\. See log for more details|Unresolved reference:)"""),
            summary = "Kotlin or Java source code compilation error.",
            confidence = 0.90f,
            guidance = "Inspect the highlighted file and line reference in the Code Editor, or forward the redacted error snippet to your active AI CLI agent."
        )
    )

    fun classify(logLines: List<String>): List<BuildDiagnostic> {
        val found = linkedMapOf<BuildErrorCategory, BuildDiagnostic>()
        logLines.forEachIndexed { idx, rawLine ->
            val sanitizedLine = SecretRedactor.redact(rawLine)
            for (rule in rules) {
                if (rule.category !in found && rule.regex.containsMatchIn(sanitizedLine)) {
                    found[rule.category] = BuildDiagnostic(
                        category = rule.category,
                        summary = rule.summary,
                        lineReference = idx + 1,
                        matchedExcerpt = sanitizedLine.take(240),
                        confidence = rule.confidence,
                        actionableGuidance = rule.guidance
                    )
                }
            }
        }
        if (found.isEmpty() && logLines.any { it.contains("FAILURE: Build failed", ignoreCase = true) || it.contains("BUILD FAILED", ignoreCase = true) }) {
            val failIdx = logLines.indexOfFirst { it.contains("FAILED") }.takeIf { it >= 0 }
            found[BuildErrorCategory.UNKNOWN] = BuildDiagnostic(
                category = BuildErrorCategory.UNKNOWN,
                summary = "Build failed with an unclassified Gradle task error.",
                lineReference = failIdx?.plus(1),
                matchedExcerpt = SecretRedactor.redact(failIdx?.let { logLines[it] } ?: "BUILD FAILED").take(240),
                confidence = 0.50f,
                actionableGuidance = "Inspect the full raw build log above or send the redacted failure block to an AI agent for root-cause inspection."
            )
        }
        return found.values.toList()
    }
}
