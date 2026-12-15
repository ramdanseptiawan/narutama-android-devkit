plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
}

android {
    namespace = "id.narutama.devkit.feature.workspace"
    compileSdk = 36
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:preferences"))
    implementation(project(":core:editor"))
    implementation(project(":core:terminal"))
    implementation(project(":feature:build"))
    implementation(project(":feature:git"))
    implementation(project(":feature:terminal"))
    implementation(libs.androidx.window)
    testImplementation(libs.junit)
}
