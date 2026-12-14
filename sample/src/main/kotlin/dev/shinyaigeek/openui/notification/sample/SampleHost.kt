package dev.shinyaigeek.openui.notification.sample

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import dev.shinyaigeek.openui.notification.OpenUINotificationHost
import dev.shinyaigeek.openui.notification.Presentation
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.ToolProvider

/**
 * The app's side. It is named in the manifest and holds no state: the library creates it again in
 * whatever process a tap lands in.
 */
class SampleHost : OpenUINotificationHost() {
    override val tools: ToolProvider get() = ToolProvider { Tasks.tools[it] }

    /** The library's default, unless a test asked for a faster pace to see what the platform does with it. */
    override val updateIntervalMs: Long get() = interval ?: super.updateIntervalMs

    /** The app's own channel and icon; the library's default channel is not used. */
    override fun channel(context: Context, key: String): Presentation {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(Channel) == null) {
                manager.createNotificationChannel(NotificationChannel(Channel, "Assistant", NotificationManager.IMPORTANCE_HIGH))
            }
        }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Presentation(Channel, R.drawable.ic_assistant, title = "Assistant", freeReply = "Reply", contentIntent = open)
    }

    override suspend fun onAction(context: Context, key: String, event: ActionEvent) {
        Log.i("OpenUISample", "action on $key: ${event.toValue().toJson()}")
        // The next user turn. A real app calls its model here; this one plays the next scripted answer.
        if (event.type == ActionEvent.ContinueConversation) Assistant.answer(context, key, event.humanFriendlyMessage)
    }

    companion object {
        private const val Channel = "assistant"

        /** Set by `StreamReceiver --el interval <ms>`, for `tools/count-posts.sh`. Lives as long as the process. */
        @Volatile var interval: Long? = null
    }
}
