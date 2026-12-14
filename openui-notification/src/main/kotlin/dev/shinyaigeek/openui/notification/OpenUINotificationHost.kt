package dev.shinyaigeek.openui.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import dev.shinyaigeek.openui.notification.internal.DeviceLimits
import dev.shinyaigeek.openui.notification.plan.Limits
import dev.shinyaigeek.openui.notification.plan.NotificationPlan
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.ToolProvider

/** How the notifications of one conversation are presented: the parts a program does not decide. */
data class Presentation(
    /** A channel the app has created. The library creates none of the app's channels. */
    val channelId: String,
    @param:DrawableRes val smallIcon: Int,
    /** The title when the program has no heading, and the assistant's name in an exchange. */
    val title: String? = null,
    /** The label of a reply action that talks to the assistant when the program asks for no input. Null offers none. */
    val freeReply: String? = null,
    /** Fired by a tap on the notification itself: where the app shows what the shade left out. */
    val contentIntent: PendingIntent? = null,
) {
    companion object {
        /** The library's own channel ("Answers", default importance), created on first use, and its own icon. */
        fun default(context: Context): Presentation {
            if (Build.VERSION.SDK_INT >= 26) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager.getNotificationChannel(DefaultChannel) == null) {
                    manager.createNotificationChannel(NotificationChannel(DefaultChannel, context.getString(R.string.openui_notification_channel), NotificationManager.IMPORTANCE_DEFAULT))
                }
            }
            return Presentation(DefaultChannel, R.drawable.openui_notification_ic_small, title = context.applicationInfo.loadLabel(context.packageManager).toString())
        }

        const val DefaultChannel = "openui_notification"
    }
}

/**
 * The app's side of OpenUI notifications. Subclass it and name the subclass in the manifest:
 *
 * ```xml
 * <application>
 *     <meta-data android:name="dev.shinyaigeek.openui.notification.host" android:value=".MyHost" />
 * </application>
 * ```
 *
 * The subclass needs a no-argument constructor and must hold no state: a tap or a reply arrives in
 * a process that may have just started, and the library creates a fresh instance by class name to
 * find [library], [tools] and [onAction] again.
 */
abstract class OpenUINotificationHost {
    /** The components the model may use. */
    open val library: OpenUINotificationLibrary get() = OpenUINotificationLibrary.Default

    /** The tools behind `Query` and `Mutation`. */
    open val tools: ToolProvider get() = ToolProvider.None

    /**
     * The least time between two updates of this app's notifications. The platform drops updates of
     * a package that come faster than about five a second, and it may drop the last one; 250 ms
     * apart none were dropped on the emulators this was measured on. Raise it if the app updates
     * other notifications of its own at the same time: they share the allowance.
     */
    open val updateIntervalMs: Long get() = 300

    /** The channel, icon and fallback title of the conversation [key]. The default uses the library's own channel. */
    open fun channel(context: Context, key: String): Presentation = Presentation.default(context)

    /** How much a notification holds on this device. */
    open fun limits(context: Context): Limits = DeviceLimits.of(context)

    /** Last word on the notification before it is posted: a group, a colour, a category. */
    open fun customize(context: Context, key: String, plan: NotificationPlan, builder: NotificationCompat.Builder) {}

    /**
     * A press or a reply reached the host. `@ToAssistant` ([ActionEvent.ContinueConversation]) is the
     * next user turn: call the model and stream its answer into the same [key]. Until that stream
     * begins the notification says it is thinking.
     *
     * This runs inside the broadcast that delivered the tap, which the system allows about ten
     * seconds. Start the model call in a worker or a service and return.
     *
     * `@OpenUrl` only arrives here when it is one step among others; a button that does nothing but
     * open a link opens it directly. An activity cannot be started from here (see the README).
     */
    abstract suspend fun onAction(context: Context, key: String, event: ActionEvent)
}
