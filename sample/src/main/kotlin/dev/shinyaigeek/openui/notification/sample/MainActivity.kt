package dev.shinyaigeek.openui.notification.sample

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.shinyaigeek.openui.notification.OpenUINotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Asks for the notification permission and starts each scripted answer. Everything else happens in the shade. */
class MainActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Default)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
        }
        column.addView(TextView(this).apply { text = "Each button streams a scripted answer into a notification. Pull the shade down." })
        for (replay in Assistant.replays) {
            column.addView(Button(this).apply {
                text = replay
                setOnClickListener { Assistant.stream(this@MainActivity, if (replay in setOf("brief", "name", "times", "seat", "done")) "dinner" else replay, replay) }
            })
        }
        setContentView(ScrollView(this).apply { addView(column) })
        // Conversations whose notification the system removed (a reboot, an update) are still on disk.
        scope.launch { Log.i("OpenUISample", "forgot ${OpenUINotifications.prune(applicationContext)} conversations with no notification") }
    }
}
