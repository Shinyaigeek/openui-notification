package dev.shinyaigeek.openui.notification.runtime

import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue

/**
 * Something the person did to one node. A notification is drawn by the system's process, so a tap
 * comes back as data, never as a closure: every variant is a node key plus plain values, and
 * [encode] is what rides in the PendingIntent. The session looks the node up in the tree it
 * evaluates at that moment, so an interaction stays valid across re-parses and process restarts.
 */
sealed interface Interaction {
    val node: String

    /** Run the action plan in [prop], or continue the conversation with [label] when there is none. */
    data class Press(
        override val node: String,
        val label: String,
        val prop: String = "action",
        val validate: Boolean = false,
    ) : Interaction

    /** Write a field: through the `$binding` in [prop], else under the node's `name`. */
    data class SetField(
        override val node: String,
        val value: OpenUIValue,
        val prop: String = "value",
        val componentType: String? = null,
    ) : Interaction

    /** Write one entry of a record-valued field (a checkbox or switch of a group). */
    data class SetFieldEntry(
        override val node: String,
        val entry: String,
        val value: OpenUIValue,
        val prop: String = "value",
    ) : Interaction

    /** Renderer-local view state (the open tab, the carousel page); it is not program state. */
    data class SetView(override val node: String, val value: String?) : Interaction

    fun encode(): String = when (this) {
        is Press -> obj("press", "label" to OpenUIValue.of(label), "prop" to OpenUIValue.of(prop), "validate" to OpenUIValue.of(validate))
        is SetField -> obj("field", "value" to value, "prop" to OpenUIValue.of(prop), "componentType" to (componentType?.let { OpenUIValue.of(it) } ?: OpenUIValue.NULL))
        is SetFieldEntry -> obj("entry", "entry" to OpenUIValue.of(entry), "value" to value, "prop" to OpenUIValue.of(prop))
        is SetView -> obj("view", "value" to (value?.let { OpenUIValue.of(it) } ?: OpenUIValue.NULL))
    }

    private fun obj(kind: String, vararg rest: Pair<String, OpenUIValue>): String =
        OpenUIObject.of("kind" to OpenUIValue.of(kind), "node" to OpenUIValue.of(node), *rest).toJson()

    companion object {
        fun decode(json: String): Interaction? {
            val o = runCatching { OpenUIValue.fromJson(json) }.getOrNull() as? OpenUIObject ?: return null
            val node = o["node"]?.stringOrNull() ?: return null
            val prop = o["prop"]?.stringOrNull()
            return when (o["kind"]?.stringOrNull()) {
                "press" -> Press(node, o["label"]?.stringOrNull().orEmpty(), prop ?: "action", o["validate"]?.boolOrNull() == true)
                "field" -> SetField(node, o["value"] ?: OpenUIValue.NULL, prop ?: "value", o["componentType"]?.stringOrNull())
                "entry" -> SetFieldEntry(node, o["entry"]?.stringOrNull() ?: return null, o["value"] ?: OpenUIValue.NULL, prop ?: "value")
                "view" -> SetView(node, o["value"]?.stringOrNull())
                else -> null
            }
        }
    }
}
