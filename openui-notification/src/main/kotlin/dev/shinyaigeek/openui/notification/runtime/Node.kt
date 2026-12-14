package dev.shinyaigeek.openui.notification.runtime

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIElement
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import com.openui.lang.ReactiveAssign

/** The form a node sits in: the `name` its fields are stored under, and the key of the Form node. */
data class FormScope(val key: String, val name: String)

/** The state one evaluation was drawn from; every [Node] of a frame shares it. */
internal class FrameState(
    val library: RuntimeLibrary,
    val store: OpenUIObject,
    val view: Map<String, String>,
    val fieldErrors: Map<String, Map<String, String>>,
)

/**
 * One component of the evaluated tree with its identity. [key] is the node's position from the
 * root (`root/children.2/buttons`), so it names the same node in every re-parse of a growing
 * stream; interactions and view state are addressed by it.
 */
class Node internal constructor(
    val key: String,
    val element: OpenUIElement,
    val form: FormScope?,
    private val frame: FrameState,
) {
    val type: String get() = element.typeName

    /** The prop's value; null when it is absent or null. */
    operator fun get(prop: String): OpenUIValue? = element.props[prop]?.takeUnless { it.isNull }

    fun string(prop: String): String? = this[prop]?.let { it.stringOrNull() ?: it.toJsString() }
    fun number(prop: String): Double? = this[prop]?.numberOrNull()
    fun bool(prop: String): Boolean? = this[prop]?.boolOrNull()
    fun items(prop: String): List<OpenUIValue> = (this[prop] as? OpenUIArray)?.items ?: emptyList()

    /** The components in [prop], in order, whether it holds one, a list, or nested lists. */
    fun children(prop: String): List<Node> = ArrayList<Node>().also { collect(this[prop], prop, it) }

    fun child(prop: String): Node? = at(this[prop], prop)

    /** The node for [value], found at [path] under this node (`"data.3"`); null when it is not a component. */
    fun at(value: OpenUIValue?, path: String): Node? {
        val element = value as? OpenUIElement ?: return null
        val scope = if (frame.library.role(type) == Role.Form) string("name")?.let { FormScope(key, it) } ?: form else form
        return Node("$key/$path", element, scope, frame)
    }

    private fun collect(value: OpenUIValue?, path: String, out: MutableList<Node>) {
        when (value) {
            is OpenUIElement -> at(value, path)?.let(out::add)
            is OpenUIArray -> value.items.forEachIndexed { i, item -> collect(item, "$path.$i", out) }
            is OpenUIObject -> for (k in value.keys) collect(value[k], "$path.$k", out)
            else -> Unit
        }
    }

    /** Every component below this node, whatever prop holds it. */
    fun descendants(): Sequence<Node> = sequence {
        for (prop in element.props.keys) for (child in children(prop)) {
            yield(child)
            yieldAll(child.descendants())
        }
    }

    /**
     * The field's current value: the bound `$variable` when [prop] is a binding, else what is stored
     * under `name` (in the form's entry, or at page level). Null when nothing was entered.
     */
    fun fieldValue(prop: String = "value"): OpenUIValue? {
        val binding = element.props[prop] as? ReactiveAssign
        val stored = when {
            binding != null -> frame.store[binding.target]
            else -> {
                val name = string("name") ?: return null
                val entry = if (form == null) frame.store[name] else (frame.store[form.name] as? OpenUIObject)?.get(name)
                (entry as? OpenUIObject)?.get("value") ?: entry
            }
        }
        return stored?.takeUnless { it.isNull }
    }

    /** The message of the last failed validation of this field, if any. */
    val fieldError: String? get() = form?.let { frame.fieldErrors[it.key] }?.get(string("name"))

    /** The renderer-local view state kept for this node (see [Interaction.SetView]). */
    val view: String? get() = frame.view[key]
}
