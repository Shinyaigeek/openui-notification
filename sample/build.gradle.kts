import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.shinyaigeek.openui.notification.sample"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.shinyaigeek.openui.notification.sample"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            // Minified, so the sample proves the library's consumer rules: the host is found by name after R8.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8)
        // openui-lang 1.3.0 brings kotlin-stdlib 2.4.21 onto this classpath, and a Kotlin compiler older
        // than 2.3 refuses to read 2.4 metadata. An app on Kotlin 2.2 needs this one line (or Kotlin 2.3).
        val (major, minor) = project.getKotlinPluginVersion().split('.').map { it.toInt() }
        if (major == 2 && minor < 3) freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    implementation(project(":openui-notification"))
    implementation("androidx.work:work-runtime:2.12.0")
    testImplementation("junit:junit:4.13.2")
}
