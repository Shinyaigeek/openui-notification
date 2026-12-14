package dev.shinyaigeek.openui.notification

import android.app.NotificationManager
import android.content.Context
import dev.shinyaigeek.openui.notification.internal.Poster
import dev.shinyaigeek.openui.notification.internal.Sessions
import dev.shinyaigeek.openui.notification.plan.NotificationPlan
import dev.shinyaigeek.openui.notification.runtime.Interaction

/**
 * Shows OpenUI Lang answers as notifications. A conversation is named by a [key]: a stable string
 * the app chooses (a thread id, a topic). Every answer shown under one key replaces the one
 * before it in the same notification, which is posted with the key as its tag and [NotificationId]
 * as its id.
 */
object OpenUINotifications {
    /** The id of every notification this library posts; the tag tells conversations apart. */
    const val NotificationId: Int = Poster.NotificationId

    /** The writer for one conversation. Call it where the model's tokens arrive: a worker, a service, a messaging service. */
    suspend fun stream(context: Context, key: String): OpenUINotificationStream = OpenUINotificationStream(Sessions.get(context, key))

    /** Shows a whole program at once, e.g. one that arrived in a push message. Returns when it is in the shade. */
    suspend fun show(context: Context, key: String, program: String) {
        val entry = Sessions.get(context, key)
        entry.begin(program, streaming = false)
        entry.settle()
    }

    /** Removes the notification and forgets the conversation. */
    suspend fun cancel(context: Context, key: String) {
        Sessions.delete(context, key)
        Poster.cancel(context, key)
    }

    /**
     * Forgets conversations whose notification is gone without a swipe: the system removes an app's
     * notifications on a reboot, an update or a force stop, and tells nobody. A swipe and [cancel] clean
     * up after themselves. Returns how many were forgotten. Call it when the app starts, if at all:
     * a saved conversation is a few kilobytes.
     */
    suspend fun prune(context: Context): Int {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shown = manager.activeNotifications.filter { it.id == NotificationId }.mapNotNull { it.tag }.toSet()
        return Sessions.prune(context, shown)
    }

    /** What the notification of [key] shows now, read from disk if this process has not shown it yet. */
    suspend fun plan(context: Context, key: String): NotificationPlan = Sessions.get(context, key).plan

    /** Applies an interaction as if the person had tapped; the library's receiver takes the same road. */
    suspend fun dispatch(context: Context, key: String, interaction: Interaction) {
        val entry = Sessions.get(context, key)
        entry.session.dispatch(interaction)
        entry.persist()
        entry.settle()
    }
}

/**
 * Writes an answer into a notification as it arrives. Each call parses the new text, saves it and
 * returns; the notification is updated behind it no faster than the platform allows, so calling
 * per token is fine. [finish] returns when the final frame is in the shade.
 */
class OpenUINotificationStream internal constructor(private val entry: Sessions.Entry) {
    /** The text the notification holds, e.g. to resume a stream after the process was killed. */
    suspend fun received(): String = entry.session.save().source

    val isStreaming: Boolean get() = entry.session.frame.value.streaming

    /** Starts a new answer. Values the person entered are kept, and what was shown becomes history. */
    suspend fun begin(source: String = "") = entry.begin(source, streaming = true)

    suspend fun append(chunk: String) {
        entry.session.append(chunk)
        entry.persist()
    }

    suspend fun finish() {
        entry.session.finish()
        entry.persist()
        entry.settle()
    }
}
