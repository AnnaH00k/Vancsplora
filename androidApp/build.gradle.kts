import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// Notifications need a Firebase project of one's own. Its four values are in local.properties or given to Gradle, never in
// the project. Without them the app builds and runs, and nothing about notifications is offered.
val local = Properties().apply { providers.fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orNull?.let { load(it.reader()) } }
fun firebase(name: String): String = "vancsplora.fcm.$name".let { providers.gradleProperty(it).orNull ?: local.getProperty(it) }.orEmpty().trim()

android {
    namespace = "tech.hookin.vancsplora"
    compileSdk {
        version = release(libs.versions.android.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.android.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "tech.hookin.vancsplora"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
        mapOf("PROJECT" to "projectId", "APP" to "appId", "KEY" to "apiKey", "SENDER" to "senderId").forEach { (field, name) ->
            buildConfigField("String", "FCM_$field", "\"${firebase(name).filter { it.isLetterOrDigit() || it in "-_:." }}\"")
        }
        // For the family's own build only, see deploy/README.md. Empty everywhere else.
        val family = providers.gradleProperty("vancsplora.family").orNull ?: local.getProperty("vancsplora.family").orEmpty()
        buildConfigField("String", "FAMILY", "\"${family.filter { it.isLetterOrDigit() || it == '-' }}\"")
    }
    buildFeatures { buildConfig = true }

    buildTypes {
        release {
            // Shrinking only these packages broke Kotlin's own text functions, and the app stopped at the start with an
            // IllegalAccessError. It would save about 8 MB. Before turning it on again, start a release build on a phone.
            optimization { enable = false }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity.compose)
    // For saying where one is while the app is closed.
    implementation(libs.androidx.work)
    // Only the messages. No analytics, and no plugin that would read a file of keys from the project.
    implementation(libs.firebase.messaging)
    constraints {
        // Firebase asks for a version from 2019, with which asking for permissions may fail. The app itself uses none of it.
        implementation(libs.androidx.fragment)
    }
}
