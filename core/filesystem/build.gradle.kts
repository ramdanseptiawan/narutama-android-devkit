plugins {
    id("narutama.android.library")
}

android {
    namespace = "id.narutama.devkit.core.filesystem"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
}
