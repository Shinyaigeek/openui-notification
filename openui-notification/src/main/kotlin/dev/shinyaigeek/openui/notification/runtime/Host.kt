package dev.shinyaigeek.openui.notification.runtime

import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue

/** A tool a `Query` or `Mutation` calls. Throwing reports `tool-error` and stops the action plan. */
typealias Tool = suspend (args: OpenUIValue) -> OpenUIValue

/** Looks a tool up by name; null reports `tool-not-found`. */
fun interface ToolProvider {
    fun tool(name: String): Tool?

    companion object {
        val None = ToolProvider { null }
    }
}

/**
 * What a press hands to the host, in the wire shape of OpenUI's `ActionEvent`. [type] is
 * [ContinueConversation], [OpenUrl], or the name of a library action.
 */
data class ActionEvent(
    val type: String,
    val params: OpenUIObject,
    val humanFriendlyMessage: String,
    val formState: OpenUIObject,
    val formName: String?,
) {
    fun toValue(): OpenUIObject = OpenUIObject.of(
        "type" to OpenUIValue.of(type),
        "params" to params,
        "humanFriendlyMessage" to OpenUIValue.of(humanFriendlyMessage),
        "formState" to formState,
        "formName" to (formName?.let { OpenUIValue.of(it) } ?: OpenUIValue.NULL),
    )

    companion object {
        const val ContinueConversation = "continue_conversation"
        const val OpenUrl = "open_url"
    }
}
