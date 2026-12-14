package dev.shinyaigeek.openui.notification.internal

import android.app.Notification
import android.content.Context
import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.OpenUINotificationHost
import dev.shinyaigeek.openui.notification.plan.Body
import dev.shinyaigeek.openui.notification.plan.Dialogue
import dev.shinyaigeek.openui.notification.plan.Hints
import dev.shinyaigeek.openui.notification.plan.Message
import dev.shinyaigeek.openui.notification.plan.NotificationPlan
import dev.shinyaigeek.openui.notification.plan.Phase
import dev.shinyaigeek.openui.notification.plan.lower
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.Frame
import dev.shinyaigeek.openui.notification.runtime.OpenUISession
import dev.shinyaigeek.openui.notification.runtime.SavedSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** What is kept on disk for one conversation: the session, the exchange around it, and which answer this is. */
internal class SavedConversation(val session: SavedSession, val dialogue: Dialogue, val answer: Int) {
    fun toJson(): String = OpenUIObject.of(
        "session" to OpenUIValue.fromJson(session.toJson()),
        "turns" to OpenUIArray(dialogue.turns.map { OpenUIObject.of("person" to OpenUIValue.of(it.fromPerson), "text" to OpenUIValue.of(it.text)) }),
        "pending" to (dialogue.pending?.let { OpenUIValue.of(it) } ?: OpenUIValue.NULL),
        "answer" to OpenUIValue.of(answer),
    ).toJson()

    companion object {
        fun fromJson(json: String): SavedConversation? {
            val o = runCatching { OpenUIValue.fromJson(json) }.getOrNull() as? OpenUIObject ?: return null
            val turns = (o["turns"] as? OpenUIArray)?.items.orEmpty().mapNotNull { turn ->
                val entry = turn as? OpenUIObject ?: return@mapNotNull null
                Message(entry["person"]?.boolOrNull() == true, entry["text"]?.stringOrNull() ?: return@mapNotNull null)
            }
            return SavedConversation(
                SavedSession.fromJson(o["session"]?.toJson() ?: return null) ?: return null,
                Dialogue(turns, o["pending"]?.stringOrNull()),
                o["answer"]?.numberOrNull()?.toInt() ?: 0,
            )
        }
    }
}

/** The file name for a conversation key: the key when it is a plain name, else its SHA-256, so any string is a safe key. */
internal fun fileName(key: String): String =
    if (key.isNotEmpty() && key.length <= 80 && key.all { it.isLetterOrDigit() && it.code < 128 || it in "._-" } && !key.startsWith(".")) key
    else MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

/** The words of a plan, for the record of the exchange. */
internal fun NotificationPlan.gist(): String? = when (val shown = body) {
    is Body.BigText -> shown.text.text
    else -> listOfNotNull(title, text).joinToString(": ").ifEmpty { null }
}

/**
 * The live session of each conversation, and its copy on disk.
 *
 * A notification belongs to the system, which outlives this process: the app may be killed between
 * the push and the tap. So memory is only a cache here. Every change is written to
 * `files/openui-notification/<key>.json`, and the first touch in a new process rebuilds the
 * session from that file before anything is applied to it.
 */
internal object Sessions {
    class Entry(val key: String, val context: Context, private val host: OpenUINotificationHost, private val file: File, saved: SavedConversation?) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val writing = Mutex()

        @Volatile var dialogue: Dialogue = saved?.dialogue ?: Dialogue.None
            private set

        /** Counts the answers shown under this key. A tap made on an earlier answer is not applied to a later one. */
        @Volatile var answer: Int = saved?.answer ?: 0
            private set

        /** The next post is an answer nobody in the shade asked for, so it may make a sound. */
        @Volatile private var alert = false

        @Volatile var closed = false
            private set

        val session = OpenUISession(host.library.runtime, host.tools, saved?.session) { event -> onEvent(event) }

        init {
            // A query that returns later publishes a frame on its own; the first value is the one restored, which the shade already shows.
            scope.launch { session.frame.drop(1).collect { if (holding.get() == 0) Poster.request(this@Entry, host.updateIntervalMs) } }
        }

        private class Lowered(val frame: Frame, val dialogue: Dialogue, val plan: NotificationPlan)

        @Volatile private var lowered: Lowered? = null

