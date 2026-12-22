plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.core.editor"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(platform(libs.sora.editor.bom))
    implementation(libs.sora.editor)
    testImplementation(libs.junit)
}
