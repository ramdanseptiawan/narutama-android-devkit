package id.narutama.devkit.core.runtimetermux.standalone

import id.narutama.devkit.core.model.ProjectTemplate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun templateFiles(displayName: String, packageName: String, template: ProjectTemplate): Map<String, String> {
    val json = Json
    val pkgPath = packageName.replace('.', '/')
    val isJava = template == ProjectTemplate.JAVA_XML
    val repoPrefix =
        """System.getenv("NARUTAMA_MAVEN_REPO")?.let { path -> maven { url = uri(path); metadataSources { gradleMetadata(); mavenPom(); artifact() } } }; """

    val files = linkedMapOf(
        "settings.gradle.kts" to """
            pluginManagement {
                repositories { ${repoPrefix}google(); mavenCentral(); gradlePluginPortal() }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories { ${repoPrefix}google(); mavenCentral() }
            }
            rootProject.name = ${json.encodeToString(displayName)}
            include(":app")
        """.trimIndent() + "\n",
        "build.gradle.kts" to buildString {
            appendLine("plugins {")
            appendLine("    id(\"com.android.application\") version \"9.0.1\" apply false")
            if (!isJava) appendLine("    id(\"org.jetbrains.kotlin.plugin.compose\") version \"2.3.20\" apply false")
            appendLine("}")
        },
        "gradle.properties" to buildString {
            appendLine("android.useAndroidX=true")
            appendLine("kotlin.compiler.execution.strategy=in-process")
            if (isJava) appendLine("android.builtInKotlin=false")
        },
        "README.md" to "# $displayName\n\nBuild offline-first in Narutama with the bundled ARM64 Gradle runtime.\n",
        "app/src/main/AndroidManifest.xml" to """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application android:label="${displayName.replace("\"", "&quot;")}">
                    <activity android:name=".MainActivity" android:exported="true">
                        <intent-filter>
                            <action android:name="android.intent.action.MAIN" />
                            <category android:name="android.intent.category.LAUNCHER" />
                        </intent-filter>
                    </activity>
                </application>
            </manifest>
        """.trimIndent() + "\n"
    )

    if (isJava) {
        files["app/build.gradle.kts"] = """
            plugins { id("com.android.application") }
            android {
                namespace = "$packageName"
                compileSdk = 36
                buildToolsVersion = "36.0.0"
                defaultConfig {
                    applicationId = "$packageName"
                    minSdk = 26
                    targetSdk = 36
                    versionCode = 1
                    versionName = "1.0"
                }
            }
        """.trimIndent() + "\n"
        files["app/src/main/res/layout/activity_main.xml"] = """
            <?xml version="1.0" encoding="utf-8"?>
            <TextView xmlns:android="http://schemas.android.com/apk/res/android"
                android:id="@+id/message"
                android:layout_width="match_parent"
                android:layout_height="match_parent"
                android:gravity="center" />
        """.trimIndent() + "\n"
        files["app/src/main/java/$pkgPath/MainActivity.java"] = """
            package $packageName;

            import android.app.Activity;
            import android.os.Bundle;
            import android.widget.TextView;

            public final class MainActivity extends Activity {
                @Override public void onCreate(Bundle savedInstanceState) {
                    super.onCreate(savedInstanceState);
                    setContentView(R.layout.activity_main);
                    TextView message = findViewById(R.id.message);
                    message.setText(${json.encodeToString(displayName)});
                }
            }
        """.trimIndent() + "\n"
    } else {
        files["app/build.gradle.kts"] = """
            plugins {
                id("com.android.application")
                id("org.jetbrains.kotlin.plugin.compose")
            }

            android {
                namespace = "$packageName"
                compileSdk = 36
                defaultConfig {
                    applicationId = "$packageName"
                    minSdk = 26
                    targetSdk = 36
                    versionCode = 1
                    versionName = "1.0.0"
                }
                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }
                buildFeatures { compose = true }
            }

            dependencies {
                implementation(platform("androidx.compose:compose-bom:2024.12.01"))
                implementation("androidx.activity:activity-compose:1.10.1")
                implementation("androidx.compose.material3:material3")
            }
        """.trimIndent() + "\n"
        files["app/src/main/kotlin/$pkgPath/MainActivity.kt"] = """
            package $packageName

            import android.os.Bundle
            import androidx.activity.ComponentActivity
            import androidx.activity.compose.setContent
            import androidx.activity.enableEdgeToEdge
            import androidx.compose.foundation.layout.*
            import androidx.compose.material3.*
            import androidx.compose.runtime.*
            import androidx.compose.ui.Alignment
            import androidx.compose.ui.Modifier
            import androidx.compose.ui.unit.dp

            class MainActivity : ComponentActivity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    enableEdgeToEdge()
                    setContent {
                        MaterialTheme {
                            MainScreen()
                        }
                    }
                }
            }

            @Composable
            fun MainScreen() {
                var count by remember { mutableIntStateOf(1) }
                Scaffold { pad ->
                    Column(
                        modifier = Modifier.fillMaxSize().padding(pad).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(${json.encodeToString(displayName)}, style = MaterialTheme.typography.headlineMedium)
                        Button(onClick = { count++ }) { Text("Build #${'$'}count") }
                    }
                }
            }
        """.trimIndent() + "\n"
    }
    return files
}
