package dev.shinyaigeek.openui.notification

import com.openui.lang.OpenUIFunctionImpl
import dev.shinyaigeek.openui.notification.plan.DefaultComponents
import dev.shinyaigeek.openui.notification.plan.Lowering
import dev.shinyaigeek.openui.notification.runtime.Node
import dev.shinyaigeek.openui.notification.runtime.Role
import dev.shinyaigeek.openui.notification.runtime.RuntimeLibrary

/**
 * How one OpenUI component appears in a notification: what it writes into the [Lowering] scope
 * for its [Node].
 *
 * ```
 * val Flight = NotificationComponent("FlightCard") { node ->
 *     heading(node.string("flight"), "${node.string("from")} to ${node.string("to")}")
 *     buttons(node.children("actions"))
 * }
 * ```
 */
class NotificationComponent(
    val name: String,
    val role: Role = Role.Plain,
    val lower: Lowering.(Node) -> Unit,
)

/**
 * A component library for notifications: the LibrarySpec JSON the model was prompted with (what
 * `library.toSpec()` exports on the server) and a [NotificationComponent] per component it names.
 */
class OpenUINotificationLibrary(
    specJson: String,
    components: List<NotificationComponent>,
    functions: Map<String, OpenUIFunctionImpl> = emptyMap(),
) {
    private val byName = components.associateBy { it.name }
    val runtime: RuntimeLibrary = RuntimeLibrary.fromSpec(specJson, components.associate { it.name to it.role }, functions)

    fun component(name: String): NotificationComponent? = byName[name]

    /** Component names of the spec that have no [NotificationComponent]; such a node is counted as left out. */
    val unlowered: List<String> get() = runtime.lang.componentNames.filter { it !in byName }

    companion object {
        /** OpenUI's default library (`openuiLibrary` of @openuidev/react-ui, 54 components), lowered for the shade. */
        val Default: OpenUINotificationLibrary by lazy {
            // An absolute path: R8 moves this class to another package, and a path relative to the class then finds nothing.
            val spec = OpenUINotificationLibrary::class.java.getResource("/dev/shinyaigeek/openui/notification/openui-library.spec.json")!!.readText()
            OpenUINotificationLibrary(spec, DefaultComponents)
        }
    }
}
