package dev.shinyaigeek.openui.notification.sample

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.OpenUINotifications
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** One chunk of a recorded stream: the text, and how long after the previous chunk it arrived. */
class Chunk(val delayMs: Long, val text: String)

/**
 * The stand-in for a model. It does not understand anything: each message a notification can send
 * has one scripted answer in `assets/replays`, and a message it does not know gets a fixed reply.
 */
object Assistant {
    /** What each scripted `@ToAssistant` message is answered with. */
    val answers = mapOf(
        "Hold the table" to "name",
        "Show other times" to "times",
        "Book the table" to "seat",
        "Choose the seat" to "done",
    )

    val replays = listOf("brief", "name", "times", "seat", "done", "chart", "steps", "panel", "tasks")

    /** The answer to a message with no script: said outright, so nobody takes the sample for a model. */
    fun unscripted(message: String): String {
        val quoted = OpenUIValue.of(message.take(80)).toJson()
        return "root = Stack([CardHeader(\"Sample assistant\"), TextContent(\"You said: \" + $quoted), TextContent(\"I am a script, not a model. I only answer the buttons of the dinner exchange.\")])\n"
    }

    /** A recording is JSON Lines: `{"t": <ms since the previous chunk>, "text": "<chunk>"}`. */
    fun read(context: Context, name: String): List<Chunk> =
        context.assets.open("replays/$name.jsonl").bufferedReader().readLines().filter { it.isNotBlank() }.map {
            val line = OpenUIValue.fromJson(it) as OpenUIObject
            Chunk(line["t"]!!.numberOrNull()!!.toLong(), line["text"]!!.stringOrNull()!!)
        }

    fun answer(context: Context, key: String, message: String) {
        val replay = answers[message]
        if (replay != null) stream(context, key, replay, thinkMs = 1500) else stream(context, key, "", thinkMs = 1500, program = unscripted(message))
    }

    /** Streams an answer into the conversation [key] from a worker, as a model call would. */
    fun stream(context: Context, key: String, replay: String, speed: Float = 1f, thinkMs: Long = 0, program: String? = null, fresh: Boolean = false) {
        val request = OneTimeWorkRequest.Builder(ReplayWorker::class.java)
            // Data.Builder, not workDataOf: work-runtime 2.12.0 is built for JVM 11 and its inline helpers cannot be inlined into JVM 1.8 code.
            .setInputData(Data.Builder().putString("key", key).putString("replay", replay).putFloat("speed", speed).putLong("think", thinkMs).putString("program", program).putBoolean("fresh", fresh).build())
            // After a kill WorkManager waits this long before the second run; ten seconds is its floor.
            .setBackoffCriteria(BackoffPolicy.LINEAR, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
            // Before API 31 expedited work is a foreground service, which this sample does not set up.
            .apply { if (Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("stream:$key", ExistingWorkPolicy.REPLACE, request)
    }
}

/**
 * Plays a recorded answer into a notification with its timing. It is a worker because nothing of
 * the app is on screen while a notification streams, and because the broadcast that delivered the
 * tap has to return within seconds. If the process is killed mid-answer WorkManager runs this
 * again; the notification's session kept what had arrived, so the second run continues after it.
 */
class ReplayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val key = inputData.getString("key") ?: return Result.failure()
        val speed = inputData.getFloat("speed", 1f)
        val chunks = inputData.getString("program")?.let { listOf(Chunk(0, it)) } ?: Assistant.read(applicationContext, inputData.getString("replay") ?: "brief")
        val full = chunks.joinToString("") { it.text }
        // A new subject under a key that was used before: forget the exchange that was there.
        if (inputData.getBoolean("fresh", false) && runAttemptCount == 0) OpenUINotifications.cancel(applicationContext, key)
        val stream = OpenUINotifications.stream(applicationContext, key)
        val received = stream.received()
        val resuming = runAttemptCount > 0 && stream.isStreaming && full.startsWith(received)
        if (!resuming) {
            // The time a model takes before its first token. The notification says it is thinking meanwhile.
            delay(inputData.getLong("think", 0))
            stream.begin()
        }
        val sent = if (resuming) received.length else 0
        var offset = 0
        for (chunk in chunks) {
            offset += chunk.text.length
            if (offset <= sent) continue
            delay((chunk.delayMs / speed).toLong())
            stream.append(chunk.text)
        }
        stream.finish()
        return Result.success()
    }
}

/**
 * Starts an answer from a shell, the way a push would:
 *
 *     adb shell am broadcast -n dev.shinyaigeek.openui.notification.sample/.StreamReceiver --es replay brief
 *
 * `--ez whole true` shows the program at once instead of streaming it, as an app does with a
 * program that arrived complete in an FCM data message. `--ez fresh true` forgets what the
 * conversation held before. `--es key <name>` picks the conversation (default `dinner`).
 * `--es program '<OpenUI Lang>'` shows a program of your own (write `\n` between statements).
 */
class StreamReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra("key") ?: "dinner"
        val replay = intent.getStringExtra("replay") ?: "brief"
        val fresh = intent.getBooleanExtra("fresh", false)
        SampleHost.interval = intent.getLongExtra("interval", 0).takeIf { it > 0 }
        val program = intent.getStringExtra("program")
        if (program != null) {
            Assistant.stream(context, key, replay, program = program.replace("\\n", "\n"), fresh = fresh)
        } else if (intent.getBooleanExtra("whole", false)) {
            val program = Assistant.read(context, replay).joinToString("") { it.text }
            Assistant.stream(context, key, replay, program = program, fresh = fresh)
        } else {
            Assistant.stream(context, key, replay, intent.getFloatExtra("speed", 1f), fresh = fresh)
        }
    }
}
