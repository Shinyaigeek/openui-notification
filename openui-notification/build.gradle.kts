import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

plugins {
    id("com.android.library")
}

// AGP 9 compiles Kotlin itself unless the build opts out with android.builtInKotlin=false. A build that
// opted out (Tauri's Android template does) needs the Kotlin plugin applied here instead.
if (providers.gradleProperty("android.builtInKotlin").orNull == "false") apply(plugin = "org.jetbrains.kotlin.android")

android {
    namespace = "dev.shinyaigeek.openui.notification"
    compileSdk = 37
    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        // Java 8 bytecode, so an app that still targets JVM 1.8 can inline this module's functions.
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    testOptions {
        unitTests.all { it.systemProperty("openui.fixtures", file("src/test/resources/fixtures/1.0").path) }
    }
}

tasks.withType<KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        // The parser and evaluator of com.openui:openui-lang are public but opt-in; this renderer is one
        // of the "OpenUI's own modules" kind of consumer, so it opts in once here and pins the version.
        optIn.add("com.openui.lang.OpenUIInternalApi")
        // openui-lang 1.3.0 carries Kotlin 2.4 metadata. A compiler older than 2.3 refuses to read it
        // unless told to. README, "Kotlin versions", has the measurement.
        val (major, minor) = project.getKotlinPluginVersion().split('.').map { it.toInt() }
        if (major == 2 && minor < 3) freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

dependencies {
    api("com.openui:openui-lang:1.3.0")
    api("androidx.core:core:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
}
