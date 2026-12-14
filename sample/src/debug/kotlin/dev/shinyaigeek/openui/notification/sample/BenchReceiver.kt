package dev.shinyaigeek.openui.notification.sample

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.launch

/**
 * Probes of what the notification shade accepts, run from a shell:
 *
 *     adb shell am broadcast -n dev.shinyaigeek.openui.notification.sample/.BenchReceiver --es test <name> [--ei n <number>]
 *
 * Each one posts plain platform notifications (no OpenUI involved) and logs under `OpenUIBench`.
 * The README's limits table says which probe produced which number.
 */
class BenchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(Channel, "Bench", NotificationManager.IMPORTANCE_LOW))
        val n = intent.getIntExtra("n", 0)
        when (val test = intent.getStringExtra("test")) {
            // Not a platform probe: prints the plan the library holds for a conversation, to compare with a screenshot.
            "plan" -> {
                val pending = goAsync()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                    val plan = dev.shinyaigeek.openui.notification.OpenUINotifications.plan(context, intent.getStringExtra("key") ?: "dinner")
                    plan.toString().chunked(3000).forEach { Log.i(Tag, "plan $it") }
                    val limits = SampleHost().limits(context)
                    val probe = "Friday, four people. Whose name goes on the booking?"
                    Log.i(Tag, "limits $limits; the probe line is ${limits.measure.widthDp(probe, 14f)}dp wide, ${limits.measure.lines(probe, 14f, limits.widthDp)} lines")
                    pending.finish()
                }
            }
            "fired" -> {
                val reply = RemoteInput.getResultsFromIntent(intent)
                val payload = intent.getStringExtra("payload")
                Log.i(Tag, "fired slot=${intent.getIntExtra("slot", -1)} payload=${payload?.length} reply=${reply?.keySet()?.associateWith { reply.getCharSequence(it) }}")
                if (intent.getBooleanExtra("activity", false)) {
                    val outcome = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    Log.i(Tag, "startActivity from the receiver: $outcome")
                }
                // A reply spins in the shade until the notification is posted again.
                if (reply != null) manager.notify(intent.getIntExtra("id", 1), base(context, "Replied").setRemoteInputHistory(arrayOf(reply.getCharSequence("k"))).build())
            }
            "height" -> {
                // A ruler of 8dp rows numbered by their top edge; the last row visible in a screenshot is the height.
                fun ruler() = RemoteViews(context.packageName, R.layout.bench_ruler).apply {
                    for (i in 0 until 60) addView(R.id.bench_ruler, RemoteViews(context.packageName, R.layout.bench_row).apply {
                        setTextViewText(R.id.bench_row, "${i * 8}dp ".repeat(12))
                    })
                }
                val builder = base(context, "Ruler").setStyle(NotificationCompat.DecoratedCustomViewStyle())
                    .setCustomContentView(ruler()).setCustomBigContentView(ruler())
                repeat(n) { builder.addAction(tap(context, it, "Act $it")) }
                if (intent.getBooleanExtra("chips", false)) {
                    builder.addAction(reply(context, 0, "Reply", RemoteInput.Builder("k").setChoices(arrayOf<CharSequence>("Good", "Fine", "Bad")).build()))
                }
                manager.notify(1, builder.build())
            }
            "actions" -> {
                val builder = base(context, "Five actions").setContentText("How many show?")
                repeat(n) { builder.addAction(tap(context, it, "Act $it")) }
                manager.notify(1, builder.build())
            }
            "reply" -> {
                val choices = arrayOf<CharSequence>("Good", "Fine", "Bad", "Skip", "Later", "Never")
                fun input(freeForm: Boolean, withChoices: Boolean) = RemoteInput.Builder("k").setLabel("Type here")
                    .setAllowFreeFormInput(freeForm).apply { if (withChoices) setChoices(choices.take(if (n > 0) n else 3).toTypedArray()) }.build()
                val builder = when (intent.getStringExtra("style")) {
                    "custom" -> base(context, "Reply probe").setStyle(NotificationCompat.DecoratedCustomViewStyle())
                        .setCustomBigContentView(RemoteViews(context.packageName, R.layout.bench_row).apply { setTextViewText(R.id.bench_row, "custom body") })
                    "bigtext" -> base(context, "Reply probe").setContentText("Body").setStyle(NotificationCompat.BigTextStyle().bigText("Big text body"))
                    else -> base(context, "Reply probe").setContentText("Body")
                }
                when (intent.getStringExtra("kind")) {
                    "free" -> builder.addAction(reply(context, 0, "Reply", input(true, false)))
                    "both" -> builder.addAction(reply(context, 0, "Reply", input(true, true)))
                    "choices" -> builder.addAction(reply(context, 0, "Choose", input(false, true)))
                    "two" -> builder.addAction(reply(context, 0, "Title", input(true, false))).addAction(reply(context, 1, "Priority", input(false, true)))
                    "mixed" -> builder.addAction(tap(context, 2, "Tap")).addAction(reply(context, 0, "Reply", input(true, true)))
                }
                manager.notify(1, builder.build())
            }
            "inbox" -> {
                val style = NotificationCompat.InboxStyle()
                repeat(n) { style.addLine("Line ${it + 1} of $n") }
                manager.notify(1, base(context, "Inbox").setContentText("collapsed").setStyle(style).apply { if (intent.getBooleanExtra("actions", false)) repeat(3) { addAction(tap(context, it, "Act $it")) } }.build())
            }
            "bigtext" -> {
                val text = (1..n).joinToString(" ") { "w$it" }
                val builder = base(context, "Big text").setContentText("collapsed").setStyle(NotificationCompat.BigTextStyle().bigText(text))
                if (intent.getBooleanExtra("actions", false)) repeat(3) { builder.addAction(tap(context, it, "Act $it")) }
                if (intent.getBooleanExtra("chips", false)) {
                    builder.addAction(reply(context, 0, "Reply", RemoteInput.Builder("k").setChoices(arrayOf<CharSequence>("Good", "Fine", "Bad")).build()))
                }
                manager.notify(1, builder.build())
            }
            "bitmap" -> {
                // One ARGB bitmap of n x n in a custom view.
                val outcome = runCatching {
                    val views = RemoteViews(context.packageName, R.layout.bench_image)
                    views.setImageViewBitmap(R.id.bench_image, Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF257DE0.toInt()) })
                    manager.notify(1, base(context, "Bitmap $n").setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomBigContentView(views).build())
                }
                Log.i(Tag, "bitmap side=$n bytes=${n.toLong() * n * 4} $outcome")
            }
            "bitmaps" -> {
                // `count` bitmaps of n x n, each in its own ImageView of one custom view.
                val count = intent.getIntExtra("count", 1)
                val outcome = runCatching {
                    val views = RemoteViews(context.packageName, R.layout.bench_ruler)
                    repeat(count) {
                        views.addView(R.id.bench_ruler, RemoteViews(context.packageName, R.layout.bench_image).apply {
                            setImageViewBitmap(R.id.bench_image, Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF257DE0.toInt()) })
                        })
                    }
                    manager.notify(1, base(context, "Bitmaps $count x $n").setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomBigContentView(views).build())
                }
                Log.i(Tag, "bitmaps count=$count side=$n bytes=${count.toLong() * n * n * 4} $outcome")
            }
            "picture" -> {
                val outcome = runCatching {
                    val picture = Bitmap.createBitmap(n, n / 2, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFF47230.toInt()) }
                    manager.notify(1, base(context, "Picture $n").setStyle(NotificationCompat.BigPictureStyle().bigPicture(picture)).build())
                }
                Log.i(Tag, "picture ${n}x${n / 2} bytes=${n.toLong() * (n / 2) * 4} $outcome")
            }
            "extras" -> {
                // A PendingIntent whose extras carry n characters, as an action of a notification.
                val outcome = runCatching {
                    val fire = Intent(context, BenchReceiver::class.java).setData(Uri.parse("bench://extras")).putExtra("test", "fired").putExtra("payload", "x".repeat(n))
                    val pending = PendingIntent.getBroadcast(context, 77, fire, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    manager.notify(1, base(context, "Extras $n").addAction(0, "Fire", pending).build())
                    if (intent.getBooleanExtra("send", false)) pending.send()
                }
                Log.i(Tag, "extras chars=$n $outcome")
            }
            "notification-extras" -> {
                val outcome = runCatching { manager.notify(1, base(context, "Own extras $n").addExtras(Bundle().apply { putString("payload", "x".repeat(n)) }).build()) }
                Log.i(Tag, "notification-extras chars=$n $outcome")
            }
            "rate" -> {
                // n updates of one notification, `gap` ms apart, each with its number in the title.
                val gap = intent.getLongExtra("gap", 100)
                val pending = goAsync()
                Thread {
                    manager.notify(1, base(context, "rate 0").build())
                    SystemClock.sleep(2000)
                    val start = SystemClock.elapsedRealtime()
                    var seen = 0
                    for (i in 1..n) {
                        manager.notify(1, base(context, "rate $i").build())
                        SystemClock.sleep(gap)
                        val shown = manager.activeNotifications.firstOrNull { it.id == 1 }?.notification?.extras?.getCharSequence("android.title")
                        if (shown == "rate $i") seen++
                    }
                    val ms = SystemClock.elapsedRealtime() - start
                    SystemClock.sleep(500)
                    val last = manager.activeNotifications.firstOrNull { it.id == 1 }?.notification?.extras?.getCharSequence("android.title")
                    Log.i(Tag, "rate n=$n gap=$gap ms=$ms readBackMatches=$seen last=$last")
                    pending.finish()
                }.start()
            }
            "trampoline" -> manager.notify(1, base(context, "Trampoline").addAction(tap(context, 0, "Open", activity = true)).build())
            else -> Log.w(Tag, "unknown test $test")
        }
    }

    private fun base(context: Context, title: String) = NotificationCompat.Builder(context, Channel)
        .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle(title).setOnlyAlertOnce(true)

    private fun fire(context: Context, slot: Int) = Intent(context, BenchReceiver::class.java)
        .setData(Uri.parse("bench://slot/$slot")).putExtra("test", "fired").putExtra("slot", slot)

    private fun tap(context: Context, slot: Int, label: String, activity: Boolean = false) = NotificationCompat.Action.Builder(
        0, label, PendingIntent.getBroadcast(context, slot, fire(context, slot).putExtra("activity", activity), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
    ).build()

    private fun reply(context: Context, slot: Int, label: String, input: RemoteInput): NotificationCompat.Action {
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(context, 100 + slot, fire(context, 100 + slot), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        return NotificationCompat.Action.Builder(0, label, pending).addRemoteInput(input).build()
    }

    private companion object {
        const val Tag = "OpenUIBench"
        const val Channel = "bench"
    }
}
