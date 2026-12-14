#!/usr/bin/env bash
# Proves that the library module builds inside somebody else's app. It writes a throwaway app
# shaped like the consumer this library was built for (a Tauri Android project): AGP and Kotlin on
# the buildscript classpath, no version catalog, android.builtInKotlin=false, the app on JVM 1.8,
# compileSdk 37, minSdk 24, R8 on release, WorkManager 2.12.0. The library is included as a
# subproject straight from this checkout, and both build types are assembled.
#
#   tools/consumer-build.sh                    AGP 9.3.1 + Kotlin 2.2.10, the app passes -Xskip-metadata-version-check
#   KOTLIN=2.3.21 FLAG=0 tools/consumer-build.sh   a newer compiler needs no flag
#   FLAG=0 tools/consumer-build.sh             Kotlin 2.2.10 without the flag: fails, and prints why
set -uo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
agp=${AGP:-9.3.1}; kotlin=${KOTLIN:-2.2.10}; flag=${FLAG:-1}
dir=$(mktemp -d "${TMPDIR:-/tmp}/openui-consumer.XXXXXX")
trap 'rm -rf "$dir"' EXIT
mkdir -p "$dir/app/src/main/kotlin/com/example/consumer"
[ -f "$here/local.properties" ] && cp "$here/local.properties" "$dir/"

cat > "$dir/settings.gradle" <<SETTINGS
include ':app'
include ':openui-notification'
project(':openui-notification').projectDir = new File('$here/openui-notification')
SETTINGS
cat > "$dir/build.gradle.kts" <<ROOT
buildscript {
    repositories { google(); mavenCentral() }
    dependencies {
        classpath("com.android.tools.build:gradle:$agp")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlin")
    }
}
allprojects {
    repositories { google(); mavenCentral() }
}
ROOT
cat > "$dir/gradle.properties" <<PROPS
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
org.gradle.configuration-cache=true
android.useAndroidX=true
android.builtInKotlin=false
android.newDsl=false
PROPS
cat > "$dir/app/build.gradle.kts" <<APP
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    compileSdk = 37
    namespace = "com.example.consumer"
    defaultConfig {
        applicationId = "com.example.consumer"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        getByName("release") {
            optimization { enable = true }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
        $([ "$flag" = 1 ] && echo 'freeCompilerArgs.add("-Xskip-metadata-version-check")')
    }
}

dependencies {
    implementation(project(":openui-notification"))
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
}
APP
cat > "$dir/app/src/main/AndroidManifest.xml" <<'MANIFEST'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <application android:label="consumer">
        <meta-data android:name="dev.shinyaigeek.openui.notification.host" android:value="com.example.consumer.Host" />
    </application>
</manifest>
MANIFEST
cat > "$dir/app/src/main/kotlin/com/example/consumer/Host.kt" <<'KOTLIN'
package com.example.consumer

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.shinyaigeek.openui.notification.OpenUINotificationHost
import dev.shinyaigeek.openui.notification.OpenUINotifications
import dev.shinyaigeek.openui.notification.Presentation
import dev.shinyaigeek.openui.notification.plan.NotificationPlan
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.ToolProvider

// Everything an app touches: the host, a program shown whole (a push), and a stream from a worker.
class Host : OpenUINotificationHost() {
    override val tools: ToolProvider get() = ToolProvider.None
    override fun channel(context: Context, key: String): Presentation = Presentation("answers", android.R.drawable.stat_notify_chat, freeReply = "Reply")
    override suspend fun onAction(context: Context, key: String, event: ActionEvent) {
        if (event.type == ActionEvent.ContinueConversation) OpenUINotifications.show(context, key, "root = TextContent(\"ok\")")
    }
}

class Answer(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val stream = OpenUINotifications.stream(applicationContext, "thread")
        stream.begin()
        stream.append("root = TextContent(\"hello\")")
        stream.finish()
        val plan: NotificationPlan = OpenUINotifications.plan(applicationContext, "thread")
        return if (plan.title == null) Result.success() else Result.failure()
    }
}
KOTLIN

echo "consumer build: AGP $agp, Kotlin plugin $kotlin, Gradle $("$here/gradlew" --version | sed -n 's/^Gradle //p'), app JVM 1.8, -Xskip-metadata-version-check in the app: $([ "$flag" = 1 ] && echo yes || echo no)"
out=$("$here/gradlew" -p "$dir" --no-daemon -q :app:assembleDebug :app:assembleRelease 2>&1)
status=$?
if [ $status -eq 0 ]; then
  echo "BUILD SUCCESSFUL: $(cd "$dir" && ls app/build/outputs/apk/*/*.apk | tr '\n' ' ')"
  # The host is only named in the manifest; the library's consumer rule is what keeps it through R8.
  echo "host class in the minified APK: $(unzip -p "$dir/app/build/outputs/apk/release/app-release-unsigned.apk" 'classes*.dex' | strings | grep -c 'com/example/consumer/Host;')"
  echo "resolved on the release runtime classpath:"
  "$here/gradlew" -p "$dir" --no-daemon -q :app:dependencies --configuration releaseRuntimeClasspath 2>/dev/null |
    grep -oE "(androidx.core:core|org.jetbrains.kotlin:kotlin-stdlib|com.openui:openui-lang|org.jetbrains.kotlinx:kotlinx-coroutines-core|androidx.work:work-runtime):[^ ]+( -> [^ ]+)?" |
    sed -E 's/:[^: ]+ -> /:/' | sort -u | sed 's/^/  /'
else
  echo "BUILD FAILED"
  grep -E "^e: |What went wrong|metadata|> " <<<"$out" | cut -c1-400 | head -12
fi
exit $status
