plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.feature.settings"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:preferences"))
    implementation(project(":core:designsystem"))
}
