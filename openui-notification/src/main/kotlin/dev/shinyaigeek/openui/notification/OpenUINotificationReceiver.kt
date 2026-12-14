package dev.shinyaigeek.openui.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.RemoteInput
import dev.shinyaigeek.openui.notification.internal.Renderer
import dev.shinyaigeek.openui.notification.internal.Sessions
import dev.shinyaigeek.openui.notification.internal.Wire
import dev.shinyaigeek.openui.notification.plan.ReplyTarget
import dev.shinyaigeek.openui.notification.runtime.Interaction
import com.openui.lang.OpenUIValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Where every tap and every reply in an OpenUI notification lands. The system fires a
 * PendingIntent and starts this process if it must; the intent carries the conversation's key and
 * one [Wire]. The receiver restores the session from disk, applies the gesture, saves, and posts
 * the notification again. The library's manifest declares it; an app does not register it.
 */
class OpenUINotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(Renderer.KeyExtra) ?: return
        val wire = Wire.decode(intent.getStringExtra(Renderer.WireExtra)) ?: return
        val words = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Renderer.ReplyKey)?.toString()
        val answer = intent.getIntExtra(Renderer.AnswerExtra, -1)
        val app = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                handle(app, key, wire, words, answer)
            } catch (e: Exception) {
                Log.e("OpenUINotification", "could not handle a gesture on $key", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun handle(context: Context, key: String, wire: Wire, words: String?, answer: Int) {
        if (wire is Wire.Dismissed) {
            Sessions.delete(context, key)
            return
        }
        val started = SystemClock.elapsedRealtime()
        val entry = Sessions.get(context, key)
        // A gesture made on an answer that has since been replaced is not applied to its replacement.
        val posted = entry.posts()
        if (answer == entry.answer) entry.atOnce {
            apply(entry, wire, words)
            entry.persist()
        }
        // A reply is always posted again, changed or not: that is what ends the spinner the shade shows on it.
        entry.settle(after = posted.takeIf { wire is Wire.Reply })
        Log.i("OpenUINotification", "$key: ${if (wire is Wire.Reply) "reply" else "tap"} applied and shown in ${SystemClock.elapsedRealtime() - started} ms")
    }

    private suspend fun apply(entry: Sessions.Entry, wire: Wire, words: String?) {
        when (wire) {
            is Wire.Tap -> wire.interactions.forEach { entry.session.dispatch(it) }
            is Wire.Reply -> when (val target = wire.target) {
                ReplyTarget.Assistant -> words?.trim()?.ifEmpty { null }?.let { entry.session.say(it) }
                is ReplyTarget.Field -> wire.value(words)?.let { value ->
                    entry.session.dispatch(Interaction.SetField(target.node, OpenUIValue.of(value), target.prop, target.componentType))
                    target.then?.let { entry.session.dispatch(it) }
                }
            }
            Wire.Dismissed -> Unit
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
