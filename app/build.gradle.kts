import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}
fun oauthClientId(property: String): String {
    val value = (providers.gradleProperty(property).orNull ?: localProps.getProperty(property)).orEmpty().trim()
    require(value.matches(Regex("[A-Za-z0-9_-]*"))) { "Invalid OAuth client ID in $property" }
    return "\"$value\""
}

val defaultPayloadUrl = providers.gradleProperty("narutamaEmbeddedPayloadUrl").orNull
    ?: "https://github.com/ramdanseptiawan/narutama-android-devkit/releases/download/runtime-payload-v1/narutama-arm64-payload-v1.zip"
val defaultPayloadSha256 = providers.gradleProperty("narutamaEmbeddedPayloadSha256").orNull
    ?: "b0a117484a51a2e4401528fe158149eaa9f3451a0d7f0a40b72f8a0e2b576f1e"
val cachedPayloadDir = rootProject.file(".gradle/narutama-arm64-payload-v1")

val embeddedPayload: File = (
    providers.gradleProperty("narutamaEmbeddedPayload").orNull
        ?: localProps.getProperty("narutamaEmbeddedPayload")
        ?: rootProject.file("../narutama-arm64-payload").takeIf { it.isDirectory }?.absolutePath
)?.let { file(it) } ?: cachedPayloadDir