        /** What the notification shows now. Lowered once per frame and exchange. */
        val plan: NotificationPlan
            get() {
                val frame = session.frame.value
                val dialogue = dialogue
                lowered?.takeIf { it.frame === frame && it.dialogue === dialogue }?.let { return it.plan }
                val presentation = host.channel(context, key)
                val plan = host.library.lower(frame, host.limits(context), dialogue, Hints(presentation.title, presentation.freeReply))
                lowered = Lowered(frame, dialogue, plan)
                return plan
            }

        /**
         * False while an answer nobody asked for has nothing to read yet. Its first post is the one that
         * rings and shows as a heads-up for a few seconds, so it waits for the first words; measured on
         * API 34, a heads-up of an empty notification was gone before the text arrived.
         */
        val worthPosting: Boolean
            get() = !alert || plan.let { it.phase != Phase.Streaming || it.text != null || it.body != Body.None }

        suspend fun notification(sequence: Long): Notification {
            val plan = plan
            val loud = alert
            alert = false
            return Renderer(context, key, host.channel(context, key), answer).build(plan, sequence, loud) { host.customize(context, key, plan, it) }
        }

        /** A new answer starts: what was shown and what the person said to it become history. */
        suspend fun begin(source: String, streaming: Boolean) {
            // Without the host's hints: a fallback title is not something the assistant said.
            val before = host.library.lower(session.frame.value, host.limits(context)).gist()
            alert = dialogue.pending == null
            dialogue = Dialogue((dialogue.turns + listOfNotNull(before?.let { Message(false, it) }, dialogue.pending?.let { Message(true, it) })).takeLast(MaxTurns))
            answer++
            session.replace(source, streaming)
            persist()
        }

        private suspend fun onEvent(event: ActionEvent) {
            if (event.type == ActionEvent.ContinueConversation) {
                dialogue = dialogue.copy(pending = event.humanFriendlyMessage)
                persist()
                Poster.request(this, host.updateIntervalMs)
            }
            host.onAction(context, key, event)
        }

        suspend fun persist() {
            if (closed) return
            val json = SavedConversation(session.save(), dialogue, answer).toJson()
            withContext(Dispatchers.IO) {
                writing.withLock {
                    // Write-then-rename: a kill mid-write leaves the previous file, never half of one.
                    val tmp = File(file.path + ".tmp")
                    tmp.writeText(json)
                    tmp.renameTo(file)
                }
            }
        }

        private val holding = java.util.concurrent.atomic.AtomicInteger()

        /**
         * Applies several changes as one: nothing is posted until [change] is done. A reply is two
         * interactions (write the field, press the button), and the frame between them is not one to show.
         */
        suspend fun <T> atOnce(change: suspend () -> T): T {
            holding.incrementAndGet()
            try { return change() } finally { holding.decrementAndGet() }
        }

        /** Everything a post depends on. Two equal states are the same notification, and posting the second is waste. */
        fun state(): Any = plan to answer

        suspend fun posts(): Long = Poster.newest(this)

        /** Waits until the shade shows the session's current frame; with [after], until a post newer than that one does. */
        suspend fun settle(after: Long? = null) = Poster.flush(this, host.updateIntervalMs, after)

        fun close() {
            closed = true
            scope.cancel()
            session.close()
        }
    }

    private const val MaxTurns = 12
    private val opening = Mutex()
    private val open = HashMap<String, Entry>()

    private fun file(context: Context, key: String) = File(context.filesDir, "openui-notification/${fileName(key)}.json")

    suspend fun get(context: Context, key: String): Entry = opening.withLock {
        open.getOrPut(key) {
            val app = context.applicationContext
            val file = file(app, key).also { it.parentFile?.mkdirs() }
            val saved = withContext(Dispatchers.IO) { if (file.exists()) SavedConversation.fromJson(file.readText()) else null }
            Entry(key, app, Hosts.get(app), file, saved)
        }
    }

    /**
     * Deletes the saved conversations whose notification is not among [shown], the ones in the shade.
     * A conversation this process holds open is kept; its notification may simply not be posted yet.
     */
    suspend fun prune(context: Context, shown: Set<String>): Int = opening.withLock {
        val keep = (shown + open.keys).map { "${fileName(it)}.json" }.toSet()
        withContext(Dispatchers.IO) {
            File(context.applicationContext.filesDir, "openui-notification").listFiles().orEmpty()
                .filter { it.name.endsWith(".json") && it.name !in keep }.count { it.delete() }
        }
    }

    suspend fun delete(context: Context, key: String) = opening.withLock {
        open.remove(key)?.close()
        file(context.applicationContext, key).delete()
    }
}
