package dev.shinyaigeek.openui.notification.internal

import android.content.Context
import android.content.pm.PackageManager
import dev.shinyaigeek.openui.notification.OpenUINotificationHost

/** Finds the app's [OpenUINotificationHost] by the class name in the manifest, in whatever process asks. */
internal object Hosts {
    const val MetaData = "dev.shinyaigeek.openui.notification.host"

    @Volatile private var host: OpenUINotificationHost? = null

    fun get(context: Context): OpenUINotificationHost = host ?: synchronized(this) {
        host ?: create(context).also { host = it }
    }

    private fun create(context: Context): OpenUINotificationHost {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val name = info.metaData?.getString(MetaData)
            ?: error("No OpenUI notification host. Add <meta-data android:name=\"$MetaData\" android:value=\".YourHost\" /> inside <application>.")
        val className = if (name.startsWith(".")) context.packageName + name else name
        return try {
            Class.forName(className).getDeclaredConstructor().newInstance() as OpenUINotificationHost
        } catch (e: ReflectiveOperationException) {
            throw IllegalStateException("$className must be an OpenUINotificationHost with a public no-argument constructor", e)
        }
    }
}
