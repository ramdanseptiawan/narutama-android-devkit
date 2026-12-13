plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

val embeddedPayload = providers.gradleProperty("narutamaEmbeddedPayload").orNull?.let { file(it) }
embeddedPayload?.let {
    require(it.resolve("assets/narutama-embedded/payload.zip").isFile) { "Embedded runtime payload.zip is missing" }
    require(it.resolve("jniLibs/arm64-v8a/libnarutama_python.so").isFile) { "Embedded ARM64 Python launcher is missing" }
}

android {
    namespace = "id.narutama.devkit"
    compileSdk = 36

    defaultConfig {
        applicationId = "id.narutama.devkit"
        minSdk = 31
        targetSdk = 36
        versionCode = 100
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "EMBEDDED_RUNTIME", (embeddedPayload != null).toString())
        if (embeddedPayload != null) {
            ndk { abiFilters.add("arm64-v8a") }
        }
    }

    buildTypes {
        debug {
            if (embeddedPayload != null) applicationIdSuffix = ".standalone"
        }
        release {
            if (embeddedPayload != null) applicationIdSuffix = ".standalone"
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
        if (embeddedPayload != null) {
            jniLibs.useLegacyPackaging = true
            jniLibs.keepDebugSymbols.add("**/libnarutama_*.so")
        }
    }

    embeddedPayload?.let { payload ->
        androidResources.noCompress.add("zip")
        listOf("debug", "release").forEach { name ->
            sourceSets.named(name) { manifest.srcFile("src/embedded/AndroidManifest.xml") }
        }
        sourceSets.named("main") {
            assets.srcDir(payload.resolve("assets"))
            jniLibs.srcDir(payload.resolve("jniLibs"))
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

    implementation(project(":feature:onboarding"))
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
