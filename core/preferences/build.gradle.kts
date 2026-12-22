plugins {
    id("narutama.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "id.narutama.devkit.core.preferences"
}

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
}
