pluginManagement {
    // The versions come from gradle.properties, so tools/consumer-build.sh can swap them with -P.
    val agpVersion: String by settings
    val kotlinVersion: String by settings
    plugins {
        id("com.android.application") version agpVersion
        id("com.android.library") version agpVersion
        id("org.jetbrains.kotlin.android") version kotlinVersion
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "openui-notification"
include(":openui-notification", ":sample")
