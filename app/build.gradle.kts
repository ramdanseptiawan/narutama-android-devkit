import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    id("narutama.android.compose")
    id("narutama.embedded.payload")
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

val embeddedPayload: File = extensions.extraProperties.get("narutamaEmbeddedPayloadDir") as File

android {
    namespace = "id.narutama.devkit"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.narutama.devkit.standalone"
        minSdk = 31
        targetSdk = 36
        versionCode = 101
        versionName = "0.1.0-preview.1"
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
            // Align the unsigned APK before signing it outside Gradle.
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
    val emulatorPreview = providers.gradleProperty("narutamaEmuDroidLite").orNull
        ?: localProps.getProperty("narutamaEmuDroidLite")
    if (emulatorPreview == "true") {
        val runtime = rootProject.file("build/emudroidlite-assets")
        check(runtime.resolve("emudroidlite/emudroid.wasm").isFile) {
            "Run runtime/emudroidlite/prepare.sh before enabling EmuDroid Lite."
        }
        sourceSets.named("debug") {
            assets.directories.add(runtime.path)
            assets.directories.add(rootProject.file("runtime/emudroidlite/assets").path)
            val nativePreview = providers.gradleProperty("narutamaEmuDroidNative").orNull
                ?: localProps.getProperty("narutamaEmuDroidNative")
            if (nativePreview == "true") {
                val libs = rootProject.file("build/emudroid-native/libs")
                check(libs.resolve("arm64-v8a/libemudroid_preview.so").isFile) {
                    "Run runtime/emudroidlite/native/compile.sh before enabling native previews."
                }
                jniLibs.directories.add(libs.path)
            }
        }
    }
    sourceSets.named("main") {
        assets.directories.add(layout.buildDirectory.dir("generated/runtime-assets").get().asFile.path)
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
