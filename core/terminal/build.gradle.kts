plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.core.terminal"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:designsystem"))
    testImplementation(libs.junit)
}