val prepareEmbeddedRuntimePayload by tasks.registering {
    description = "Auto-downloads the pinned ARM64 runtime payload from GitHub Releases if absent."
    inputs.property("embeddedPayloadPath", embeddedPayload.absolutePath)
    inputs.property("defaultPayloadUrl", defaultPayloadUrl)
    inputs.property("defaultPayloadSha256", defaultPayloadSha256)
    doLast {
        val assets = embeddedPayload.resolve("assets/narutama-embedded")
        val archive = assets.resolve("payload.zip")

        if (!archive.isFile || archive.length() == 0L) {
            logger.lifecycle("ARM64 runtime payload not found at ${embeddedPayload.absolutePath}.")
            logger.lifecycle("Downloading pinned payload from $defaultPayloadUrl ...")
            embeddedPayload.mkdirs()
            val tempZip = File.createTempFile("narutama-payload-", ".zip.part", embeddedPayload.parentFile)
            try {
                var currentUrl = defaultPayloadUrl
                var redirects = 0
                var conn: HttpURLConnection
                while (true) {
                    conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 30_000
                        readTimeout = 120_000
                        setRequestProperty("User-Agent", "Narutama-Gradle-Payload-Fetcher/1.0")
                    }
                    val code = conn.responseCode
                    if (code in 301..308) {
                        val loc = conn.getHeaderField("Location") ?: error("Redirect without Location header")
                        conn.disconnect()
                        require(++redirects <= 10) { "Too many HTTP redirects downloading runtime payload." }
                        currentUrl = URI(currentUrl).resolve(loc).toString()
                    } else if (code == 200) {
                        break
                    } else {
                        conn.disconnect()
                        error(
                            "Failed to download ARM64 runtime payload (HTTP $code) from $defaultPayloadUrl. " +
                                "Ensure the GitHub Release asset is uploaded, or set -PnarutamaEmbeddedPayload=/path/to/payload."
                        )
                    }
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var nextLog = 100L * 1024L * 1024L
                conn.inputStream.use { raw ->
                    DigestInputStream(raw, digest).use { input ->
                        FileOutputStream(tempZip).use { out ->
                            val buf = ByteArray(65536)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                downloaded += read
                                if (downloaded >= nextLog) {
                                    logger.lifecycle("  Downloaded ${downloaded / (1024 * 1024)} MiB...")
                                    nextLog += 100L * 1024L * 1024L
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                check(actualSha.equals(defaultPayloadSha256, ignoreCase = true)) {
                    "Downloaded ARM64 payload SHA-256 mismatch: expected $defaultPayloadSha256, got $actualSha."
                }
                logger.lifecycle("Verified SHA-256 ($actualSha). Extracting payload...")
                val canonicalRoot = embeddedPayload.canonicalFile
                ZipInputStream(tempZip.inputStream().buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val outFile = File(canonicalRoot, entry.name).canonicalFile
                        check(outFile.path.startsWith(canonicalRoot.path + File.separator)) {
                            "Blocked unsafe ZIP entry path: ${entry.name}"
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out -> zis.copyTo(out) }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } finally {
                tempZip.delete()
            }
        }
    }
}

val verifyEmbeddedRuntimePayload by tasks.registering {
    dependsOn(prepareEmbeddedRuntimePayload)
    description = "Checks the pure-Kotlin ARM64 runtime payload used by the installable Narutama APK."
    inputs.property("embeddedPayloadPath", embeddedPayload.absolutePath)
    doLast {
        val payload = embeddedPayload
        val assets = payload.resolve("assets/narutama-embedded")
        val native = payload.resolve("jniLibs/arm64-v8a")
        val archive = assets.resolve("payload.zip")
        val mappings = assets.resolve("native.tsv")
        val missing = listOf(
            archive, mappings, assets.resolve("version"),
            native.resolve("libnarutama_jvm_runner.so"),
            native.resolve("libnarutama_aapt2.so")
        ).filterNot { it.isFile && it.length() > 0 }
        check(missing.isEmpty()) {
            "ARM64 runtime is incomplete: ${missing.joinToString { it.relativeTo(payload).invariantSeparatorsPath }}."
        }
        val unmapped = mappings.readLines().mapNotNull { line ->
            line.split('\t').getOrNull(2)?.takeUnless { native.resolve(it).isFile }
        }.distinct()
        check(unmapped.isEmpty()) { "ARM64 runtime is missing native files: ${unmapped.joinToString()}." }
        ZipFile(archive).use { zip ->
            val required = listOf("jdk/release", "sdk/platforms/android-36/android.jar")
            val absent = required.filter { zip.getEntry(it)?.isDirectory != false }
            check(absent.isEmpty()) { "ARM64 runtime archive is missing: ${absent.joinToString()}." }
        }
    }
}
tasks.matching {
    it.name in setOf(
        "mergeDebugAssets", "mergeReleaseAssets",
        "mergeDebugJniLibFolders", "mergeReleaseJniLibFolders",
        "packageDebug", "packageRelease", "packageDebugBundle", "packageReleaseBundle",
        "assembleDebug", "assembleRelease", "bundleDebug", "bundleRelease"
    )
}.configureEach {
    dependsOn(verifyEmbeddedRuntimePayload)
}

android {
    namespace = "id.narutama.devkit"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.narutama.devkit.standalone"
        minSdk = 31
        targetSdk = 36
        versionCode = 100
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GITHUB_OAUTH_CLIENT_ID", oauthClientId("narutamaGitHubOAuthClientId"))
        buildConfigField("String", "GITLAB_OAUTH_CLIENT_ID", oauthClientId("narutamaGitLabOAuthClientId"))
        ndk { abiFilters.add("arm64-v8a") }
    }

    buildTypes {
        if (providers.gradleProperty("narutamaValidationInstall").orNull == "true") {
            debug {
                applicationIdSuffix = ".validation"
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Local V1.0 verification builds sign with debug key unless external release keystore is supplied
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols.add("**/libnarutama_*.so")
    }

    androidResources.noCompress.add("zip")
    sourceSets.named("main") {
        assets.directories.add(embeddedPayload.resolve("assets").path)
        jniLibs.directories.add(embeddedPayload.resolve("jniLibs").path)
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:preferences"))
    implementation(project(":core:runtime-api"))
    implementation(project(":core:runtime-termux"))
    implementation(project(":core:filesystem"))
    implementation(project(":core:editor"))
    implementation(project(":core:terminal"))
    implementation(project(":core:designsystem"))

    implementation(project(":feature:home"))
    implementation(project(":feature:projects"))
    implementation(project(":feature:workspace"))
    implementation(project(":feature:environment"))
    implementation(project(":feature:build"))
    implementation(project(":feature:agents"))
    implementation(project(":feature:terminal"))
    implementation(project(":feature:git"))
    implementation(project(":feature:settings"))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
