package dev.shinyaigeek.openui.notification.sample

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.runtime.Tool
import kotlinx.coroutines.delay

/** The app's own data behind `Query("listTasks")` and `Mutation("addTask")`. In memory: it is a demo. */
object Tasks {
    private val rows = mutableListOf(
        task("Call the dentist", "normal"),
        task("Renew the passport", "high"),
    )

    private fun task(title: String, priority: String) =
        OpenUIObject.of("title" to OpenUIValue.of(title), "priority" to OpenUIValue.of(priority))

    val tools: Map<String, Tool> = mapOf(
        "listTasks" to { _ -> OpenUIObject.of("rows" to OpenUIArray(rows.toList())) },
        "addTask" to { args ->
            delay(300)
            val title = (args as? OpenUIObject)?.get("title")?.stringOrNull()?.trim().orEmpty()
            require(title.isNotEmpty()) { "a task needs a title" }
            rows.add(task(title, (args as OpenUIObject)["priority"]?.stringOrNull() ?: "normal"))
            OpenUIObject.of("count" to OpenUIValue.of(rows.size))
        },
    )
}
