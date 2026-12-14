package dev.shinyaigeek.openui.notification.internal

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.plan.Gesture
import dev.shinyaigeek.openui.notification.plan.ReplyAction
import dev.shinyaigeek.openui.notification.plan.ReplyInput
import dev.shinyaigeek.openui.notification.plan.ReplyTarget
import dev.shinyaigeek.openui.notification.runtime.Interaction

/**
 * What a PendingIntent of a notification carries to the receiver, as JSON: the gesture to apply,
 * or where the words of a reply go. Nothing in it points at memory, so it means the same in a
 * process that was started to receive it.
 */
internal sealed interface Wire {
    data class Tap(val interactions: List<Interaction>) : Wire

    /** [options] maps the label of a chip back to the value the program stores; empty for free text. */
    data class Reply(val target: ReplyTarget, val options: List<ReplyInput.Option>) : Wire {
        /** What [words] stand for. Null when they are not an answer: the caption of a chip row was tapped, or the text is not one of the options. */
        fun value(words: String?): String? = when {
            words == null -> null
            options.isEmpty() -> words
            else -> options.firstOrNull { it.label == words }?.value
        }
    }

    /** The person swiped the notification away. */
    data object Dismissed : Wire

    fun encode(): String = when (this) {
        is Tap -> OpenUIObject.of("kind" to OpenUIValue.of("tap"), "interactions" to OpenUIArray(interactions.map { OpenUIValue.fromJson(it.encode()) }))
        is Reply -> {
            val field = target as? ReplyTarget.Field
            OpenUIObject(listOfNotNull(
                "kind" to OpenUIValue.of("reply"),
                field?.let { "node" to OpenUIValue.of(it.node) },
                field?.let { "prop" to OpenUIValue.of(it.prop) },
                field?.componentType?.let { "componentType" to OpenUIValue.of(it) },
                field?.then?.let { "then" to OpenUIValue.fromJson(it.encode()) },
                "options" to OpenUIArray(options.map { OpenUIObject.of("label" to OpenUIValue.of(it.label), "value" to OpenUIValue.of(it.value)) }),
            ))
        }
        Dismissed -> OpenUIObject.of("kind" to OpenUIValue.of("dismissed"))
    }.toJson()

    companion object {
        fun of(gesture: Gesture.Dispatch): Wire = Tap(gesture.interactions)

        fun of(reply: ReplyAction): Wire = Reply(reply.target, (reply.input as? ReplyInput.Choices)?.options.orEmpty())

        fun decode(json: String?): Wire? {
            val o = runCatching { OpenUIValue.fromJson(json ?: return null) }.getOrNull() as? OpenUIObject ?: return null
            return when (o["kind"]?.stringOrNull()) {
                "tap" -> Tap((o["interactions"] as? OpenUIArray)?.items?.mapNotNull { Interaction.decode(it.toJson()) }?.ifEmpty { null } ?: return null)
                "reply" -> {
                    val node = o["node"]?.stringOrNull()
                    val target = if (node == null) ReplyTarget.Assistant else ReplyTarget.Field(
                        node, o["prop"]?.stringOrNull() ?: "value", o["componentType"]?.stringOrNull(),
                        o["then"]?.let { Interaction.decode(it.toJson()) } as? Interaction.Press,
                    )
                    val options = (o["options"] as? OpenUIArray)?.items.orEmpty().mapNotNull { option ->
                        val entry = option as? OpenUIObject ?: return@mapNotNull null
                        ReplyInput.Option(entry["label"]?.stringOrNull() ?: return@mapNotNull null, entry["value"]?.stringOrNull() ?: return@mapNotNull null)
                    }
                    Reply(target, options)
                }
                "dismissed" -> Dismissed
                else -> null
            }
        }
    }
}
