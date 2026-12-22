plugins {
    `kotlin-dsl`
}

group = "id.narutama.devkit.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    compileOnly("com.android.tools.build:gradle:${libs.versions.androidGradlePlugin.get()}")
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    compileOnly("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${libs.versions.kotlin.get()}")
}

gradlePlugin {
    plugins {
        register("narutamaAndroidLibrary") {
            id = "narutama.android.library"
            implementationClass = "id.narutama.devkit.buildlogic.NarutamaAndroidLibraryConventionPlugin"
        }
        register("narutamaAndroidCompose") {
            id = "narutama.android.compose"
            implementationClass = "id.narutama.devkit.buildlogic.NarutamaAndroidComposeConventionPlugin"
        }
        register("narutamaKotlinJvm") {
            id = "narutama.kotlin.jvm"
            implementationClass = "id.narutama.devkit.buildlogic.NarutamaKotlinJvmConventionPlugin"
        }
        register("narutamaEmbeddedPayload") {
            id = "narutama.embedded.payload"
            implementationClass = "id.narutama.devkit.buildlogic.NarutamaEmbeddedPayloadPlugin"
        }
    }
}
