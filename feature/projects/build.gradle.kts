plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.feature.projects"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:security"))
}
