plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.feature.agents"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
}
