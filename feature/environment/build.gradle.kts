plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.feature.environment"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    implementation(project(":core:designsystem"))
}
