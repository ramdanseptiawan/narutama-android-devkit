plugins {
    id("narutama.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "id.narutama.devkit.core.database"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
