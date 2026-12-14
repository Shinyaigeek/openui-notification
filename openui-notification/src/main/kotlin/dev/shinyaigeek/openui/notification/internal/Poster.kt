package dev.shinyaigeek.openui.notification.internal

import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one place that calls `notify`. The platform sheds updates of a package that arrive faster
 * than about five a second, without telling the app, and the update it sheds can be the last one
 * (both measured, see the README). So requests are coalesced here: a conversation that asks for
 * ten posts while one is waiting gets one post, of its newest frame, and posts of all conversations
 * are spaced by the host's interval. [flush] also reads the notification back, because another
 * part of the app may have spent the allowance.
 */
internal object Poster {
    const val NotificationId = 0x0A11
    const val SequenceExtra = "openui.notification.sequence"
    private const val Tag = "OpenUINotification"
    private const val ReadBackMs = 150L
    private const val Retries = 5

    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)

    private class Line(var entry: Sessions.Entry) {
        var requested = 0L
        val served = MutableStateFlow(0L)
        /** The number of the newest post of this conversation, and what it showed. */
        var sequence = 0L
        var shown: Any? = null
    }

    private val lines = LinkedHashMap<String, Line>()
    private var pump: Job? = null
    private var lastPost = 0L
    private var sequence = 0L
    private var interval = 300L

    /** Asks for the entry's current state to be shown, soon. Asking twice for one state is one post. */
    fun request(entry: Sessions.Entry, intervalMs: Long) {
        scope.launch { mark(entry, intervalMs, force = false) }
    }

    /** The number of the newest post of this conversation; pass it to [flush] to ask for one that is newer. */
    suspend fun newest(entry: Sessions.Entry): Long = withContext(confined) { lines[entry.key]?.sequence ?: 0L }

    /**
     * Returns when the shade shows the entry's current state, or when it is clear that it will not
     * (the notification is gone). With [after], at least one post newer than that number is made even
     * if nothing changed: the spinner the shade shows on a reply only ends when the notification is posted again.
     */
    suspend fun flush(entry: Sessions.Entry, intervalMs: Long, after: Long? = null) {
        var force = false
        repeat(Retries) {
            val (line, mark) = withContext(confined) {
                mark(entry, intervalMs, force || (after != null && (lines[entry.key]?.sequence ?: 0L) <= after))
            }
            line.served.first { it >= mark }
            delay(ReadBackMs)
            val shown = shown(entry) ?: return
            val (newest, settled) = withContext(confined) { line.sequence to (line.served.value >= line.requested && line.shown == entry.state()) }
            if (shown == newest && settled) return
            if (shown != newest) {
                Log.w(Tag, "post $newest of ${entry.key} did not reach the shade (it shows $shown); posting again")
                force = true
            }
        }
    }

    private fun mark(entry: Sessions.Entry, intervalMs: Long, force: Boolean): Pair<Line, Long> {
        interval = intervalMs
        val line = lines.getOrPut(entry.key) { Line(entry) }
        line.entry = entry
        // A post that is already waiting will show the newest state when its turn comes.
        val waiting = line.served.value < line.requested
        if (!waiting && (force || line.shown != entry.state())) line.requested++
        if (pump?.isActive != true) pump = scope.launch { run() }
        return line to line.requested
    }

    private suspend fun run() {
        while (true) {
            val line = lines.values.firstOrNull { it.served.value < it.requested } ?: return
            // The next conversation in line goes first next time, so one long stream does not starve the others.
            lines.remove(line.entry.key)
            lines[line.entry.key] = line
            val wait = lastPost + interval - SystemClock.elapsedRealtime()
            if (wait > 0) delay(wait)
            val upTo = line.requested
            val entry = line.entry
            if (!entry.closed && entry.worthPosting) {
                try {
                    line.sequence = ++sequence
                    line.shown = entry.state()
                    post(entry, line.sequence)
                } catch (e: Exception) {
                    Log.e(Tag, "could not post ${entry.key}", e)
                }
                lastPost = SystemClock.elapsedRealtime()
            }
            line.served.value = upTo
        }
    }

    private suspend fun post(entry: Sessions.Entry, sequence: Long) {
        val context = entry.context
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) {
            Log.w(Tag, "notifications are off for this app; ${entry.key} was not posted")
            return
        }
        val notification = entry.notification(sequence)
        try {
            manager.notify(entry.key, NotificationId, notification)
            if (Log.isLoggable(Tag, Log.DEBUG)) Log.d(Tag, "post $sequence of ${entry.key}")
        } catch (e: SecurityException) {
            Log.w(Tag, "posting ${entry.key} was refused", e)
        }
    }

    /** The sequence number of the post the shade holds for this conversation; null when it holds none. */
    private fun shown(entry: Sessions.Entry): Long? {
        val manager = entry.context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val active = manager.activeNotifications.firstOrNull { it.id == NotificationId && it.tag == entry.key } ?: return null
        return active.notification.extras.getLong(SequenceExtra, -1)
    }

    fun cancel(context: Context, key: String) {
        NotificationManagerCompat.from(context).cancel(key, NotificationId)
        scope.launch { lines.remove(key) }
    }
}
