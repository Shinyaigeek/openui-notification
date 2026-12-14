package dev.shinyaigeek.openui.notification.runtime

import com.openui.lang.Library
import com.openui.lang.OpenUIFunctionImpl

/** What the runtime has to know about a component besides how it is drawn. */
enum class Role {
    Plain,

    /** Its `name` prop scopes the fields below it, and a validating press checks their `rules`. */
    Form,

    /** A value the user edits: `value` bound to a `$variable`, or stored under `name`. */
    Field,
}

/** A component library as the runtime sees it: the language schema and each component's [Role]. */
class RuntimeLibrary(val lang: Library, private val roles: Map<String, Role>) {
    fun role(component: String): Role = roles[component] ?: Role.Plain

    companion object {
        fun fromSpec(
            specJson: String,
            roles: Map<String, Role> = emptyMap(),
            functions: Map<String, OpenUIFunctionImpl> = emptyMap(),
        ): RuntimeLibrary = RuntimeLibrary(Library.fromJson(specJson, functions), roles)
    }
}
