import java.util.Properties
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}
val embeddedPayload = (
    providers.gradleProperty("narutamaEmbeddedPayload").orNull
        ?: localProps.getProperty("narutamaEmbeddedPayload")
        ?: rootProject.file("../narutama-arm64-payload").takeIf { it.isDirectory }?.absolutePath
)?.let { file(it) }
val runtimeSources = listOf("devkitd.py", "openai_agent.py").map { rootProject.file("runtime/bridge/$it") }
val verifyEmbeddedRuntimePayload by tasks.registering {
    description = "Checks the ARM64 runtime used by the installable Narutama APK."
    inputs.property("embeddedPayloadPath", embeddedPayload?.absolutePath.orEmpty())
    inputs.files(runtimeSources)
    doLast {
        val payload = checkNotNull(embeddedPayload) {
            "Narutama requires a real ARM64 runtime. Set -PnarutamaEmbeddedPayload=/path/to/payload to package the APK."
        }
        val assets = payload.resolve("assets/narutama-embedded")
        val native = payload.resolve("jniLibs/arm64-v8a")
        val archive = assets.resolve("payload.zip")
        val mappings = assets.resolve("native.tsv")
        val missing = listOf(
            archive, mappings, assets.resolve("version"),
            native.resolve("libnarutama_python.so"), native.resolve("libnarutama_jvm_runner.so"),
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
            val required = runtimeSources.map { it.name } + listOf("jdk/release", "sdk/platforms/android-36/android.jar")
            val absent = required.filter { zip.getEntry(it)?.isDirectory != false }
            check(absent.isEmpty()) { "ARM64 runtime archive is missing: ${absent.joinToString()}." }
            val outdated = runtimeSources.filter { source ->
                zip.getInputStream(zip.getEntry(source.name)).use { !it.readBytes().contentEquals(source.readBytes()) }
            }
            check(outdated.isEmpty()) {
                "ARM64 runtime contains outdated ${outdated.joinToString { it.name }}. Re-run runtime/standalone/package_dev_payload.py."
            }
        }
    }
}
tasks.matching {
    it.name in setOf(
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
        ndk { abiFilters.add("arm64-v8a") }
    }

    buildTypes {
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
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs.useLegacyPackaging = true
        jniLibs.keepDebugSymbols.add("**/libnarutama_*.so")
    }

    androidResources.noCompress.add("zip")
    embeddedPayload?.let { payload ->
        sourceSets.named("main") {
            assets.directories.add(payload.resolve("assets").path)
            jniLibs.directories.add(payload.resolve("jniLibs").path)
        }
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
