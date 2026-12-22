plugins {
    id("narutama.android.library")
    id("narutama.android.compose")
}

android {
    namespace = "id.narutama.devkit.feature.workspace"
}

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
